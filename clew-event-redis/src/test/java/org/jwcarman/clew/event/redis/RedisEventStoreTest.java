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
package org.jwcarman.clew.event.redis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.redis.testcontainers.RedisContainer;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.engine.event.EventRead;
import org.jwcarman.clew.engine.event.NewEvent;
import org.jwcarman.clew.engine.event.StoredEvent;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** What the contract does not say: the streams, positions no store makes, and transactions. */
@Testcontainers
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class RedisEventStoreTest {

  private static final String NAME = "shipped";
  private static final String KEY = "clew:events:" + NAME;

  /** The head of a log that has had no event. */
  private static final String START = "redis:0-0";

  @Container private static final RedisContainer REDIS = RedisFixture.container();

  private static LettuceConnectionFactory factory;

  private final StringRedisTemplate redis = RedisFixture.emptyTemplate(factory);

  /** Not started: nothing here subscribes. */
  private final RedisMessageListenerContainer channels = new RedisMessageListenerContainer();

  private final RedisEventStore store = new RedisEventStore(redis, channels, "clew:events:");

  @BeforeAll
  static void connect() {
    factory = RedisFixture.connectionFactory(REDIS);
  }

  @AfterAll
  static void disconnect() {
    factory.destroy();
  }

  private static NewEvent event(String id) {
    return new NewEvent(NAME, id, Instant.ofEpochMilli(1234), "{\"secret\":\"" + id + "\"}");
  }

  /** Adds an event as if the server's clock had read {@code id}'s time. */
  private void appendAt(String id) {
    redis.execute(
        RedisScript.of(
            "redis.call('XADD', KEYS[1], ARGV[1], 'id', ARGV[1], 'occurredAt', '0', 'data', '{}')"),
        List.of(KEY),
        id);
  }

  private List<String> stored() {
    return store.read(NAME, START, null, 10).events().stream().map(StoredEvent::eventId).toList();
  }

  @Nested
  class Streams {

    @Test
    void an_event_is_an_entry_of_its_names_stream_and_nothing_else_is_kept() {
      store.append(List.of(event("a")));
      store.trim(NAME, Instant.now().plusSeconds(60));
      store.append(List.of(event("b")));

      assertThat(redis.keys("*")).containsExactly(KEY);
      StoredEvent read = store.read(NAME, START, null, 10).events().getFirst();
      Object entries =
          redis.execute(
              RedisScript.of("return redis.call('XRANGE', KEYS[1], '-', '+')", List.class),
              List.of(KEY));
      assertThat(entries)
          .isEqualTo(
              List.of(
                  List.of(
                      read.position().substring("redis:".length()),
                      List.of("id", "b", "occurredAt", "1234", "data", "{\"secret\":\"b\"}"))));
      assertThat(read.position()).startsWith("redis:" + read.appendedAt().toEpochMilli() + "-");
    }

    @Test
    void a_blank_prefix_is_refused() {
      assertThatThrownBy(() -> new RedisEventStore(redis, channels, " "))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("The key prefix must not be blank");
    }

    @Test
    void append_times_never_decrease_when_the_servers_clock_goes_back() {
      appendAt("99999999999999-5");

      store.append(List.of(event("a")));

      assertThat(store.head(NAME)).isEqualTo("redis:99999999999999-6");
    }

    @Test
    void positions_are_compared_by_number_not_as_text() {
      appendAt("9-9");
      appendAt("9-10");
      appendAt("10-1");
      store.trim(NAME, Instant.ofEpochMilli(10));

      assertThat(store.read(NAME, "redis:9-9", null, 10).truncated()).isTrue();
      assertThat(store.read(NAME, "redis:9-10", null, 10).truncated()).isFalse();
    }
  }

  @Nested
  class Values_no_store_makes {

    @ParameterizedTest
    @ValueSource(
        strings = {
          "9223372036854775807-9223372036854775807",
          "18446744073709551615-18446744073709551615",
          "99999999999999999999-0",
          "1",
          "1-",
          "-",
          "+",
          "$",
          "(1-0",
          "1--1",
          "-1-0",
          "1-0-0",
          "1-0 COUNT"
        })
    void a_position_of_no_log_continues_from_the_head(String position) {
      store.append(List.of(event("a")));

      assertThat(store.read(NAME, "redis:" + position, null, 10))
          .isEqualTo(new EventRead(List.of(), store.head(NAME), true, true));
    }

    @ParameterizedTest
    @ValueSource(longs = {Long.MIN_VALUE, -1, 0})
    void times_before_1970_come_before_every_event(long millis) {
      Instant time = Instant.ofEpochMilli(millis);
      store.append(List.of(event("a")));

      store.trim(NAME, time);
      EventRead read = store.read(NAME, START, time, 10);

      assertThat(read.events()).hasSize(1);
      assertThat(read.truncated()).isFalse();
    }

    @Test
    void the_latest_time_comes_after_every_event() {
      Instant time = Instant.ofEpochMilli(Long.MAX_VALUE);
      store.append(List.of(event("a")));
      EventRead nothing = new EventRead(List.of(), store.head(NAME), true, true);

      assertThat(store.read(NAME, START, time, 10)).isEqualTo(nothing);
      store.trim(NAME, time);
      assertThat(store.read(NAME, START, null, 10)).isEqualTo(nothing);
    }
  }

  /** What eviction, or a failover to a replica without the events, leaves. */
  @Nested
  class A_lost_stream {

    @Test
    void its_readers_are_told_until_an_event_is_appended_again() {
      store.append(List.of(event("a")));
      String position = store.head(NAME);
      redis.delete(KEY);

      EventRead lost = store.read(NAME, position, null, 10);

      assertThat(lost).isEqualTo(new EventRead(List.of(), START, true, true));
      store.append(List.of(event("b")));
      assertThat(store.read(NAME, lost.next(), null, 10).events()).hasSize(1);
      assertThat(store.read(NAME, position, null, 10).truncated()).isFalse();
    }
  }

  @Nested
  class Failures {

    @Test
    void their_messages_hold_no_payload_and_no_position() {
      redis.opsForValue().set(KEY, "not a stream");
      List<NewEvent> events = List.of(event("hidden"));

      assertThatThrownBy(() -> store.append(events))
          .hasStackTraceContaining("WRONGTYPE")
          .satisfies(e -> assertThat(messages(e)).noneMatch(m -> m.contains("hidden")));
      assertThatThrownBy(() -> store.read(NAME, "redis:12345-6", null, 10))
          .hasStackTraceContaining("WRONGTYPE")
          .satisfies(e -> assertThat(messages(e)).noneMatch(m -> m.contains("12345-6")));
    }

    private static List<String> messages(Throwable failure) {
      return Stream.iterate(failure, Objects::nonNull, Throwable::getCause)
          .map(String::valueOf)
          .toList();
    }
  }

  /** Spring binds a connection in MULTI to a transaction that uses a transactional template. */
  @Nested
  class In_a_transaction_that_uses_redis {

    private final TransactionTemplate transaction = new TransactionTemplate(new NoResource());

    /** The application's own template, on the connection factory the store shares. */
    private final StringRedisTemplate transactional = transactional();

    private static StringRedisTemplate transactional() {
      StringRedisTemplate template = new StringRedisTemplate(factory);
      template.setEnableTransactionSupport(true);
      return template;
    }

    /** Appends when the transaction has committed, as clew's bridge does. */
    private void appendAfterwards(String id) {
      TransactionSynchronizationManager.registerSynchronization(
          new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
              store.append(List.of(event(id)));
            }
          });
    }

    @Test
    void an_append_after_the_commit_is_stored_whichever_came_first() {
      transaction.executeWithoutResult(_ -> {
        appendAfterwards("before");
        transactional.opsForValue().set("other", "1");
        appendAfterwards("after");
      });

      assertThat(stored()).containsExactlyInAnyOrder("before", "after");
      assertThat(redis.opsForValue().get("other")).isEqualTo("1");
    }

    @Test
    void a_read_in_multi_fails_saying_why() {
      transaction.executeWithoutResult(_ -> {
        transactional.opsForValue().set("other", "1");

        assertThatThrownBy(() -> store.head(NAME))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage(
                "Redis has only queued the read: do not read events in a transaction that uses a"
                    + " Redis template with transaction support");
      });
    }
  }

  /** Runs transactions that have no resource of their own. */
  private static final class NoResource extends AbstractPlatformTransactionManager {

    private static final long serialVersionUID = 1L;

    @Override
    protected Object doGetTransaction() {
      return new Object();
    }

    @Override
    protected void doBegin(Object transaction, TransactionDefinition definition) {
      // Nothing to begin.
    }

    @Override
    protected void doCommit(DefaultTransactionStatus status) {
      // Nothing to commit.
    }

    @Override
    protected void doRollback(DefaultTransactionStatus status) {
      // Nothing to roll back.
    }
  }
}
