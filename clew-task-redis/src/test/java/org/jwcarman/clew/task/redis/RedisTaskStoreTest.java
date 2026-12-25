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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.redis.testcontainers.RedisContainer;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.tool.TakeoverPolicy;
import org.jwcarman.clew.engine.task.ActiveCounts;
import org.jwcarman.clew.engine.task.Lease;
import org.jwcarman.clew.engine.task.TaskIds;
import org.jwcarman.clew.engine.task.TaskRecord;
import org.jwcarman.clew.engine.task.TaskRequest;
import org.jwcarman.clew.engine.task.TaskState;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;

@Testcontainers
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class RedisTaskStoreTest {

  private static final String PREFIX = "{clew:tasks}:";
  private static final String TASK_ID = "task-1";

  /** The key of the task {@link #TASK_ID}. */
  private static final String KEY = PREFIX + "task:" + TASK_ID;

  private static final Instant CREATED_AT = Instant.parse("2030-01-01T00:00:00Z");

  /** Reads the time the tasks are created at: every one of them is live. */
  private static final Duration TTL = Duration.ofHours(1);

  private static final String JOURNAL = "journal";
  private static final Lease OWN = new Lease("node-a", CREATED_AT.plusSeconds(30), "token-1");
  private static final Lease NEXT = new Lease("node-a", CREATED_AT.plusSeconds(40), "token-1");

  /** The active set of every owner, beside the tasks of {@link #PREFIX}. */
  private static final String ACTIVE = PREFIX + "active";

  /** The set of the working tasks, scored by when their lease expires. */
  private static final String LEASES = PREFIX + "leases";

  /** The active set of the owner {@code alice}: named by the SHA-256 hex of the name. */
  private static final String ALICE_SET =
      "{clew:tasks}:active:2bd806c97f0e00af1a1fc3328fa763a9269723c8db8fac4f93af71db186d6e90";

  private static final JsonNode RESULT = JsonNodeFactory.instance.objectNode().put("answer", 42);

  @Container private static final RedisContainer REDIS = RedisFixture.container();

  private static LettuceConnectionFactory factory;

  private final StringRedisTemplate redis = RedisFixture.emptyTemplate(factory);

  @BeforeAll
  static void connect() {
    factory = RedisFixture.connectionFactory(REDIS);
  }

  @AfterAll
  static void disconnect() {
    factory.destroy();
  }

  private static TaskRecord task() {
    TaskRequest request =
        new TaskRequest(
            "slow",
            JsonNodeFactory.instance.objectNode(),
            JsonNodeFactory.instance.objectNode(),
            "alice",
            JsonNodeFactory.instance.objectNode(),
            TakeoverPolicy.RESUME,
            CREATED_AT,
            TTL);
    return TaskRecord.of(TASK_ID, "exec-1", request, JsonNodeFactory.instance.arrayNode());
  }

  private Map<Object, Object> hash() {
    return redis.opsForHash().entries(KEY);
  }

  private Long expireTimeMillis(String key) {
    return redis.execute(
        new DefaultRedisScript<>("return redis.call('PEXPIRETIME', KEYS[1])", Long.class),
        List.of(key));
  }

  @Nested
  class Expiry {

    @Test
    void the_key_expires_at_created_plus_ttl() {
      new RedisTaskStore(redis, PREFIX).create(task());

      Long expiresAt = expireTimeMillis(KEY);

      assertThat(expiresAt).isNotNull();
      assertThat(Math.abs(expiresAt - CREATED_AT.plus(TTL).toEpochMilli())).isLessThan(1000);
    }

    @Test
    void a_write_keeps_the_expiry_at_created_plus_ttl() {
      RedisTaskStore store = new RedisTaskStore(redis, PREFIX);
      store.create(task().withLease(OWN));

      assertThat(store.renewLease(TASK_ID, OWN, NEXT)).isTrue();
      assertThat(store.settle(TASK_ID, NEXT, TaskState.COMPLETED, RESULT, CREATED_AT)).isTrue();

      assertThat(expireTimeMillis(KEY)).isEqualTo(CREATED_AT.plus(TTL).toEpochMilli());
    }
  }

  @Nested
  class Active_sets {

    private static TaskRecord taskOf(String taskId, String owner) {
      return taskOf(taskId, owner, CREATED_AT);
    }

    private static TaskRecord taskOf(String taskId, String owner, Instant createdAt) {
      TaskRecord task = task();
      TaskRequest request = task.request();
      return TaskRecord.of(
          taskId,
          task.executionId(),
          new TaskRequest(
              request.toolName(),
              request.arguments(),
              request.clientCapabilities(),
              owner,
              request.attributes(),
              request.onTakeover(),
              createdAt,
              request.ttl()),
          task.journal());
    }

    @Test
    void an_active_task_joins_both_sets_scored_by_its_expiry() {
      new RedisTaskStore(redis, PREFIX).create(task());
      double expiry = (double) CREATED_AT.plus(TTL).toEpochMilli();

      assertThat(redis.opsForZSet().score(ACTIVE, KEY)).isEqualTo(expiry);
      assertThat(redis.opsForZSet().score(ALICE_SET, KEY)).isEqualTo(expiry);
    }

    @Test
    void the_owners_set_is_named_by_a_digest_never_by_the_owner() {
      new RedisTaskStore(redis, PREFIX).create(task());

      assertThat(redis.keys("*alice*")).isEmpty();
      assertThat(redis.hasKey(ALICE_SET)).isTrue();
    }

    @Test
    void the_anonymous_tasks_share_one_set() {
      RedisTaskStore store = new RedisTaskStore(redis, PREFIX);
      store.create(taskOf("anonymous-1", null));
      store.create(taskOf("anonymous-2", null));

      assertThat(redis.opsForZSet().zCard(ACTIVE + ":anonymous")).isEqualTo(2);
      assertThat(store.countActive(null, CREATED_AT)).isEqualTo(new ActiveCounts(2, 2));
    }

    @Test
    void the_sets_expire_with_their_last_member() {
      RedisTaskStore store = new RedisTaskStore(redis, PREFIX);
      store.create(task());
      store.create(taskOf("task-2", "alice", CREATED_AT.plusSeconds(60)));
      store.create(taskOf("task-3", "alice"));
      long last = CREATED_AT.plusSeconds(60).plus(TTL).toEpochMilli();

      assertThat(expireTimeMillis(ACTIVE)).isEqualTo(last);
      assertThat(expireTimeMillis(ALICE_SET)).isEqualTo(last);
    }

    @Test
    void a_task_created_terminal_joins_no_set() {
      new RedisTaskStore(redis, PREFIX)
          .create(task().settle(TaskState.COMPLETED, RESULT, CREATED_AT));

      assertThat(redis.hasKey(ACTIVE)).isFalse();
      assertThat(redis.hasKey(ALICE_SET)).isFalse();
    }

    @Test
    void stores_with_different_prefixes_count_separately() {
      RedisTaskStore other = new RedisTaskStore(redis, "other:");
      for (int i = 0; i < 100; i++) {
        other.create(taskOf("task-" + i, "alice"));
      }
      RedisTaskStore store = new RedisTaskStore(redis, PREFIX);

      assertThat(other.countActive("alice", CREATED_AT)).isEqualTo(new ActiveCounts(100, 100));
      assertThat(store.countActive("alice", CREATED_AT)).isEqualTo(new ActiveCounts(0, 0));
      assertThat(redis.hasKey("{other:}active")).isTrue();
      assertThat(redis.hasKey(ACTIVE)).isFalse();
    }

    @Test
    void a_cancelled_task_leaves_only_its_own_prefixes_sets() {
      RedisTaskStore other = new RedisTaskStore(redis, "other:");
      other.create(task());
      RedisTaskStore store = new RedisTaskStore(redis, PREFIX);
      store.create(task());

      assertThat(store.cancel(TASK_ID, "alice", CREATED_AT)).isTrue();

      assertThat(store.countActive("alice", CREATED_AT)).isEqualTo(new ActiveCounts(0, 0));
      assertThat(other.countActive("alice", CREATED_AT)).isEqualTo(new ActiveCounts(1, 1));
    }
  }

  @Nested
  class Lease_set {

    private static final Instant LAPSED = NEXT.expiresAt();

    @Test
    void it_scores_a_working_task_by_when_its_lease_expires() {
      RedisTaskStore store = new RedisTaskStore(redis, PREFIX);
      store.create(task());
      assertThat(redis.opsForZSet().score(LEASES, KEY)).isZero();

      assertThat(store.claim(TASK_ID, OWN, CREATED_AT)).isPresent();

      assertThat(redis.opsForZSet().score(LEASES, KEY))
          .isEqualTo((double) OWN.expiresAt().toEpochMilli());
    }

    @Test
    void it_never_expires_so_no_volatile_eviction_policy_can_take_it() {
      RedisTaskStore store = new RedisTaskStore(redis, PREFIX);
      store.create(task());
      assertThat(redis.getExpire(LEASES)).isEqualTo(-1);

      assertThat(store.claim(TASK_ID, OWN, CREATED_AT)).isPresent();
      assertThat(store.renewLease(TASK_ID, OWN, NEXT)).isTrue();

      assertThat(redis.getExpire(LEASES)).isEqualTo(-1);
    }

    @Test
    void a_task_that_is_gone_is_dropped_and_hides_another_for_one_search_only() {
      RedisTaskStore store = new RedisTaskStore(redis, PREFIX);
      store.create(task().withLease(OWN));
      String gone = "{clew:tasks}:task:gone";
      redis.opsForZSet().add(LEASES, gone, 1);

      assertThat(store.abandoned(LAPSED, 1)).isEmpty();
      assertThat(redis.opsForZSet().score(LEASES, gone)).isNull();

      assertThat(store.abandoned(LAPSED, 1)).containsExactly(TASK_ID);
    }

    @Test
    void a_task_past_its_ttl_is_dropped() {
      RedisTaskStore store = new RedisTaskStore(redis, PREFIX);
      store.create(task().withLease(OWN));

      assertThat(store.abandoned(CREATED_AT.plus(TTL), 1)).isEmpty();

      assertThat(redis.opsForZSet().score(LEASES, KEY)).isNull();
    }

    @Test
    void a_task_is_found_though_the_active_set_was_lost() {
      RedisTaskStore store = new RedisTaskStore(redis, PREFIX);
      store.create(task().withLease(OWN));
      redis.delete(ACTIVE);
      assertThat(store.abandoned(OWN.expiresAt(), 1)).containsExactly(TASK_ID);

      assertThat(store.renewLease(TASK_ID, OWN, NEXT)).isTrue();

      assertThat(store.abandoned(OWN.expiresAt(), 1)).isEmpty();
      assertThat(store.abandoned(LAPSED, 1)).containsExactly(TASK_ID);
    }
  }

  @Nested
  class Drift {

    @Test
    void a_lost_active_set_never_makes_the_total_less_than_the_owners() {
      RedisTaskStore store = new RedisTaskStore(redis, PREFIX);
      store.create(task());
      redis.delete(ACTIVE);

      assertThat(store.countActive("alice", CREATED_AT)).isEqualTo(new ActiveCounts(1, 1));
    }

    @Test
    void a_settled_task_leaves_its_owners_set_though_settling_names_no_owner() {
      RedisTaskStore store = new RedisTaskStore(redis, PREFIX);
      store.create(task().withLease(OWN));

      assertThat(store.settle(TASK_ID, OWN, TaskState.COMPLETED, RESULT, CREATED_AT)).isTrue();

      assertThat(redis.opsForZSet().zCard(ALICE_SET)).isZero();
      assertThat(redis.opsForZSet().zCard(ACTIVE)).isZero();
    }
  }

  @Nested
  class Key_prefix {

    @Test
    void a_prefix_without_a_hash_tag_is_wrapped_in_braces() {
      assertThat(RedisTaskStore.hashTagged("clew:tasks:")).isEqualTo("{clew:tasks:}");
      assertThat(RedisTaskStore.hashTagged("app:{}:")).isEqualTo("{app:{}:}");
      assertThat(RedisTaskStore.hashTagged("app:}{")).isEqualTo("{app:}{}");
    }

    @Test
    void a_prefix_with_a_hash_tag_is_kept() {
      assertThat(RedisTaskStore.hashTagged("{clew:tasks}:")).isEqualTo("{clew:tasks}:");
      assertThat(RedisTaskStore.hashTagged("app:{t}:")).isEqualTo("app:{t}:");
    }

    @Test
    void a_blank_prefix_is_refused() {
      assertThatThrownBy(() -> new RedisTaskStore(redis, " "))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("The key prefix must not be blank");
    }

    @Test
    void task_keys_cannot_collide_with_the_active_sets() {
      RedisTaskStore store = new RedisTaskStore(redis, PREFIX);
      store.create(Active_sets.taskOf("active", "alice", CREATED_AT));

      assertThat(redis.type(PREFIX + "task:active").code()).isEqualTo("hash");
      assertThat(redis.opsForZSet().score(ACTIVE, PREFIX + "task:active")).isNotNull();
    }

    @Test
    void the_key_prefix_is_configurable() {
      new RedisTaskStore(redis, "other:").create(task());

      assertThat(redis.hasKey("{other:}task:" + TASK_ID)).isTrue();
      assertThat(redis.hasKey(KEY)).isFalse();
    }

    @Test
    void a_store_does_not_see_the_tasks_of_another_prefix() {
      new RedisTaskStore(redis, "other:").create(task());

      assertThat(new RedisTaskStore(redis, PREFIX).get(TASK_ID)).isEmpty();
    }
  }

  @Nested
  class Stored_records {

    @Test
    void a_record_with_a_missing_field_fails_reads_loudly() {
      redis.opsForHash().put(KEY, "task_id", TASK_ID);
      RedisTaskStore store = new RedisTaskStore(redis, PREFIX);

      assertThatThrownBy(() -> store.get(TASK_ID)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void a_record_with_an_unknown_state_fails_reads_loudly() {
      RedisTaskStore store = new RedisTaskStore(redis, PREFIX);
      store.create(task());
      redis.opsForHash().put(KEY, "state", "DANCING");

      assertThatThrownBy(() -> store.get(TASK_ID)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void a_missing_task_reads_as_empty() {
      assertThat(new RedisTaskStore(redis, PREFIX).get(TASK_ID)).isEmpty();
    }

    @Test
    void a_second_create_with_the_same_id_is_refused_and_keeps_the_first() {
      RedisTaskStore store = new RedisTaskStore(redis, PREFIX);
      TaskRecord first = task();
      store.create(first);
      TaskRecord second = first.withJournal(JsonNodeFactory.instance.arrayNode().add("other"));

      assertThatThrownBy(() -> store.create(second))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage("Task already exists: " + TaskIds.shortId(TASK_ID));
      assertThat(store.get(TASK_ID).orElseThrow().journal()).isEmpty();
    }
  }

  @Nested
  class Writing_only_what_changed {

    /** Plants a journal text no rewrite would produce: only an untouched field keeps it. */
    private static final String PLANTED = "[ \"step\" ]";

    private RedisTaskStore storeWithPlantedJournal() {
      RedisTaskStore store = new RedisTaskStore(redis, PREFIX);
      ArrayNode journal = JsonNodeFactory.instance.arrayNode().add("step");
      store.create(task().withJournal(journal).withLease(OWN));
      redis.opsForHash().put(KEY, JOURNAL, PLANTED);
      return store;
    }

    @Test
    void a_lease_renewal_leaves_the_journal_untouched() {
      RedisTaskStore store = storeWithPlantedJournal();

      assertThat(store.renewLease(TASK_ID, OWN, NEXT)).isTrue();

      assertThat(hash())
          .containsEntry(JOURNAL, PLANTED)
          .containsEntry("lease_expires_at", Long.toString(NEXT.expiresAt().toEpochMilli()));
    }

    @Test
    void a_status_report_leaves_the_journal_untouched() {
      RedisTaskStore store = storeWithPlantedJournal();

      assertThat(store.reportStatus(TASK_ID, OWN, "halfway", CREATED_AT)).isTrue();

      assertThat(hash()).containsEntry(JOURNAL, PLANTED).containsEntry("status_message", "halfway");
    }

    @Test
    void a_settle_leaves_the_journal_untouched_and_removes_the_lease_fields() {
      RedisTaskStore store = storeWithPlantedJournal();

      assertThat(store.settle(TASK_ID, OWN, TaskState.COMPLETED, RESULT, CREATED_AT)).isTrue();

      assertThat(hash())
          .containsEntry(JOURNAL, PLANTED)
          .doesNotContainKeys("lease_owner", "lease_expires_at", "lease_token");
      assertThat(store.get(TASK_ID).orElseThrow().lease()).isNull();
    }

    @Test
    void a_task_has_a_field_per_part_and_no_other() {
      new RedisTaskStore(redis, PREFIX).create(task().withLease(OWN));

      assertThat(hash().keySet()).allMatch(RedisTaskFields.NAMES::contains);
    }
  }
}
