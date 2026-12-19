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
import org.jwcarman.clew.api.TakeoverPolicy;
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

  private static final String PREFIX = "clew:task:";
  private static final String TASK_ID = "task-1";
  private static final Instant CREATED_AT = Instant.parse("2030-01-01T00:00:00Z");
  private static final Duration TTL = Duration.ofHours(1);
  private static final String JOURNAL = "journal";
  private static final Lease OWN = new Lease("node-a", CREATED_AT.plusSeconds(30));
  private static final Lease NEXT = new Lease("node-a", CREATED_AT.plusSeconds(40));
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

      Long expiresAt = expireTimeMillis(PREFIX + TASK_ID);

      assertThat(expiresAt).isNotNull();
      assertThat(Math.abs(expiresAt - CREATED_AT.plus(TTL).toEpochMilli())).isLessThan(1000);
    }

    @Test
    void a_write_keeps_the_expiry_at_created_plus_ttl() {
      RedisTaskStore store = new RedisTaskStore(redis, PREFIX);
      store.create(task().withLease(OWN));

      assertThat(store.renewLease(TASK_ID, OWN, NEXT)).isTrue();
      assertThat(store.settle(TASK_ID, NEXT, TaskState.COMPLETED, RESULT, CREATED_AT)).isTrue();

      assertThat(expireTimeMillis(PREFIX + TASK_ID)).isEqualTo(CREATED_AT.plus(TTL).toEpochMilli());
    }
  }

  @Nested
  class Key_prefix {

    @Test
    void the_key_prefix_is_configurable() {
      new RedisTaskStore(redis, "other:").create(task());

      assertThat(redis.hasKey("other:" + TASK_ID)).isTrue();
      assertThat(redis.hasKey(PREFIX + TASK_ID)).isFalse();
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
      redis.opsForHash().put(PREFIX + TASK_ID, "task_id", TASK_ID);
      RedisTaskStore store = new RedisTaskStore(redis, PREFIX);

      assertThatThrownBy(() -> store.get(TASK_ID)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void a_record_with_an_unknown_state_fails_reads_loudly() {
      RedisTaskStore store = new RedisTaskStore(redis, PREFIX);
      store.create(task());
      redis.opsForHash().put(PREFIX + TASK_ID, "state", "DANCING");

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

    private Map<Object, Object> hash() {
      return redis.opsForHash().entries(PREFIX + TASK_ID);
    }

    private RedisTaskStore storeWithPlantedJournal() {
      RedisTaskStore store = new RedisTaskStore(redis, PREFIX);
      ArrayNode journal = JsonNodeFactory.instance.arrayNode().add("step");
      store.create(task().withJournal(journal).withLease(OWN));
      redis.opsForHash().put(PREFIX + TASK_ID, JOURNAL, PLANTED);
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
          .doesNotContainKeys("lease_owner", "lease_expires_at");
      assertThat(store.get(TASK_ID).orElseThrow().lease()).isNull();
    }

    @Test
    void a_task_has_a_field_per_part_and_nothing_else() {
      new RedisTaskStore(redis, PREFIX).create(task().withLease(OWN));

      assertThat(hash().keySet()).allMatch(RedisTaskFields.NAMES::contains);
    }
  }
}
