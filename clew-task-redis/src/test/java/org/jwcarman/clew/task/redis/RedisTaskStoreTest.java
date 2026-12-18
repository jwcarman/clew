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
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.TakeoverPolicy;
import org.jwcarman.clew.engine.task.Lease;
import org.jwcarman.clew.engine.task.TaskRecord;
import org.jwcarman.clew.engine.task.TaskRequest;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;

@Testcontainers
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class RedisTaskStoreTest {

  private static final String PREFIX = "clew:task:";
  private static final String TASK_ID = "task-1";
  private static final Instant CREATED_AT = Instant.parse("2030-01-01T00:00:00Z");
  private static final Duration TTL = Duration.ofHours(1);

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
    void an_update_keeps_the_expiry_at_created_plus_ttl() {
      RedisTaskStore store = new RedisTaskStore(redis, PREFIX);
      store.create(task());

      store.update(TASK_ID, current -> current);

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
      redis.opsForHash().put(PREFIX + TASK_ID, "version", "1");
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
    void a_record_without_a_version_fails_reads_loudly() {
      RedisTaskStore store = new RedisTaskStore(redis, PREFIX);
      store.create(task());
      redis.opsForHash().delete(PREFIX + TASK_ID, "version");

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
          .hasMessage("Task already exists: " + TASK_ID);
      assertThat(store.get(TASK_ID).orElseThrow().journal()).isEmpty();
    }
  }

  @Nested
  class Writing_only_what_changed {

    private Map<Object, Object> hash() {
      return redis.opsForHash().entries(PREFIX + TASK_ID);
    }

    @Test
    void a_lease_renewal_leaves_the_journal_untouched() {
      RedisTaskStore store = new RedisTaskStore(redis, PREFIX);
      ArrayNode journal = JsonNodeFactory.instance.arrayNode().add("step");
      store.create(task().withJournal(journal).withLease(new Lease("node-a", CREATED_AT)));
      // Plant a journal text that no rewrite would produce: only an untouched field keeps it.
      String planted = "[ \"step\" ]";
      redis.opsForHash().put(PREFIX + TASK_ID, "journal", planted);

      store.update(
          TASK_ID, current -> current.withLease(new Lease("node-a", CREATED_AT.plusSeconds(30))));

      Map<Object, Object> after = hash();
      assertThat(after.get("journal")).isEqualTo(planted);
      assertThat(after.get("lease_expires_at"))
          .isEqualTo(Long.toString(CREATED_AT.plusSeconds(30).toEpochMilli()));
      assertThat(after.get("version")).isEqualTo("2");
    }

    @Test
    void releasing_the_lease_removes_its_fields() {
      RedisTaskStore store = new RedisTaskStore(redis, PREFIX);
      store.create(task().withLease(new Lease("node-a", CREATED_AT)));

      store.update(TASK_ID, current -> current.withLease(null));

      assertThat(hash()).doesNotContainKeys("lease_owner", "lease_expires_at");
      assertThat(store.get(TASK_ID).orElseThrow().lease()).isNull();
    }

    @Test
    void the_version_counts_the_changes() {
      RedisTaskStore store = new RedisTaskStore(redis, PREFIX);
      store.create(task());
      assertThat(hash().get("version")).isEqualTo("1");

      store.update(TASK_ID, current -> current);
      store.update(TASK_ID, current -> current);

      assertThat(hash().get("version")).isEqualTo("3");
    }
  }

  @Nested
  class Updating {

    @Test
    void the_mutation_never_receives_the_callers_record() {
      RedisTaskStore store = new RedisTaskStore(redis, PREFIX);
      TaskRecord created = task();
      store.create(created);
      AtomicInteger sameInstance = new AtomicInteger();

      store.update(
          TASK_ID,
          current -> {
            if (current == created) {
              sameInstance.incrementAndGet();
            }
            return current;
          });

      assertThat(sameInstance).hasValue(0);
    }

    @Test
    void updating_a_missing_task_returns_empty_without_calling_the_mutation() {
      AtomicInteger calls = new AtomicInteger();

      Optional<TaskRecord> result =
          new RedisTaskStore(redis, PREFIX)
              .update(
                  TASK_ID,
                  current -> {
                    calls.incrementAndGet();
                    return current;
                  });

      assertThat(result).isEmpty();
      assertThat(calls).hasValue(0);
    }

    @Test
    void a_task_that_keeps_changing_under_the_update_gives_up_after_64_rounds() {
      RedisTaskStore store = new RedisTaskStore(redis, PREFIX);
      store.create(task());
      AtomicInteger rounds = new AtomicInteger();

      assertThatThrownBy(() ->
              store.update(
                  TASK_ID,
                  current -> {
                    rounds.incrementAndGet();
                    redis.opsForHash().increment(PREFIX + TASK_ID, "version", 1);
                    return current;
                  }))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage("Task " + TASK_ID + " is updated too often to apply a change");
      assertThat(rounds).hasValue(RedisTaskStore.MAX_ROUNDS);
    }
  }
}
