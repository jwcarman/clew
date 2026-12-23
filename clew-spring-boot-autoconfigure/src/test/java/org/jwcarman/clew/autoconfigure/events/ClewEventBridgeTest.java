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
package org.jwcarman.clew.autoconfigure.events;

import static io.micrometer.observation.tck.TestObservationRegistryAssert.assertThat;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.tck.TestObservationRegistry;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.h2.jdbcx.JdbcConnectionPool;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.event.ClewEventContext;
import org.jwcarman.clew.api.event.ClewEventOccurrence;
import org.jwcarman.clew.api.event.ClewEventPage;
import org.jwcarman.clew.api.event.ClewEventReadContext;
import org.jwcarman.clew.api.event.ClewEventSource;
import org.jwcarman.clew.autoconfigure.ClewEngineAutoConfiguration;
import org.jwcarman.clew.autoconfigure.ClewTestRunners;
import org.jwcarman.clew.autoconfigure.LogCapture;
import org.jwcarman.clew.autoconfigure.events.elsewhere.Elsewhere;
import org.jwcarman.clew.autoconfigure.events.published.Published;
import org.jwcarman.clew.engine.event.EventCatalog;
import org.jwcarman.clew.engine.event.EventRead;
import org.jwcarman.clew.engine.event.EventStore;
import org.jwcarman.clew.engine.event.NewEvent;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.autoconfigure.AutoConfigurationPackage;
import org.springframework.boot.autoconfigure.AutoConfigurationPackages;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.SimpleApplicationEventMulticaster;
import org.springframework.context.support.AbstractApplicationContext;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewEventBridgeTest {

  private static final String EVENTS = "org.jwcarman.clew.autoconfigure.events";
  private static final String KEY = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=";
  private static final Instant EARLIER = Instant.parse("2026-01-01T00:00:00Z");

  private final JdbcConnectionPool database =
      JdbcConnectionPool.create(
          "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
  private final JdbcTemplate jdbc = new JdbcTemplate(database);
  private final PlatformTransactionManager transactions =
      new DataSourceTransactionManager(database);

  @AfterEach
  void close_the_pool() {
    database.dispose();
  }

  // ---------------------------------------------------------------- fixtures

  /** One call to a store. */
  record Append(List<String> names, boolean inTransaction, Thread thread) {}

  /** A store that keeps the ids: in the caller's transaction, in a table, if it joins one. */
  private final class TestStore implements EventStore {

    private final boolean joins;
    private final List<Append> appends = new CopyOnWriteArrayList<>();
    private final List<String> kept = new CopyOnWriteArrayList<>();
    private RuntimeException failure;

    /** Runs while a joining store has a connection. */
    private Runnable whileConnected = () -> {};

    TestStore(boolean joins) {
      this.joins = joins;
      jdbc.execute(
          "create table if not exists event"
              + " (position bigint generated always as identity, id varchar(100))");
    }

    @Override
    public void append(List<NewEvent> events) {
      appends.add(
          new Append(
              events.stream().map(NewEvent::name).toList(),
              TransactionSynchronizationManager.isActualTransactionActive(),
              Thread.currentThread()));
      if (failure != null) {
        throw failure;
      }
      List<String> ids = events.stream().map(NewEvent::eventId).toList();
      if (joins) {
        jdbc.execute(
            (ConnectionCallback<Integer>)
                connection -> {
                  whileConnected.run();
                  try (PreparedStatement insert =
                      connection.prepareStatement("insert into event (id) values (?)")) {
                    for (String id : ids) {
                      insert.setString(1, id);
                      insert.executeUpdate();
                    }
                    return ids.size();
                  }
                });
      } else {
        kept.addAll(ids);
      }
    }

    List<String> stored() {
      return joins
          ? jdbc.queryForList("select id from event order by position", String.class)
          : List.copyOf(kept);
    }

    @Override
    public String head(String name) {
      return "0";
    }

    @Override
    public EventRead read(String name, String after, Instant notBefore, int limit) {
      return new EventRead(List.of(), after, false, true);
    }

    @Override
    public void trim(String name, Instant appendedBefore) {
      // not under test
    }

    @Override
    public boolean joinsTransactions() {
      return joins;
    }
  }

  static class Supplier implements ClewEventSource<Published.Supplied, Void, Long> {
    @Override
    public Long head(Void subscription, ClewEventContext ctx) {
      return 0L;
    }

    @Override
    public ClewEventPage<Published.Supplied, Long> read(
        Long after, Void subscription, ClewEventReadContext ctx) {
      return ClewEventPage.of(List.of(), after);
    }
  }

  /** Publishes while the context is still creating its beans. */
  static class PublishesEarly implements InitializingBean {
    private final ApplicationEventPublisher publisher;

    PublishesEarly(ApplicationEventPublisher publisher) {
      this.publisher = publisher;
    }

    @Override
    public void afterPropertiesSet() {
      publisher.publishEvent(removed("early"));
    }
  }

  /** What a listener hears of after the commit. */
  record OrderPlaced(int id) {}

  @Configuration(proxyBeanMethods = false)
  @EnableTransactionManagement
  static class AfterCommitListener {
    private Runnable service;

    /** Its phase is AFTER_COMMIT. */
    @TransactionalEventListener
    public void placed(OrderPlaced event) {
      service.run();
    }
  }

  @Configuration(proxyBeanMethods = false)
  @AutoConfigurationPackage(basePackages = "org.jwcarman.clew.autoconfigure.events.elsewhere")
  static class AddsAPackage {}

  // ---------------------------------------------------------------- helpers

  private static ApplicationContextRunner application() {
    return ClewTestRunners.applicationContext()
        .withConfiguration(
            AutoConfigurations.of(
                ClewEngineAutoConfiguration.class,
                ClewEventsAutoConfiguration.class,
                ClewEventsOffAutoConfiguration.class))
        .withInitializer(context ->
            AutoConfigurationPackages.register(
                (BeanDefinitionRegistry) context, Published.class.getPackageName()));
  }

  private static ApplicationContextRunner serving(TestStore store) {
    return application()
        .withPropertyValues("clew.events.enabled=true", "clew.encryption.active-key=" + KEY)
        .withBean(EventStore.class, () -> store);
  }

  private static void run(TestStore store, Consumer<ApplicationEventPublisher> test) {
    serving(store)
        .run(context -> {
          assertThat(context).hasNotFailed();
          test.accept(context);
        });
  }

  private static ClewEventOccurrence<?> removed(String id) {
    return ClewEventOccurrence.of(id, EARLIER, new Published.Removed(id));
  }

  private static ClewEventOccurrence<?> added(String id) {
    return ClewEventOccurrence.of(id, EARLIER, new Published.Added(id));
  }

  private void inTransaction(Runnable work) {
    inTransaction(TransactionDefinition.PROPAGATION_REQUIRED, work);
  }

  private void inTransaction(int propagation, Runnable work) {
    template(propagation).executeWithoutResult(status -> work.run());
  }

  private void rolledBack(int propagation, Runnable work) {
    template(propagation)
        .executeWithoutResult(status -> {
          work.run();
          status.setRollbackOnly();
        });
  }

  private TransactionTemplate template(int propagation) {
    TransactionTemplate template = new TransactionTemplate(transactions);
    template.setPropagationBehavior(propagation);
    return template;
  }

  private static void beforeCommit(Runnable work) {
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void beforeCommit(boolean readOnly) {
            work.run();
          }
        });
  }

  private static void afterCommit(Runnable work) {
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void afterCommit() {
            work.run();
          }
        });
  }

  private static void afterCompletion(Runnable work) {
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void afterCompletion(int status) {
            work.run();
          }
        });
  }

  /** Late events are stored on threads of their own, in any order. */
  private static void awaitStored(TestStore store, String... ids) {
    await().untilAsserted(() -> assertThat(store.stored()).containsExactlyInAnyOrder(ids));
  }

  private static List<String> logged(Level level, Runnable work) {
    return LogCapture.capture(EVENTS, level, work).stream()
        .map(event -> event.getLevel() + " " + event.getFormattedMessage())
        .toList();
  }

  // ---------------------------------------------------------------- tests

  @Nested
  class Outside_a_transaction {

    @Test
    void outside_a_transaction_the_event_is_stored_at_once() {
      TestStore store = new TestStore(false);
      run(
          store,
          publisher -> {
            publisher.publishEvent(new Published.Removed("r-1"));
            assertThat(store.kept).hasSize(1);

            publisher.publishEvent(removed("given"));
            assertThat(store.kept).hasSize(2).endsWith("given");
          });
    }

    @Test
    void a_store_that_fails_throws_to_the_publisher() {
      TestStore store = new TestStore(false);
      store.failure = new IllegalStateException("store down");
      Published.Removed event = new Published.Removed("r-1");

      run(
          store,
          publisher ->
              assertThatThrownBy(() -> publisher.publishEvent(event)).isSameAs(store.failure));
    }

    @Test
    void an_asynchronous_multicaster_still_stores_on_the_publishers_thread() {
      TestStore store = new TestStore(true);
      serving(store)
          .withBean(
              AbstractApplicationContext.APPLICATION_EVENT_MULTICASTER_BEAN_NAME,
              SimpleApplicationEventMulticaster.class,
              () -> {
                SimpleApplicationEventMulticaster multicaster =
                    new SimpleApplicationEventMulticaster();
                multicaster.setTaskExecutor(Thread::startVirtualThread);
                return multicaster;
              })
          .run(context -> {
            context.publishEvent(removed("r-1"));
            inTransaction(() -> context.publishEvent(removed("r-2")));

            assertThat(store.stored()).containsExactly("r-1", "r-2");
            assertThat(store.appends)
                .extracting(Append::thread)
                .containsOnly(Thread.currentThread());
          });
    }
  }

  @Nested
  class In_a_transaction {

    @Test
    void after_commit_for_a_non_joining_store() {
      TestStore store = new TestStore(false);
      run(
          store,
          publisher -> {
            inTransaction(() -> {
              publisher.publishEvent(removed("r-1"));
              publisher.publishEvent(added("a-1"));
              beforeCommit(() -> assertThat(store.kept).isEmpty());
              assertThat(store.kept).isEmpty();
            });

            assertThat(store.appends)
                .singleElement()
                .satisfies(
                    append -> assertThat(append.names()).containsExactly("added", "removed"));
            assertThat(store.kept).containsExactly("a-1", "r-1");
          });
    }

    @Test
    void a_joining_store_gets_one_sorted_batch_before_commit() {
      TestStore store = new TestStore(true);
      run(
          store,
          publisher -> {
            inTransaction(() -> {
              publisher.publishEvent(removed("r-1"));
              publisher.publishEvent(added("a-1"));
              publisher.publishEvent(removed("r-2"));
              assertThat(store.appends).isEmpty();
            });

            assertThat(store.appends)
                .singleElement()
                .satisfies(append -> {
                  assertThat(append.names()).containsExactly("added", "removed", "removed");
                  assertThat(append.inTransaction()).isTrue();
                });
            assertThat(store.stored()).containsExactly("a-1", "r-1", "r-2");
          });
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void a_rolled_back_transaction_stores_nothing(boolean joins) {
      TestStore store = new TestStore(joins);
      run(
          store,
          publisher -> {
            rolledBack(
                TransactionDefinition.PROPAGATION_REQUIRED,
                () -> publisher.publishEvent(removed("r-1")));

            assertThat(store.appends).isEmpty();
            assertThat(store.stored()).isEmpty();
          });
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void a_commit_that_fails_stores_nothing(boolean joins) {
      TestStore store = new TestStore(joins);
      IllegalStateException refused = new IllegalStateException("refused");
      run(
          store,
          publisher -> {
            Runnable failing =
                () -> {
                  publisher.publishEvent(removed("r-1"));
                  beforeCommit(() -> {
                    throw refused;
                  });
                };

            assertThatThrownBy(() -> inTransaction(failing)).isSameAs(refused);
            assertThat(store.stored()).isEmpty();
          });
    }

    @Test
    void a_payload_that_cannot_be_written_is_refused_at_once() {
      TestStore store = new TestStore(false);
      Published.Unwritable event = new Published.Unwritable("s3cret");
      run(
          store,
          publisher ->
              inTransaction(() ->
                  assertThatThrownBy(() -> publisher.publishEvent(event))
                      .isInstanceOf(IllegalArgumentException.class)
                      .hasMessageContaining("unwritable")));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void a_new_transaction_inside_one_has_its_own_events(boolean joins) {
      TestStore store = new TestStore(joins);
      run(
          store,
          publisher -> {
            inTransaction(() -> {
              publisher.publishEvent(removed("outer-1"));
              rolledBack(
                  TransactionDefinition.PROPAGATION_REQUIRES_NEW,
                  () -> publisher.publishEvent(removed("inner-1")));
              publisher.publishEvent(removed("outer-2"));
            });
            assertThat(store.stored()).containsExactly("outer-1", "outer-2");

            rolledBack(
                TransactionDefinition.PROPAGATION_REQUIRED,
                () -> {
                  publisher.publishEvent(removed("outer-3"));
                  inTransaction(
                      TransactionDefinition.PROPAGATION_REQUIRES_NEW,
                      () -> publisher.publishEvent(removed("inner-2")));
                });
            assertThat(store.stored()).containsExactly("outer-1", "outer-2", "inner-2");
          });
    }

    /** Records what happens; nothing in clew handles savepoints. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void an_event_published_before_a_savepoint_rollback_is_still_stored(boolean joins) {
      TestStore store = new TestStore(joins);
      run(
          store,
          publisher -> {
            inTransaction(() ->
                rolledBack(
                    TransactionDefinition.PROPAGATION_NESTED,
                    () -> publisher.publishEvent(removed("nested"))));

            assertThat(store.stored()).containsExactly("nested");
          });
    }
  }

  @Nested
  class While_a_transaction_ends {

    @Test
    void from_a_later_before_commit_a_joining_store_writes_after_the_commit() {
      TestStore store = new TestStore(true);
      run(
          store,
          publisher -> {
            inTransaction(() -> {
              publisher.publishEvent(removed("r-1"));
              beforeCommit(() -> publisher.publishEvent(removed("r-2")));
            });

            awaitStored(store, "r-1", "r-2");
            assertThat(store.appends)
                .extracting(Append::inTransaction)
                .containsExactly(true, false);
          });
    }

    @Test
    void from_a_later_before_commit_an_event_rolls_back_with_the_transaction() {
      TestStore store = new TestStore(true);
      IllegalStateException refused = new IllegalStateException("refused");
      run(
          store,
          publisher -> {
            Runnable failing =
                () -> {
                  publisher.publishEvent(removed("r-1"));
                  beforeCommit(() -> {
                    publisher.publishEvent(removed("r-2"));
                    throw refused;
                  });
                };

            assertThatThrownBy(() -> inTransaction(failing)).isSameAs(refused);
            assertThat(store.stored()).isEmpty();
          });
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void a_first_event_from_before_commit_is_stored_only_if_it_commits(boolean joins) {
      TestStore store = new TestStore(joins);
      IllegalStateException refused = new IllegalStateException("refused");
      run(
          store,
          publisher -> {
            inTransaction(() -> beforeCommit(() -> publisher.publishEvent(removed("r-1"))));
            Runnable failing =
                () ->
                    beforeCommit(() -> {
                      publisher.publishEvent(removed("r-2"));
                      throw refused;
                    });

            assertThatThrownBy(() -> inTransaction(failing)).isSameAs(refused);
            awaitStored(store, "r-1");
          });
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void from_after_commit_an_event_is_stored_outside_the_transaction(boolean joins) {
      TestStore store = new TestStore(joins);
      run(
          store,
          publisher -> {
            inTransaction(() -> {
              publisher.publishEvent(removed("r-1"));
              afterCommit(() -> publisher.publishEvent(removed("r-2")));
            });
            inTransaction(() -> afterCommit(() -> publisher.publishEvent(removed("r-3"))));
            inTransaction(() -> afterCompletion(() -> publisher.publishEvent(removed("r-4"))));

            awaitStored(store, "r-1", "r-2", "r-3", "r-4");
            if (joins) {
              assertThat(store.appends)
                  .extracting(Append::inTransaction)
                  .containsExactlyInAnyOrder(true, false, false, false);
            }
          });
    }

    private static void meet(CyclicBarrier barrier) {
      try {
        barrier.await(3, TimeUnit.SECONDS);
      } catch (InterruptedException | BrokenBarrierException | TimeoutException e) {
        throw new IllegalStateException("the other publishers did not come", e);
      }
    }

    @Test
    void late_events_do_not_wait_for_a_connection() {
      TestStore store = new TestStore(true);
      int connections = 3;
      database.setMaxConnections(connections);
      database.setLoginTimeout(10);
      CyclicBarrier everyConnectionTaken = new CyclicBarrier(connections);
      CyclicBarrier everyEventPublished = new CyclicBarrier(connections);
      List<String> returned = new CopyOnWriteArrayList<>();
      run(
          store,
          publisher -> {
            Consumer<String> publishLate =
                id ->
                    inTransaction(() ->
                        afterCompletion(() -> {
                          meet(everyConnectionTaken);
                          publisher.publishEvent(removed(id));
                          meet(everyEventPublished);
                          returned.add(id);
                        }));
            Stream.of("r-1", "r-2", "r-3")
                .forEach(id -> Thread.startVirtualThread(() -> publishLate.accept(id)));

            awaitStored(store, "r-1", "r-2", "r-3");
            await()
                .untilAsserted(
                    () -> assertThat(returned).containsExactlyInAnyOrder("r-1", "r-2", "r-3"));
          });
    }

    @Test
    void late_events_never_take_more_than_one_connection() {
      TestStore store = new TestStore(true);
      database.setMaxConnections(3);
      database.setLoginTimeout(10);
      CountDownLatch gate = new CountDownLatch(1);
      store.whileConnected =
          () -> {
            try {
              gate.await();
            } catch (InterruptedException e) {
              throw new IllegalStateException("interrupted at the gate", e);
            }
          };
      List<Integer> returned = new CopyOnWriteArrayList<>();
      run(
          store,
          publisher -> {
            Consumer<Integer> publishLate =
                caller -> {
                  inTransaction(() ->
                      afterCompletion(() -> {
                        for (int event = 1; event <= 5; event++) {
                          publisher.publishEvent(removed(caller + "-" + event));
                        }
                      }));
                  returned.add(caller);
                };
            IntStream.rangeClosed(1, 6)
                .forEach(caller -> Thread.startVirtualThread(() -> publishLate.accept(caller)));

            try {
              await().until(() -> returned.size() == 6);
              await()
                  .during(Duration.ofMillis(300))
                  .until(() -> database.getActiveConnections() == 1);
            } finally {
              // A thread left waiting would hold up the late events of every later test.
              gate.countDown();
            }
            awaitStored(
                store,
                IntStream.rangeClosed(1, 6)
                    .boxed()
                    .flatMap(caller ->
                        IntStream.rangeClosed(1, 5).mapToObj(event -> caller + "-" + event))
                    .toArray(String[]::new));
          });
    }

    /** The service joins the transaction that has ended, so nobody tells it how that ended. */
    private List<String> publishFromAnAfterCommitListener(TestStore store) {
      jdbc.execute("create table business (id int)");
      return logged(
          Level.WARN,
          () ->
              serving(store)
                  .withUserConfiguration(AfterCommitListener.class)
                  .run(context -> {
                    context.getBean(AfterCommitListener.class).service =
                        () ->
                            inTransaction(() -> {
                              jdbc.update("insert into business values (1)");
                              context.publishEvent(removed("r-1"));
                            });

                    inTransaction(() -> context.publishEvent(new OrderPlaced(1)));
                  }));
    }

    @Test
    void with_an_unknown_outcome_an_event_is_logged_and_not_stored() {
      TestStore store = new TestStore(false);

      assertThat(publishFromAnAfterCommitListener(store))
          .containsExactly(
              "ERROR Event 'removed' (id r-1) was not stored: the transaction's outcome is"
                  + " unknown; to publish from an AFTER_COMMIT listener, use a REQUIRES_NEW"
                  + " transaction");
      assertThat(store.appends).isEmpty();
    }

    @Test
    void with_an_unknown_outcome_a_joining_store_keeps_the_event_with_the_services_change() {
      TestStore store = new TestStore(true);

      assertThat(publishFromAnAfterCommitListener(store)).isEmpty();
      assertThat(store.appends).extracting(Append::inTransaction).containsExactly(true);
      assertThat(jdbc.queryForList("select id from business", Integer.class)).containsExactly(1);
      assertThat(store.stored()).containsExactly("r-1");
    }

    @Test
    void another_after_commit_that_fails_loses_no_event() {
      TestStore store = new TestStore(false);
      IllegalStateException refused = new IllegalStateException("refused");
      run(
          store,
          publisher -> {
            Runnable work =
                () -> {
                  afterCommit(() -> {
                    throw refused;
                  });
                  publisher.publishEvent(removed("r-1"));
                };

            assertThatThrownBy(() -> inTransaction(work)).isSameAs(refused);
            assertThat(store.stored()).containsExactly("r-1");
          });
    }
  }

  @Nested
  class When_the_store_fails {

    @Test
    void a_joining_store_fails_the_transaction() {
      TestStore store = new TestStore(true);
      jdbc.execute("create table business (id int)");
      store.failure = new IllegalStateException("store down");
      run(
          store,
          publisher -> {
            Runnable work =
                () -> {
                  jdbc.update("insert into business values (1)");
                  publisher.publishEvent(removed("r-1"));
                };

            assertThatThrownBy(() -> inTransaction(work)).isSameAs(store.failure);
            assertThat(jdbc.queryForList("select id from business")).isEmpty();
          });
    }

    @Test
    void after_commit_each_event_is_logged_and_the_caller_sees_nothing() {
      TestStore store = new TestStore(false);
      store.failure = new IllegalStateException("payload s3cret");
      List<String> completed = new ArrayList<>();

      List<ILoggingEvent> logs =
          LogCapture.capture(
              EVENTS,
              Level.DEBUG,
              () ->
                  run(
                      store,
                      publisher ->
                          inTransaction(() -> {
                            publisher.publishEvent(removed("r-1"));
                            publisher.publishEvent(added("a-1"));
                            afterCommit(() -> completed.add("committed"));
                            afterCompletion(() -> completed.add("completed"));
                          })));

      assertThat(completed).containsExactly("committed", "completed");
      assertThat(logs)
          .filteredOn(log -> log.getLevel() == Level.ERROR)
          .allSatisfy(log -> assertThat(log.getThrowableProxy()).isNull())
          .extracting(ILoggingEvent::getFormattedMessage)
          .containsExactly(
              "Event 'removed' (id r-1) may not be stored: java.lang.IllegalStateException",
              "Event 'added' (id a-1) may not be stored: java.lang.IllegalStateException");
      assertThat(logs)
          .filteredOn(log -> log.getLevel() == Level.DEBUG && log.getThrowableProxy() != null)
          .singleElement()
          .satisfies(
              log -> assertThat(log.getThrowableProxy().getMessage()).isEqualTo("payload s3cret"));
    }

    @Test
    void a_joining_store_that_fails_after_commit_is_logged_too() {
      TestStore store = new TestStore(true);
      store.failure = new IllegalStateException("store down");

      assertThat(
              logged(
                  Level.ERROR,
                  () ->
                      run(
                          store,
                          publisher -> {
                            inTransaction(
                                () -> afterCommit(() -> publisher.publishEvent(removed("r-1"))));
                            await()
                                .until(() ->
                                    store.appends.stream()
                                        .anyMatch(append -> !append.thread().isAlive()));
                          })))
          .containsExactly(
              "ERROR Event 'removed' (id r-1) may not be stored: java.lang.IllegalStateException");
    }
  }

  @Nested
  class Observed {

    private static final String APPEND = "clew.event.append.duration";

    private final TestObservationRegistry registry = TestObservationRegistry.create();
    private final Observation checkout = Observation.createNotStarted("checkout", registry);

    /** Publishes as part of something the application observes. */
    private void publish(TestStore store, Consumer<ApplicationEventPublisher> work) {
      serving(store)
          .withBean(ObservationRegistry.class, () -> registry)
          .run(context ->
              checkout.observe(() -> work.accept(context)));
    }

    @Test
    void a_transactions_events_are_one_write_for_each_name_under_the_publisher() {
      publish(
          new TestStore(false),
          publisher ->
              inTransaction(() -> {
                publisher.publishEvent(removed("r-1"));
                publisher.publishEvent(added("a-1"));
                publisher.publishEvent(removed("r-2"));
              }));

      assertThat(registry)
          .hasNumberOfObservationsWithNameEqualTo(APPEND, 2)
          .hasAnObservation(write ->
              write
                  .hasContextualNameEqualTo("clew.event.append added")
                  .hasHighCardinalityKeyValue("clew.event.count", "1")
                  .hasParentObservationEqualTo(checkout))
          .hasAnObservation(write ->
              write
                  .hasContextualNameEqualTo("clew.event.append removed")
                  .hasHighCardinalityKeyValue("clew.event.count", "2"));
    }

    @Test
    void an_event_lost_after_the_commit_is_a_failed_write() {
      TestStore store = new TestStore(false);
      store.failure = new IllegalStateException("secret");

      publish(store, publisher -> inTransaction(() -> publisher.publishEvent(removed("lost"))));

      assertThat(registry)
          .hasObservationWithNameEqualTo(APPEND)
          .that()
          .hasLowCardinalityKeyValue("clew.event.name", "removed")
          .hasLowCardinalityKeyValue("error.type", "java.lang.IllegalStateException");
    }

    @Test
    void a_late_write_on_a_thread_of_its_own_is_still_under_the_publisher() {
      TestStore store = new TestStore(true);

      publish(
          store,
          publisher ->
              inTransaction(() -> afterCommit(() -> publisher.publishEvent(removed("late")))));

      awaitStored(store, "late");
      await()
          .untilAsserted(() ->
              assertThat(registry)
                  .hasObservationWithNameEqualTo(APPEND)
                  .that()
                  .hasBeenStopped()
                  .hasParentObservationEqualTo(checkout));
    }
  }

  @Nested
  class An_event_clew_does_not_store {

    private void publishTwice(ApplicationContext context, Object payload) {
      context.publishEvent(payload);
      context.publishEvent(ClewEventOccurrence.of(payload));
    }

    @Test
    void a_sourced_type_is_warned_once_and_dropped() {
      TestStore store = new TestStore(false);

      assertThat(
              logged(
                  Level.WARN,
                  () ->
                      serving(store)
                          .withBean(Supplier.class)
                          .run(context -> publishTwice(context, new Published.Supplied("s-1")))))
          .containsExactly(
              "WARN Event 'supplied' is published but its ClewEventSource supplies it; clew drops"
                  + " it");
      assertThat(store.appends).isEmpty();
    }

    @Test
    void a_type_outside_the_packages_is_warned_once_and_dropped() {
      TestStore store = new TestStore(false);

      assertThat(
              logged(
                  Level.WARN,
                  () -> serving(store).run(context -> publishTwice(context, new Elsewhere("e-1")))))
          .containsExactly(
              "WARN Event 'elsewhere_happened' is published but its record"
                  + " org.jwcarman.clew.autoconfigure.events.elsewhere.Elsewhere is outside the"
                  + " packages clew searches (@AutoConfigurationPackage(basePackages = …) on a"
                  + " configuration class adds one); clew drops it");
      assertThat(store.appends).isEmpty();
    }

    @Test
    void auto_configuration_package_makes_clew_find_it() {
      TestStore store = new TestStore(false);

      assertThat(
              logged(
                  Level.WARN,
                  () ->
                      serving(store)
                          .withUserConfiguration(AddsAPackage.class)
                          .run(context -> publishTwice(context, new Elsewhere("e-1")))))
          .isEmpty();
      assertThat(store.appends)
          .extracting(Append::names)
          .containsExactly(List.of("elsewhere_happened"), List.of("elsewhere_happened"));
    }

    @Test
    void while_the_application_starts_an_event_is_warned_about_and_dropped() {
      TestStore store = new TestStore(false);

      assertThat(
              logged(
                  Level.WARN,
                  () ->
                      serving(store)
                          .withBean(PublishesEarly.class)
                          .run(context -> {
                            assertThat(context).hasNotFailed();
                            context.publishEvent(removed("r-1"));
                          })))
          .containsExactly(
              "WARN Event 'removed' is published but the application is still creating its beans;"
                  + " clew drops it");
      assertThat(store.stored()).containsExactly("r-1");
    }

    @Test
    void anything_else_is_ignored() {
      TestStore store = new TestStore(false);

      assertThat(
              logged(
                  Level.WARN,
                  () ->
                      run(
                          store,
                          publisher -> {
                            publisher.publishEvent("text");
                            publisher.publishEvent(ClewEventOccurrence.of("text"));
                          })))
          .isEmpty();
      assertThat(store.appends).isEmpty();
    }
  }

  @Nested
  class With_events_off {

    @ParameterizedTest
    @ValueSource(strings = {"unrelated=1", "clew.events.enabled=false", "clew.events.enabled=off"})
    void each_type_is_warned_about_once(String property) {
      String off = " is published but clew.events.enabled is not true; clew drops it";

      assertThat(
              logged(
                  Level.WARN,
                  () ->
                      application()
                          .withPropertyValues(property)
                          .run(context -> {
                            assertThat(context).hasNotFailed().doesNotHaveBean(EventCatalog.class);
                            context.publishEvent(removed("r-1"));
                            context.publishEvent(new Published.Removed("r-2"));
                            context.publishEvent(added("a-1"));
                            context.publishEvent("text");
                          })))
          .containsExactly("WARN Event 'removed'" + off, "WARN Event 'added'" + off);
    }

    @Test
    void nothing_is_warned_about_with_events_on() {
      TestStore store = new TestStore(false);

      assertThat(
              logged(
                  Level.WARN,
                  () -> run(store, publisher -> publisher.publishEvent(removed("r-1")))))
          .isEmpty();
    }
  }
}
