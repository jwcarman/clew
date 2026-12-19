/*
 * Copyright © 2026 James Carman
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.jwcarman.clew.task.redis;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Optional;
import org.jwcarman.clew.engine.task.ActiveCounts;
import org.jwcarman.clew.engine.task.Lease;
import org.jwcarman.clew.engine.task.TaskIds;
import org.jwcarman.clew.engine.task.TaskJson;
import org.jwcarman.clew.engine.task.TaskRecord;
import org.jwcarman.clew.engine.task.TaskState;
import org.jwcarman.clew.engine.task.TaskStore;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * A {@link TaskStore} in Redis. Each task is one hash at {@code <prefix><taskId>} with a field for
 * each part of the task ({@link RedisTaskFields}). Every operation is one Lua script that checks
 * its guard against the stored fields and writes only the fields its effect changes: a lease
 * renewal writes the lease and leaves the journal alone. Nothing is read first and nothing is
 * retried. Redis expires the key when the task's ttl is up, by Redis's clock; a read judges expiry
 * by the store's own clock, so a task whose ttl is up reads as absent even before Redis deletes it.
 *
 * <p>The active tasks are also kept in sorted sets beside them, for {@link #countActive}: {@code
 * <prefix>active} holds every active task's key, and {@code <prefix>active:<SHA-256 hex of the
 * owner>} (or {@code <prefix>active:anonymous}) the owner's, each scored by the task's expiry. The
 * owner's text never appears in a key name, whose length stays bounded. Creating an active task
 * adds it to both, and the task keeps its owner's set's name in the hidden field {@code
 * active_key}; settling, failing and cancelling remove it from both. The sets follow the key
 * prefix, so stores with different prefixes on one Redis count, and cap, apart. Because a script
 * that ends a task reads the owner's set's name from the task, the scripts touch keys they do not
 * declare: the store runs on a standalone or replicated Redis, not on Redis Cluster.
 */
public final class RedisTaskStore implements TaskStore {

  private static final Long APPLIED = 1L;
  private static final String NAMED = "1";
  private static final String UNNAMED = "0";

  /**
   * What every script starts with: {@code key}, and functions over the task's fields. {@code held}
   * is the fence of a running task's writes; {@code abandoned} is the guard of a claim, and {@code
   * lost} of a failed takeover.
   */
  private static final String PRELUDE =
      """
      local key = KEYS[1]
      local function field(name) return redis.call('HGET', key, name) end
      local function held(owner, expires)
        return field('state') == 'WORKING' and field('lease_owner') == owner
          and field('lease_expires_at') == expires
      end
      local function live(now)
        return tonumber(field('created_at')) + tonumber(field('ttl_ms')) > tonumber(now)
      end
      local function abandoned(now)
        if field('state') ~= 'WORKING' or not live(now) then return false end
        local expires = field('lease_expires_at')
        return not expires or tonumber(expires) <= tonumber(now)
      end
      local function lost(now) return field('lease_expires_at') and abandoned(now) end
      local function owns(owner, named)
        local stored = field('owner')
        if named == '1' then return stored == owner end
        return not stored
      end
      local function lease(owner, expires)
        redis.call('HSET', key, 'lease_owner', owner, 'lease_expires_at', expires)
      end
      local function release() redis.call('HDEL', key, 'lease_owner', 'lease_expires_at') end
      local function forget()
        redis.call('HDEL', key, 'pending_key', 'pending_request', 'input_responses')
      end
      local function phase(state, now) redis.call('HSET', key, 'state', state, 'last_updated_at', now) end
      local function status(message, named)
        if named == '1' then
          redis.call('HSET', key, 'status_message', message)
        else
          redis.call('HDEL', key, 'status_message')
        end
      end
      local function fields() return cjson.encode(redis.call('HGETALL', key)) end
      local function deactivate()
        local owned = field('active_key')
        if owned then redis.call('ZREM', owned, key) end
        redis.call('ZREM', KEYS[2], key)
      end
      """;

  /**
   * Takes the task's key, the active set and the owner's active set; then the expiry, 1 if the task
   * is active (not terminal), and the fields and values. Refuses if the key exists. An active task
   * joins both sets, scored by its expiry, and keeps the name of its owner's set in {@code
   * active_key}; each set expires with its last member.
   */
  private static final DefaultRedisScript<Long> CREATE =
      new DefaultRedisScript<>(
          """
          if redis.call('EXISTS', KEYS[1]) == 1 then return 0 end
          redis.call('HSET', KEYS[1], unpack(ARGV, 3))
          if ARGV[2] == '1' then redis.call('HSET', KEYS[1], 'active_key', KEYS[3]) end
          -- Last: an expiry already past deletes the key at once, and nothing may recreate it.
          redis.call('PEXPIREAT', KEYS[1], ARGV[1])
          if ARGV[2] == '1' then
            for i = 2, 3 do
              redis.call('ZADD', KEYS[i], ARGV[1], KEYS[1])
              local last = redis.call('ZRANGE', KEYS[i], -1, -1, 'WITHSCORES')
              redis.call('PEXPIREAT', KEYS[i], string.format('%.0f', tonumber(last[2])))
            end
          end
          return 1
          """,
          Long.class);

  /**
   * Takes the active set and the owner's active set, then now. Drops the members that have expired
   * at now from both, and answers the owner's count and the total as {@code <owner>:<total>}.
   */
  private static final DefaultRedisScript<String> COUNT_ACTIVE =
      new DefaultRedisScript<>(
          """
          for i = 1, 2 do redis.call('ZREMRANGEBYSCORE', KEYS[i], '-inf', ARGV[1]) end
          return redis.call('ZCARD', KEYS[2]) .. ':' .. redis.call('ZCARD', KEYS[1])
          """,
          String.class);

  /**
   * Takes now, the lease owner and its deadline; counts one more attempt if an expired lease is
   * replaced. Returns the task's fields, or none.
   */
  private static final DefaultRedisScript<String> CLAIM =
      fetching(
          """
          if not abandoned(ARGV[1]) then return false end
          if field('lease_expires_at') then redis.call('HINCRBY', key, 'attempts', 1) end
          lease(ARGV[2], ARGV[3])
          redis.call('HSET', key, 'last_updated_at', ARGV[1])
          return fields()
          """);

  /**
   * Takes now, the error text, the error's message, and 1 if it has one; returns the task's fields,
   * or none.
   */
  private static final DefaultRedisScript<String> FAIL_ABANDONED =
      fetching(
          """
          if not lost(ARGV[1]) then return false end
          phase('FAILED', ARGV[1])
          redis.call('HSET', key, 'outcome', ARGV[2])
          status(ARGV[3], ARGV[4])
          release()
          forget()
          deactivate()
          return fields()
          """);

  /** Takes the held lease's owner and deadline, then the next lease's. */
  private static final DefaultRedisScript<Long> RENEW_LEASE =
      script(
          """
          if not held(ARGV[1], ARGV[2]) then return 0 end
          lease(ARGV[3], ARGV[4])
          return 1
          """);

  /** Takes the held lease's owner and deadline, then now: the released lease's deadline. */
  private static final DefaultRedisScript<Long> RELEASE_LEASE =
      script(
          """
          if not held(ARGV[1], ARGV[2]) then return 0 end
          redis.call('HSET', key, 'lease_expires_at', ARGV[3])
          return 1
          """);

  /** Takes the held lease's owner and deadline, then the journal text. */
  private static final DefaultRedisScript<Long> RECORD_JOURNAL =
      script(
          """
          if not held(ARGV[1], ARGV[2]) then return 0 end
          redis.call('HSET', key, 'journal', ARGV[3])
          return 1
          """);

  /** Takes the held lease's owner and deadline, now, the message, and 1 if there is a message. */
  private static final DefaultRedisScript<Long> REPORT_STATUS =
      script(
          """
          if not held(ARGV[1], ARGV[2]) then return 0 end
          redis.call('HSET', key, 'last_updated_at', ARGV[3])
          status(ARGV[4], ARGV[5])
          return 1
          """);

  /**
   * Takes the held lease's owner and deadline, now, the state's name, the outcome text, and the
   * failed status message and 1 if there is one; a completed task keeps its status message.
   */
  private static final DefaultRedisScript<Long> SETTLE =
      script(
          """
          if not held(ARGV[1], ARGV[2]) then return 0 end
          phase(ARGV[4], ARGV[3])
          redis.call('HSET', key, 'outcome', ARGV[5])
          if ARGV[4] == 'FAILED' then status(ARGV[6], ARGV[7]) end
          release()
          forget()
          deactivate()
          return 1
          """);

  /**
   * Takes the held lease's owner and deadline, now, the pending key, the pending request's text and
   * the journal text.
   */
  private static final DefaultRedisScript<Long> AWAIT_INPUT =
      script(
          """
          if not held(ARGV[1], ARGV[2]) then return 0 end
          phase('INPUT_REQUIRED', ARGV[3])
          redis.call('HSET', key, 'pending_key', ARGV[4], 'pending_request', ARGV[5],
            'journal', ARGV[6])
          redis.call('HDEL', key, 'input_responses')
          release()
          return 1
          """);

  /**
   * Takes now, the owner, 1 if there is an owner, the lease owner and its deadline (both empty for
   * no lease), and then pairs of a response key and the text of the responses that keep only that
   * key. Returns the task's fields, or none.
   */
  private static final DefaultRedisScript<String> RESUME =
      fetching(
          """
          if field('state') ~= 'INPUT_REQUIRED' or not owns(ARGV[2], ARGV[3])
            or not live(ARGV[1]) then return false end
          local pending = field('pending_key')
          if not pending then return false end
          local kept
          for i = 6, #ARGV, 2 do
            if ARGV[i] == pending then kept = ARGV[i + 1] break end
          end
          if not kept then return false end
          phase('WORKING', ARGV[1])
          redis.call('HSET', key, 'input_responses', kept)
          if ARGV[5] ~= '' then lease(ARGV[4], ARGV[5]) end
          return fields()
          """);

  /** Takes now, the owner, and 1 if there is an owner. */
  private static final DefaultRedisScript<Long> CANCEL =
      script(
          """
          local state = field('state')
          if not state or state == 'COMPLETED' or state == 'FAILED' or state == 'CANCELLED'
            or not owns(ARGV[2], ARGV[3]) or not live(ARGV[1]) then return 0 end
          phase('CANCELLED', ARGV[1])
          release()
          forget()
          deactivate()
          return 1
          """);

  private final StringRedisTemplate redis;
  private final String keyPrefix;
  private final Clock clock;

  /**
   * The sorted set of every active task's key, {@code <prefix>active}, scored by the task's expiry;
   * each owner's is beside it, at {@code <prefix>active:<SHA-256 hex of the owner>}.
   */
  private final String active;

  /**
   * Creates a store over the given template, keeping each task at {@code keyPrefix + taskId}.
   *
   * @param redis the template whose connection holds the tasks
   * @param keyPrefix what every task's key starts with
   * @param clock what reads judge a task's expiry by
   */
  public RedisTaskStore(StringRedisTemplate redis, String keyPrefix, Clock clock) {
    this.redis = Objects.requireNonNull(redis, "redis");
    this.keyPrefix = Objects.requireNonNull(keyPrefix, "keyPrefix");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.active = keyPrefix + "active";
  }

  /** A script that answers 1 if it applied and 0 if not. */
  private static DefaultRedisScript<Long> script(String body) {
    return new DefaultRedisScript<>(PRELUDE + body, Long.class);
  }

  /**
   * A script that answers the task's fields and values, as a JSON array of strings, if it applied,
   * and nothing if not.
   */
  private static DefaultRedisScript<String> fetching(String body) {
    return new DefaultRedisScript<>(PRELUDE + body, String.class);
  }

  @Override
  public TaskRecord create(TaskRecord initial) {
    List<String> arguments = new ArrayList<>();
    arguments.add(
        RedisTaskFields.millis(initial.request().createdAt().plus(initial.request().ttl())));
    arguments.add(initial.phase().state().terminal() ? UNNAMED : NAMED);
    RedisTaskFields.toFields(initial)
        .forEach((field, value) -> {
          arguments.add(field);
          arguments.add(value);
        });
    String key = key(initial.taskId());
    List<String> keys = List.of(key, active, ownerSet(initial.request().owner()));
    if (!APPLIED.equals(redis.execute(CREATE, keys, arguments.toArray()))) {
      throw new IllegalStateException("Task already exists: " + TaskIds.shortId(initial.taskId()));
    }
    return initial;
  }

  @Override
  public Optional<TaskRecord> get(String taskId) {
    Map<Object, Object> hash = redis.opsForHash().entries(key(taskId));
    if (hash.isEmpty()) {
      return Optional.empty();
    }
    Map<String, String> fields = new HashMap<>();
    hash.forEach((field, value) -> fields.put((String) field, (String) value));
    // Redis deletes the key by its own clock; until it does, the store's clock decides.
    Instant now = clock.instant();
    return Optional.of(RedisTaskFields.fromFields(fields)).filter(task -> !task.expired(now));
  }

  @Override
  public Optional<TaskRecord> claim(String taskId, Lease lease, Instant now) {
    return fetch(
        CLAIM,
        taskId,
        List.of(
            RedisTaskFields.millis(now), lease.owner(), RedisTaskFields.millis(lease.expiresAt())));
  }

  @Override
  public Optional<TaskRecord> failAbandoned(String taskId, JsonNode error, Instant now) {
    String status = TaskRecord.failedStatus(error);
    return fetch(
        FAIL_ABANDONED,
        taskId,
        List.of(
            RedisTaskFields.millis(now),
            RedisTaskFields.text(error),
            orEmpty(status),
            named(status)));
  }

  @Override
  public boolean renewLease(String taskId, Lease held, Lease next) {
    return run(
        RENEW_LEASE, taskId, fenced(held, next.owner(), RedisTaskFields.millis(next.expiresAt())));
  }

  @Override
  public boolean releaseLease(String taskId, Lease held, Instant now) {
    Objects.requireNonNull(now, "now");
    return run(RELEASE_LEASE, taskId, fenced(held, RedisTaskFields.millis(now)));
  }

  @Override
  public boolean recordJournal(String taskId, Lease held, ArrayNode journal) {
    return run(RECORD_JOURNAL, taskId, fenced(held, RedisTaskFields.text(journal)));
  }

  @Override
  public boolean reportStatus(String taskId, Lease held, String message, Instant now) {
    return run(
        REPORT_STATUS,
        taskId,
        fenced(held, RedisTaskFields.millis(now), orEmpty(message), named(message)));
  }

  @Override
  public boolean settle(String taskId, Lease held, TaskState state, JsonNode outcome, Instant now) {
    Objects.requireNonNull(state, "state");
    if (state != TaskState.COMPLETED && state != TaskState.FAILED) {
      throw new IllegalArgumentException("Cannot settle as " + state.wireName());
    }
    String status = TaskRecord.failedStatus(outcome);
    return run(
        SETTLE,
        taskId,
        fenced(
            held,
            RedisTaskFields.millis(now),
            state.name(),
            RedisTaskFields.text(outcome),
            orEmpty(status),
            named(status)));
  }

  @Override
  public boolean awaitInput(
      String taskId,
      Lease held,
      String key,
      JsonNode pendingRequest,
      ArrayNode journal,
      Instant now) {
    return run(
        AWAIT_INPUT,
        taskId,
        fenced(
            held,
            RedisTaskFields.millis(now),
            Objects.requireNonNull(key, "key"),
            RedisTaskFields.text(pendingRequest),
            RedisTaskFields.text(journal)));
  }

  @Override
  public Optional<TaskRecord> resume(
      String taskId, String owner, JsonNode inputResponses, Lease lease, Instant now) {
    List<String> arguments = new ArrayList<>(owned(now, owner));
    // No lease is an empty owner and deadline: the task resumes held by no one.
    arguments.add(lease == null ? "" : lease.owner());
    arguments.add(lease == null ? "" : RedisTaskFields.millis(lease.expiresAt()));
    // Each response as the responses the task would keep if its key were the pending one, so the
    // script needs no JSON of its own: it picks the pair whose key is pending.
    for (Entry<String, JsonNode> response : inputResponses.properties()) {
      ObjectNode kept = JsonNodeFactory.instance.objectNode();
      kept.set(response.getKey(), response.getValue());
      arguments.add(response.getKey());
      arguments.add(RedisTaskFields.text(kept));
    }
    return fetch(RESUME, taskId, arguments);
  }

  @Override
  public boolean cancel(String taskId, String owner, Instant now) {
    return run(CANCEL, taskId, owned(now, owner));
  }

  /**
   * {@inheritDoc}
   *
   * <p>One script over the active set and the owner's: it drops the members that have expired at
   * {@code now}, then counts both. The anonymous tasks share one set.
   */
  @Override
  public ActiveCounts countActive(String owner, Instant now) {
    Objects.requireNonNull(now, "now");
    String reply =
        redis.execute(COUNT_ACTIVE, List.of(active, ownerSet(owner)), RedisTaskFields.millis(now));
    String counts = Objects.requireNonNull(reply, "reply");
    int colon = counts.indexOf(':');
    return new ActiveCounts(
        Long.parseLong(counts.substring(0, colon)), Long.parseLong(counts.substring(colon + 1)));
  }

  /**
   * The key of the owner's active set: a SHA-256 hex digest of the owner, never the owner itself,
   * so a key reveals nothing and stays short; the anonymous tasks share {@code anonymous}, which no
   * digest can be.
   */
  String ownerSet(String owner) {
    if (owner == null) {
      return active + ":anonymous";
    }
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(owner.getBytes(StandardCharsets.UTF_8));
      return active + ":" + HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException e) {
      // Every Java platform must support SHA-256 (MessageDigest's Javadoc).
      throw new IllegalStateException("SHA-256 is not available", e);
    }
  }

  /** The held lease's owner and deadline, followed by {@code rest}. */
  private static List<String> fenced(Lease held, String... rest) {
    List<String> arguments = new ArrayList<>();
    arguments.add(held.owner());
    arguments.add(RedisTaskFields.millis(held.expiresAt()));
    arguments.addAll(List.of(rest));
    return arguments;
  }

  /** Now, the owner (empty if none), and whether there is one. */
  private static List<String> owned(Instant now, String owner) {
    return List.of(RedisTaskFields.millis(now), orEmpty(owner), named(owner));
  }

  /** The value, or empty for none. */
  private static String orEmpty(String value) {
    return value == null ? "" : value;
  }

  /** Whether there is a value: 1 or 0. */
  private static String named(String value) {
    return value == null ? UNNAMED : NAMED;
  }

  /** Runs a script that answers 1 if it applied and 0 if not. */
  private boolean run(DefaultRedisScript<Long> script, String taskId, List<String> arguments) {
    Long applied = redis.execute(script, List.of(key(taskId), active), arguments.toArray());
    return APPLIED.equals(applied);
  }

  /** Runs a script that answers the task's fields if it applied, and nothing if not. */
  private Optional<TaskRecord> fetch(
      DefaultRedisScript<String> script, String taskId, List<String> arguments) {
    String reply = redis.execute(script, List.of(key(taskId), active), arguments.toArray());
    if (reply == null) {
      return Optional.empty();
    }
    JsonNode items = TaskJson.read(reply);
    Map<String, String> fields = new HashMap<>();
    for (int i = 0; i + 1 < items.size(); i += 2) {
      fields.put(items.get(i).asString(), items.get(i + 1).asString());
    }
    return Optional.of(RedisTaskFields.fromFields(fields));
  }

  private String key(String taskId) {
    return keyPrefix + Objects.requireNonNull(taskId, "taskId");
  }
}
