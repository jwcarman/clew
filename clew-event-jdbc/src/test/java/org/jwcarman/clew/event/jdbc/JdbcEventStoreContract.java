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
package org.jwcarman.clew.event.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.assertj.core.api.Assertions.entry;
import static org.awaitility.Awaitility.await;

import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.TimeZone;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.access.HandlerAccess;
import org.jwcarman.clew.engine.event.EventAppender;
import org.jwcarman.clew.engine.event.EventCatalog;
import org.jwcarman.clew.engine.event.EventRead;
import org.jwcarman.clew.engine.event.EventStore;
import org.jwcarman.clew.engine.event.NewEvent;
import org.jwcarman.clew.engine.event.StoredEvent;
import org.jwcarman.clew.engine.observe.ClewObservations;
import org.jwcarman.clew.engine.tool.ToolSchemaGenerator;
import org.jwcarman.clew.event.tck.EventStoreContract;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.orm.jpa.EntityManagerFactoryUtils;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.vendor.HibernateJpaDialect;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * What a {@link JdbcEventStore} must do on every database: the contract, and how it takes part in
 * transactions.
 */
abstract class JdbcEventStoreContract extends EventStoreContract {

  private static final Duration LONG = Duration.ofSeconds(30);

  private final JdbcEventFixture.MutableClock clock = new JdbcEventFixture.MutableClock();
  private final JdbcEventStore store = JdbcEventFixture.store(database().pool(), clock);
  private final JdbcTemplate jdbc = new JdbcTemplate(database().pool());

  /** The database of the test class. */
  abstract JdbcEventFixture database();

  @Override
  protected EventStore store() {
    return store;
  }

  @Override
  protected void advance(Duration duration) {
    clock.advance(duration);
  }

  /** Each append is a transaction that a server database writes to disk. */
  @Override
  protected Duration timeout() {
    return Duration.ofMinutes(3);
  }

  private static NewEvent event(String name, String eventId) {
    return new NewEvent(name, eventId, Instant.EPOCH, "{}");
  }

  private static List<String> ids(EventRead read) {
    return read.events().stream().map(StoredEvent::eventId).toList();
  }

  private static EventRead readAll(EventStore store, String name) {
    return store.read(name, "jdbc:0", null, 100_000);
  }

  private List<String> stored(String name) {
    return ids(readAll(store, name));
  }

  private static TransactionTemplate transaction(DataSource dataSource, int propagation) {
    TransactionTemplate template = new TransactionTemplate(new JdbcTransactionManager(dataSource));
    template.setPropagationBehavior(propagation);
    return template;
  }

  private TransactionTemplate transaction() {
    return transaction(database().pool(), TransactionDefinition.PROPAGATION_REQUIRED);
  }

  /** The caller's transaction. */
  @Nested
  class Transactions {

    @Test
    void the_store_joins_transactions() {
      assertThat(store.joinsTransactions()).isTrue();
    }

    @Test
    void a_rolled_back_transaction_leaves_no_event() {
      String name = eventLog();
      store.append(List.of(event(name, "before")));

      transaction()
          .executeWithoutResult(status -> {
            store.append(List.of(event(name, "undone"), event(name, "undone too")));
            status.setRollbackOnly();
          });
      store.append(List.of(event(name, "after")));

      EventRead read = readAll(store, name);
      assertThat(ids(read)).containsExactly("before", "after");
      assertThat(read.truncated()).isFalse();
      assertThat(read.next()).isEqualTo("jdbc:2").isEqualTo(store.head(name));
    }

    /** The event is written on the caller's connection, not on one of its own. */
    @Test
    void an_event_is_seen_only_once_the_transaction_commits() {
      String name = eventLog();

      transaction()
          .executeWithoutResult(_ -> {
            store.append(List.of(event(name, "a")));
            assertThat(onAnotherThread(() -> stored(name))).isEmpty();
          });

      assertThat(stored(name)).containsExactly("a");
    }

    /**
     * The failure that matters most: a reader goes past a position whose event commits later. The
     * second transaction must wait to take its position until the first has ended.
     */
    @Test
    void a_slower_transaction_cannot_commit_a_lower_position_after_a_higher_one_was_read()
        throws Exception {
      String name = eventLog();
      store.append(List.of(event(name, "first")));
      CountDownLatch appended = new CountDownLatch(1);
      CountDownLatch commit = new CountDownLatch(1);
      try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
        Future<?> slow =
            executor.submit(() ->
                transaction()
                    .executeWithoutResult(_ -> {
                      store.append(List.of(event(name, "slow")));
                      appended.countDown();
                      awaitLatch(commit);
                    }));
        awaitLatch(appended);
        Future<?> fast = executor.submit(() -> store.append(List.of(event(name, "fast"))));

        await().during(Duration.ofMillis(300)).atMost(LONG).until(() -> !fast.isDone());
        EventRead meanwhile = store.read(name, "jdbc:0", null, 10);
        commit.countDown();
        slow.get(30, TimeUnit.SECONDS);
        fast.get(30, TimeUnit.SECONDS);

        assertThat(ids(meanwhile)).containsExactly("first");
        assertThat(meanwhile.endOfLog()).isTrue();
        assertThat(ids(store.read(name, meanwhile.next(), null, 10)))
            .containsExactly("slow", "fast");
      }
    }

    @Test
    void opposite_publish_orders_do_not_deadlock() throws Exception {
      String one = eventLog();
      String other = eventLog();
      EventAppender appender = appender();
      CyclicBarrier start = new CyclicBarrier(2);
      try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
        List<Future<?>> publishers =
            Stream.of(List.of(one, other), List.of(other, one))
                .<Future<?>>map(names ->
                    executor.submit(() -> {
                      for (int i = 0; i < 200; i++) {
                        start.await(30, TimeUnit.SECONDS);
                        transaction()
                            .executeWithoutResult(_ ->
                                appender.append(names.stream().map(n -> event(n, n)).toList()));
                      }
                      return null;
                    }))
                .toList();
        await()
            .atMost(Duration.ofMinutes(2))
            .until(() -> publishers.stream().allMatch(Future::isDone));
        for (Future<?> publisher : publishers) {
          publisher.get();
        }
      }
      assertThat(stored(one)).hasSize(400);
      assertThat(stored(other)).hasSize(400);
    }

    /** Appends of a name that has no counter row yet must not fail one another's transactions. */
    @Test
    void first_appends_of_one_name_at_once_all_commit() throws Exception {
      try (ExecutorService executor = Executors.newFixedThreadPool(8)) {
        for (int round = 0; round < 20; round++) {
          String name = eventLog();
          CyclicBarrier start = new CyclicBarrier(8);
          List<? extends Future<?>> writers =
              IntStream.range(0, 8)
                  .mapToObj(i ->
                      executor.submit(() -> {
                        start.await(30, TimeUnit.SECONDS);
                        transaction()
                            .executeWithoutResult(_ -> store.append(List.of(event(name, "" + i))));
                        return null;
                      }))
                  .toList();
          for (Future<?> writer : writers) {
            writer.get(30, TimeUnit.SECONDS);
          }
          assertThat(readAll(store, name).events())
              .extracting(StoredEvent::position)
              .containsExactlyElementsOf(
                  IntStream.rangeClosed(1, 8).mapToObj(n -> "jdbc:" + n).toList());
        }
      }
    }

    /**
     * After the inner transaction, Spring says that none is active, but the ended one's connection
     * is still bound to the thread. What is written to it is rolled back when it is returned.
     */
    @Test
    void an_event_published_after_a_new_transaction_in_after_completion_is_stored() {
      String name = eventLog();
      DataSource manualCommit = database().manualCommit();
      JdbcEventStore published = JdbcEventFixture.store(manualCommit, clock);

      transaction(manualCommit, TransactionDefinition.PROPAGATION_REQUIRED)
          .executeWithoutResult(_ ->
              TransactionSynchronizationManager.registerSynchronization(
                  new TransactionSynchronization() {
                    @Override
                    public void afterCompletion(int status) {
                      transaction(manualCommit, TransactionDefinition.PROPAGATION_REQUIRES_NEW)
                          .executeWithoutResult(
                              _ -> published.append(List.of(event(name, "inner"))));
                      assertThat(TransactionSynchronizationManager.isActualTransactionActive())
                          .isFalse();
                      published.append(List.of(event(name, "late")));
                    }
                  }));

      assertThat(stored(name)).containsExactly("inner", "late");
    }

    @Test
    void a_pool_with_auto_commit_off_stores_and_reads() {
      String name = eventLog();
      JdbcEventStore manual = JdbcEventFixture.store(database().manualCommit(), clock);

      manual.append(List.of(event(name, "a"), event(name, "b")));
      manual.trim(name, clock.instant().plusMillis(1));
      manual.append(List.of(event(name, "c")));

      assertThat(ids(readAll(manual, name))).containsExactly("c");
      assertThat(readAll(store, name)).isEqualTo(readAll(manual, name));
    }

    /**
     * A read sees what is committed, not what the caller's transaction saw first or has yet to
     * commit: a client given an uncommitted position would miss the event that takes it over.
     */
    @Test
    void a_read_inside_a_transaction_sees_exactly_what_is_committed() {
      String name = eventLog();
      store.append(List.of(event(name, "a")));

      transaction()
          .executeWithoutResult(_ -> {
            jdbc.queryForList("SELECT position FROM clew_event");
            onAnotherThread(() -> {
              store.append(List.of(event(name, "b")));
              return null;
            });
            assertThat(stored(name)).containsExactly("a", "b");
            store.append(List.of(event(name, "uncommitted")));
            assertThat(stored(name)).containsExactly("a", "b");
            assertThat(store.head(name)).isEqualTo("jdbc:2");
            assertThat(store.heads(List.of(name))).containsExactly(entry(name, "jdbc:2"));
          });
    }

    /** At repeatable read, MySQL's default, the transaction still sees the counter as it was. */
    @Test
    void a_transaction_that_read_before_another_append_takes_the_next_position() {
      String name = eventLog();
      store.append(List.of(event(name, "a")));

      transaction()
          .executeWithoutResult(_ -> {
            jdbc.queryForList("SELECT position FROM clew_event_counter");
            onAnotherThread(() -> {
              store.append(List.of(event(name, "b")));
              return null;
            });
            store.append(List.of(event(name, "c")));
          });

      assertThat(stored(name)).containsExactly("a", "b", "c");
    }

    @Test
    void a_read_only_connection_can_read() {
      String name = eventLog();
      store.append(List.of(event(name, "a")));
      JdbcEventStore readOnly = JdbcEventFixture.store(database().readOnly(), clock);

      assertThat(readOnly.head(name)).isEqualTo("jdbc:1");
      assertThat(ids(readAll(readOnly, name))).containsExactly("a");
    }

    private EventAppender appender() {
      JsonMapper mapper = JsonMapper.builder().build();
      EventCatalog none =
          EventCatalog.of(List.of(), new ToolSchemaGenerator(mapper), HandlerAccess.OPEN);
      return new EventAppender(none, store, mapper, clock, ClewObservations.NOOP);
    }
  }

  /** Hibernate writes its entities when the transaction is flushed, at the latest at its commit. */
  @Nested
  class Jpa {

    private final JpaTransactionManager manager = manager();
    private final TransactionTemplate transaction = new TransactionTemplate(manager);
    private final JdbcEventStore jpaStore =
        new JdbcEventStore(
            database().pool(),
            manager,
            JdbcEventFixture.PREFIX,
            JdbcEventFixture.READ_TIMEOUT,
            clock);

    private JpaTransactionManager manager() {
      JpaTransactionManager jpa = new JpaTransactionManager(database().jpa());
      jpa.setJpaDialect(new HibernateJpaDialect());
      jpa.setDataSource(database().pool());
      return jpa;
    }

    private EntityManager entities() {
      return Objects.requireNonNull(
          EntityManagerFactoryUtils.getTransactionalEntityManager(database().jpa()));
    }

    /** What is committed, as a persistence context of its own reads it. */
    private Optional<String> state(String id) {
      try (EntityManager reader = database().jpa().createEntityManager()) {
        return Optional.ofNullable(reader.find(Shipment.class, id)).map(Shipment::state);
      }
    }

    @Test
    void entities_and_events_commit_together() {
      String name = eventLog();

      transaction.executeWithoutResult(_ -> {
        entities().persist(new Shipment(name, "new"));
        jpaStore.append(List.of(event(name, "a")));
        assertThat(onAnotherThread(() -> state(name))).isEmpty();
        assertThat(onAnotherThread(() -> stored(name))).isEmpty();
      });

      assertThat(state(name)).contains("new");
      assertThat(stored(name)).containsExactly("a");
    }

    @Test
    void entities_and_events_roll_back_together() {
      String name = eventLog();

      transaction.executeWithoutResult(status -> {
        entities().persist(new Shipment(name, "new"));
        jpaStore.append(List.of(event(name, "a")));
        status.setRollbackOnly();
      });

      assertThat(state(name)).isEmpty();
      assertThat(stored(name)).isEmpty();
      assertThat(jpaStore.head(name)).isEqualTo("jdbc:0");
    }

    /**
     * One transaction has written the row and then publishes; the other publishes and has yet to
     * write the row. If the other locked the counter first, each would wait for the other.
     */
    @Test
    void publishers_that_change_the_same_entity_do_not_deadlock() throws Exception {
      String name = eventLog();
      transaction.executeWithoutResult(_ -> entities().persist(new Shipment(name, "new")));
      jpaStore.append(List.of(event(name, "first")));
      CountDownLatch written = new CountDownLatch(1);
      CountDownLatch appending = new CountDownLatch(1);
      try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
        Future<?> late =
            executor.submit(() -> {
              awaitLatch(written);
              transaction.executeWithoutResult(_ -> {
                entities().find(Shipment.class, name).setState("late");
                appending.countDown();
                jpaStore.append(List.of(event(name, "late")));
              });
            });
        Future<?> early =
            executor.submit(() ->
                transaction.executeWithoutResult(_ -> {
                  entities().find(Shipment.class, name).setState("early");
                  entities().flush();
                  written.countDown();
                  awaitLatch(appending);
                  await().during(Duration.ofMillis(300)).atMost(LONG).until(() -> !late.isDone());
                  jpaStore.append(List.of(event(name, "early")));
                }));
        early.get(60, TimeUnit.SECONDS);
        late.get(60, TimeUnit.SECONDS);
      }

      assertThat(state(name)).contains("late");
      assertThat(stored(name)).containsExactly("first", "early", "late");
    }
  }

  /** What the rows hold. */
  @Nested
  class Rows {

    @Test
    void a_node_with_a_slower_clock_does_not_take_append_times_back() {
      String name = eventLog();
      Clock slower = Clock.offset(clock, Duration.ofMinutes(-5));
      JdbcEventStore slowNode = JdbcEventFixture.store(database().pool(), slower);

      store.append(List.of(event(name, "a")));
      slowNode.append(List.of(event(name, "b"), event(name, "c")));

      assertThat(readAll(slowNode, name).events())
          .extracting(StoredEvent::appendedAt)
          .containsOnly(clock.instant());
      store.trim(name, clock.instant());
      assertThat(stored(name)).containsExactly("a", "b", "c");
    }

    @Test
    void times_do_not_depend_on_the_jvm_time_zone() {
      String name = eventLog();
      // In Los Angeles this local time did not exist: the clocks went forward over it.
      Instant occurredAt = Instant.parse("2026-03-08T02:30:00.123Z");
      TimeZone original = TimeZone.getDefault();
      EventRead written;
      EventRead elsewhere;
      try {
        TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"));
        store.append(List.of(new NewEvent(name, "a", occurredAt, "{}")));
        written = readAll(store, name);
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"));
        elsewhere = store.read(name, "jdbc:0", clock.instant(), 10);
        store.trim(name, clock.instant());
      } finally {
        TimeZone.setDefault(original);
      }

      StoredEvent stored = written.events().getFirst();
      assertThat(stored.occurredAt()).isEqualTo(occurredAt);
      assertThat(stored.appendedAt()).isEqualTo(clock.instant());
      assertThat(elsewhere).isEqualTo(written).isEqualTo(readAll(store, name));
    }

    @Test
    void names_that_differ_in_case_accents_or_trailing_spaces_are_separate_logs() {
      String name = eventLog();
      List<String> names = List.of(name, name.toUpperCase(), name.replace('e', 'é'), name + " ");
      names.forEach(each -> store.append(List.of(event(each, "<" + each + ">"))));

      assertThat(names)
          .allSatisfy(each -> assertThat(stored(each)).containsExactly("<" + each + ">"));
      assertThat(store.heads(names))
          .containsOnlyKeys(names)
          .allSatisfy((_, head) -> assertThat(head).isEqualTo("jdbc:1"));
    }

    /**
     * MariaDB makes the trim wait for the append, as it also locks the row after those it drops.
     */
    @Test
    void a_trim_and_an_open_transaction_that_has_appended_both_succeed() throws Exception {
      String name = eventLog();
      store.append(List.of(event(name, "old"), event(name, "old too")));
      clock.advance(Duration.ofMillis(5));
      try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
        Future<?> trim =
            transaction()
                .execute(_ -> {
                  store.append(List.of(event(name, "new")));
                  Future<?> started = executor.submit(() -> store.trim(name, clock.instant()));
                  await()
                      .during(Duration.ofMillis(300))
                      .atMost(LONG)
                      .until(() -> stored(name).isEmpty() || !started.isDone());
                  store.append(List.of(event(name, "newer")));
                  return started;
                });
        trim.get(30, TimeUnit.SECONDS);
      }

      assertThat(stored(name)).containsExactly("new", "newer");
    }

    /** Several batches of the trim, so that appends wait for one of them at most. */
    @Test
    void a_large_backlog_is_trimmed_to_the_last_event_before_the_time() {
      String name = eventLog();
      store.append(IntStream.range(0, 2_500).mapToObj(i -> event(name, "old-" + i)).toList());
      clock.advance(Duration.ofMillis(5));
      store.append(List.of(event(name, "kept")));

      store.trim(name, clock.instant());

      EventRead read = readAll(store, name);
      assertThat(ids(read)).containsExactly("kept");
      assertThat(read.truncated()).isTrue();
      assertThat(store.read(name, "jdbc:2500", null, 10).truncated()).isFalse();
    }

    /**
     * Drivers quote the row: PostgreSQL's names every value of a failed batch. Here the counter's
     * row is gone, so the next event takes a position that is in use.
     */
    @Test
    void a_failed_insert_says_nothing_of_the_event() {
      String name = eventLog();
      store.append(List.of(event(name, "a")));
      jdbc.update("DELETE FROM clew_event_counter WHERE name = ?", name);
      List<NewEvent> refused =
          List.of(new NewEvent(name, "PD-7781", Instant.EPOCH, "{\"card\":\"4111\"}"));

      DataAccessException failure =
          catchThrowableOfType(DataAccessException.class, () -> store.append(refused));

      assertThat(failure).isInstanceOf(DataIntegrityViolationException.class);
      assertThat(Stream.iterate((Throwable) failure, t -> t != null, Throwable::getCause))
          .allSatisfy(each -> {
            assertThat(each.getSuppressed()).isEmpty();
            assertThat(each.toString())
                .contains("SQLState 23")
                .doesNotContain("4111", "PD-7781", name);
          });
    }
  }

  /** Runs {@code work} outside the transaction bound to this thread. */
  private static <T> T onAnotherThread(Callable<T> work) {
    try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
      return executor.submit(work).get(30, TimeUnit.SECONDS);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private static void awaitLatch(CountDownLatch latch) {
    await().atMost(LONG).until(() -> latch.getCount() == 0);
  }
}
