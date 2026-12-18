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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.locks.LockSupport;
import java.util.function.UnaryOperator;
import org.jwcarman.clew.engine.task.TaskRecord;
import org.jwcarman.clew.engine.task.TaskStore;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

/**
 * A {@link TaskStore} in Redis. Each task is one hash at {@code <prefix><taskId>} with a field for
 * each part of the task and a {@code version}. A Lua script creates it, and another changes it only
 * if the version is the one that was read, writing just the fields the change touched: a lease
 * renewal writes the lease's deadline and the version, and leaves the journal alone. Redis expires
 * the key when the task's ttl is up, which only collects garbage: the engine decides what counts as
 * expired.
 */
public final class RedisTaskStore implements TaskStore {

  /** The most compare-and-set rounds {@link #update} tries before giving up. */
  static final int MAX_ROUNDS = 64;

  private static final long BACKOFF_STEP_NANOS = 200_000L;
  private static final int MAX_BACKOFF_STEPS = 10;

  static final String VERSION_FIELD = "version";

  /** Takes the expiry, then the fields and values; refuses if the key exists. */
  private static final DefaultRedisScript<Long> CREATE =
      new DefaultRedisScript<>(
          """
          if redis.call('EXISTS', KEYS[1]) == 1 then return 0 end
          redis.call('HSET', KEYS[1], 'version', '1', unpack(ARGV, 2))
          redis.call('PEXPIREAT', KEYS[1], ARGV[1])
          return 1
          """,
          Long.class);

  /**
   * Takes the version read, the new version, the number of field and value arguments, those, and
   * then the fields to remove; refuses unless the version is still the one read.
   */
  private static final DefaultRedisScript<Long> CHANGE =
      new DefaultRedisScript<>(
          """
          if redis.call('HGET', KEYS[1], 'version') ~= ARGV[1] then return 0 end
          local n = tonumber(ARGV[3])
          local set = {'version', ARGV[2]}
          for i = 4, 3 + n do set[#set + 1] = ARGV[i] end
          redis.call('HSET', KEYS[1], unpack(set))
          if #ARGV > 3 + n then redis.call('HDEL', KEYS[1], unpack(ARGV, 4 + n)) end
          return 1
          """,
          Long.class);

  private final StringRedisTemplate redis;
  private final String keyPrefix;

  /**
   * Creates a store over the given template, keeping each task at {@code keyPrefix + taskId}.
   *
   * @param redis the template whose connection holds the tasks
   * @param keyPrefix what every task's key starts with
   */
  public RedisTaskStore(StringRedisTemplate redis, String keyPrefix) {
    this.redis = Objects.requireNonNull(redis, "redis");
    this.keyPrefix = Objects.requireNonNull(keyPrefix, "keyPrefix");
  }

  @Override
  public TaskRecord create(TaskRecord initial) {
    List<String> arguments = new ArrayList<>();
    arguments.add(
        Long.toString(initial.request().createdAt().plus(initial.request().ttl()).toEpochMilli()));
    RedisTaskFields.toFields(initial)
        .forEach((field, value) -> {
          arguments.add(field);
          arguments.add(value);
        });
    Long created = redis.execute(CREATE, List.of(key(initial.taskId())), arguments.toArray());
    if (!Long.valueOf(1).equals(created)) {
      throw new IllegalStateException("Task already exists: " + initial.taskId());
    }
    return initial;
  }

  @Override
  public Optional<TaskRecord> get(String taskId) {
    Objects.requireNonNull(taskId, "taskId");
    return read(key(taskId)).map(Stored::task);
  }

  @Override
  public Optional<TaskRecord> update(String taskId, UnaryOperator<TaskRecord> mutation) {
    Objects.requireNonNull(taskId, "taskId");
    Objects.requireNonNull(mutation, "mutation");
    String key = key(taskId);
    for (int round = 0; round < MAX_ROUNDS; round++) {
      Optional<Stored> current = read(key);
      if (current.isEmpty()) {
        return Optional.empty();
      }
      Stored stored = current.get();
      TaskRecord mutated = Objects.requireNonNull(mutation.apply(stored.task()), "mutation result");
      Long changed =
          redis.execute(
              CHANGE,
              List.of(key),
              changeArguments(stored.version(), RedisTaskFields.changes(stored.task(), mutated)));
      if (Long.valueOf(1).equals(changed)) {
        return Optional.of(mutated);
      }
      backOff(round);
    }
    throw new IllegalStateException("Task " + taskId + " is updated too often to apply a change");
  }

  /**
   * Waits a random moment after a lost round, longer after each, so that writers racing for one
   * task stop colliding in step and each gets a turn well within the round limit.
   */
  private static void backOff(int round) {
    long ceiling = BACKOFF_STEP_NANOS * Math.min(round + 1, MAX_BACKOFF_STEPS);
    LockSupport.parkNanos(ThreadLocalRandom.current().nextLong(ceiling));
  }

  private static Object[] changeArguments(long version, Map<String, String> changes) {
    List<String> sets = new ArrayList<>();
    List<String> removals = new ArrayList<>();
    changes.forEach((field, value) -> {
      if (value == null) {
        removals.add(field);
      } else {
        sets.add(field);
        sets.add(value);
      }
    });
    List<String> arguments = new ArrayList<>();
    arguments.add(Long.toString(version));
    arguments.add(Long.toString(version + 1));
    arguments.add(Integer.toString(sets.size()));
    arguments.addAll(sets);
    arguments.addAll(removals);
    return arguments.toArray();
  }

  private Optional<Stored> read(String key) {
    Map<Object, Object> hash = redis.opsForHash().entries(key);
    if (hash.isEmpty()) {
      return Optional.empty();
    }
    Map<String, String> fields = new HashMap<>();
    hash.forEach((field, value) -> fields.put((String) field, (String) value));
    String version = fields.remove(VERSION_FIELD);
    if (version == null) {
      throw new IllegalArgumentException("The task at '" + key + "' has no version");
    }
    return Optional.of(new Stored(Long.parseLong(version), RedisTaskFields.fromFields(fields)));
  }

  private String key(String taskId) {
    return keyPrefix + taskId;
  }

  private record Stored(long version, TaskRecord task) {}
}
