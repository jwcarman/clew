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
package org.jwcarman.clew.task.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.engine.task.Lease;
import org.jwcarman.clew.engine.task.TaskRecord;
import org.jwcarman.clew.engine.task.TaskState;
import org.jwcarman.clew.task.tck.TaskStoreContract;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * The contract for a {@link JdbcTaskStore}, whose sweep deletes the expired rows, and how it stays
 * apart from its caller's transaction.
 */
abstract class JdbcTaskStoreContract extends TaskStoreContract {

  private static final String ID = "task-a";
  private static final String NOTE = "note";
  private static final Instant NOW = Instant.now().truncatedTo(ChronoUnit.MILLIS);
  private static final Duration TTL = Duration.ofHours(1);
  private static final Lease HELD = new Lease("node-a", NOW.plusSeconds(30), "token-1");
  private static final Lease NEXT = new Lease("node-a", NOW.plusSeconds(60), "token-2");

  /** The database of the test class, whose connections are not pooled. */
  abstract DataSource database();

  @Override
  protected void sweep() {
    ((JdbcTaskStore) store()).deleteExpired(Instant.now());
  }

  /**
   * One writing method of the store.
   *
   * @param name what the method does
   * @param setup what must be stored first
   * @param call the write under test
   * @param check what must be stored afterwards
   */
  record Write(
      String name,
      Consumer<JdbcTaskStore> setup,
      Consumer<JdbcTaskStore> call,
      Consumer<JdbcTaskStore> check) {

    @Override
    public String toString() {
      return name;
    }
  }

  private static TaskRecord record(String id) {
    return JdbcFixture.task(id, "alice", NOW, TTL);
  }

  private static TaskRecord stored(JdbcTaskStore store) {
    return store.get(ID).orElseThrow();
  }

  private static ArrayNode journal() {
    return JsonNodeFactory.instance.arrayNode().add("step");
  }

  private static ObjectNode object() {
    return JsonNodeFactory.instance.objectNode();
  }

  private static boolean awaitInput(JdbcTaskStore store) {
    return store.awaitInput(ID, HELD, "key", object(), journal(), NOW);
  }

  private static List<Write> writes() {
    Consumer<JdbcTaskStore> nothing = _ -> {};
    Consumer<JdbcTaskStore> free = store -> store.create(record(ID));
    Consumer<JdbcTaskStore> held = store -> store.create(record(ID).withLease(HELD));
    return List.of(
        new Write("create", nothing, free, store -> assertThat(store.get(ID)).isPresent()),
        new Write(
            "claim",
            free,
            store -> assertThat(store.claim(ID, HELD, NOW)).isPresent(),
            store -> assertThat(stored(store).lease()).isEqualTo(HELD)),
        new Write(
            "claim of an unknown task",
            nothing,
            store -> assertThat(store.claim(ID, HELD, NOW)).isEmpty(),
            store -> assertThat(store.get(ID)).isEmpty()),
        new Write(
            "renewLease",
            held,
            store -> assertThat(store.renewLease(ID, HELD, NEXT)).isTrue(),
            store -> assertThat(stored(store).lease()).isEqualTo(NEXT)),
        new Write(
            "recordJournal",
            held,
            store -> assertThat(store.recordJournal(ID, HELD, journal())).isTrue(),
            store -> assertThat(stored(store).journal()).isEqualTo(journal())),
        new Write(
            "reportStatus",
            held,
            store -> assertThat(store.reportStatus(ID, HELD, "halfway", NOW)).isTrue(),
            store -> assertThat(stored(store).phase().statusMessage()).isEqualTo("halfway")),
        new Write(
            "settle as completed",
            held,
            store ->
                assertThat(store.settle(ID, HELD, TaskState.COMPLETED, object(), NOW)).isTrue(),
            store -> assertThat(stored(store).phase().state()).isEqualTo(TaskState.COMPLETED)),
        new Write(
            "settle as failed",
            held,
            store -> assertThat(store.settle(ID, HELD, TaskState.FAILED, object(), NOW)).isTrue(),
            store -> assertThat(stored(store).phase().state()).isEqualTo(TaskState.FAILED)),
        new Write(
            "awaitInput",
            held,
            store -> assertThat(awaitInput(store)).isTrue(),
            store -> assertThat(stored(store).phase().state()).isEqualTo(TaskState.INPUT_REQUIRED)),
        new Write(
            "resume",
            held.andThen(JdbcTaskStoreContract::awaitInput),
            store -> {
              ObjectNode responses = object();
              responses.putObject("key");
              assertThat(store.resume(ID, "alice", responses, NEXT, NOW)).isPresent();
            },
            store -> assertThat(stored(store).phase().state()).isEqualTo(TaskState.WORKING)),
        new Write(
            "cancel",
            free,
            store -> assertThat(store.cancel(ID, "alice", NOW)).isTrue(),
            store -> assertThat(stored(store).phase().state()).isEqualTo(TaskState.CANCELLED)),
        new Write(
            "countActive",
            free,
            store -> assertThat(store.countActive("alice", NOW).total()).isEqualTo(1),
            store -> assertThat(store.get(ID)).isPresent()),
        new Write(
            "deleteExpired",
            free,
            store -> assertThat(store.deleteExpired(NOW.plus(TTL))).isEqualTo(1),
            store -> assertThat(store.get(ID)).isEmpty()));
  }

  static Stream<Arguments> writes_with_auto_commit_on_and_off() {
    return Stream.of(true, false)
        .flatMap(autoCommit -> writes().stream().map(write -> Arguments.of(autoCommit, write)));
  }

  /** Deletes the tasks and the application's rows. */
  private void empty() {
    JdbcTemplate jdbc = new JdbcTemplate(database());
    jdbc.update("DELETE FROM " + JdbcFixture.TABLE);
    jdbc.update("DELETE FROM caller_note");
  }

  /** The application's committed rows. */
  private int notes() {
    return Objects.requireNonNull(
        new JdbcTemplate(database()).queryForObject("SELECT COUNT(*) FROM caller_note", int.class));
  }

  /** A store that sees only what is committed, for looking at what a write left behind. */
  private JdbcTaskStore observer() {
    return new JdbcTaskStore(database(), JdbcFixture.TABLE);
  }

  /** A caller in a JPA transaction, on the pool it shares with the store. */
  @Nested
  @TestInstance(TestInstance.Lifecycle.PER_CLASS)
  @DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
  class In_a_jpa_transaction {

    private CallerDatabase autoCommitting;
    private CallerDatabase manual;

    @BeforeAll
    void open() {
      autoCommitting = CallerDatabase.open(database(), true);
      manual = CallerDatabase.open(database(), false);
    }

    @AfterAll
    void close() {
      autoCommitting.close();
      manual.close();
    }

    @BeforeEach
    void clear() {
      empty();
    }

    private CallerDatabase caller(boolean autoCommit) {
      return autoCommit ? autoCommitting : manual;
    }

    private static void persist(CallerDatabase caller) {
      caller.entities().persist(new CallerNote(NOTE));
      caller.entities().flush();
    }

    Stream<Arguments> writes() {
      return writes_with_auto_commit_on_and_off();
    }

    @ParameterizedTest(name = "auto-commit {0}: {1}")
    @MethodSource("writes")
    void a_store_write_does_not_commit_the_callers_jpa_transaction(
        boolean autoCommit, Write write) {
      CallerDatabase caller = caller(autoCommit);
      JdbcTaskStore store = new JdbcTaskStore(caller.pool(), JdbcFixture.TABLE);
      write.setup().accept(store);

      new TransactionTemplate(caller.transactionManager())
          .executeWithoutResult(status -> {
            persist(caller);
            write.call().accept(store);
            status.setRollbackOnly();
          });

      assertThat(notes()).isZero();
      write.check().accept(observer());
    }

    @ParameterizedTest(name = "auto-commit {0}")
    @ValueSource(booleans = {true, false})
    void a_failed_store_write_does_not_roll_back_the_callers_jpa_transaction(boolean autoCommit) {
      CallerDatabase caller = caller(autoCommit);
      JdbcTaskStore store = new JdbcTaskStore(caller.pool(), JdbcFixture.TABLE);
      TaskRecord task = record(ID);
      store.create(task);

      new TransactionTemplate(caller.transactionManager())
          .executeWithoutResult(_ -> {
            persist(caller);
            assertThatThrownBy(() -> store.create(task)).isInstanceOf(IllegalStateException.class);
          });

      assertThat(notes()).isEqualTo(1);
    }

    @ParameterizedTest(name = "auto-commit {0}")
    @ValueSource(booleans = {true, false})
    void a_read_does_not_see_the_callers_uncommitted_changes(boolean autoCommit) {
      CallerDatabase caller = caller(autoCommit);
      JdbcTaskStore store = new JdbcTaskStore(caller.pool(), JdbcFixture.TABLE);
      store.create(record(ID));

      new TransactionTemplate(caller.transactionManager())
          .executeWithoutResult(status -> {
            caller
                .entities()
                .createNativeQuery(
                    "UPDATE " + JdbcFixture.TABLE + " SET status_message = 'uncommitted'")
                .executeUpdate();
            assertThat(stored(store).phase().statusMessage()).isNull();
            status.setRollbackOnly();
          });
    }

    @ParameterizedTest(name = "auto-commit {0}")
    @ValueSource(booleans = {true, false})
    void a_transaction_aware_proxy_is_unwrapped(boolean autoCommit) {
      CallerDatabase caller = caller(autoCommit);
      JdbcTaskStore store =
          new JdbcTaskStore(new TransactionAwareDataSourceProxy(caller.pool()), JdbcFixture.TABLE);

      new TransactionTemplate(caller.transactionManager())
          .executeWithoutResult(status -> {
            persist(caller);
            store.create(record(ID));
            status.setRollbackOnly();
          });

      assertThat(notes()).isZero();
      assertThat(observer().get(ID)).isPresent();
    }

    @ParameterizedTest(name = "auto-commit {0}")
    @ValueSource(booleans = {true, false})
    void a_read_gives_its_connection_back(boolean autoCommit) {
      CallerDatabase caller = caller(autoCommit);
      JdbcTaskStore store = new JdbcTaskStore(caller.pool(), JdbcFixture.TABLE);

      new TransactionTemplate(caller.transactionManager())
          .executeWithoutResult(_ -> {
            persist(caller);
            store.get(ID);
            assertThat(caller.connectionsInUse()).isEqualTo(1);
          });
    }

    @ParameterizedTest(name = "auto-commit {0}")
    @ValueSource(booleans = {true, false})
    void a_later_read_sees_what_was_committed_after_an_earlier_one(boolean autoCommit) {
      CallerDatabase caller = caller(autoCommit);
      JdbcTaskStore store = new JdbcTaskStore(caller.pool(), JdbcFixture.TABLE);

      new TransactionTemplate(caller.transactionManager())
          .executeWithoutResult(_ -> {
            assertThat(store.get(ID)).isEmpty();
            CompletableFuture.runAsync(() -> observer().create(record(ID))).join();
            assertThat(store.get(ID)).isPresent();
          });
    }
  }

  /** The control: a caller whose transaction the JDBC manager began. */
  @Nested
  @TestInstance(TestInstance.Lifecycle.PER_CLASS)
  @DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
  class In_a_jdbc_transaction {

    private CallerDatabase autoCommitting;
    private CallerDatabase manual;

    @BeforeAll
    void open() {
      autoCommitting = CallerDatabase.open(database(), true);
      manual = CallerDatabase.open(database(), false);
    }

    @AfterAll
    void close() {
      autoCommitting.close();
      manual.close();
    }

    @BeforeEach
    void clear() {
      empty();
    }

    private CallerDatabase caller(boolean autoCommit) {
      return autoCommit ? autoCommitting : manual;
    }

    private static TransactionTemplate transaction(CallerDatabase caller) {
      return new TransactionTemplate(new JdbcTransactionManager(caller.pool()));
    }

    private static void insert(CallerDatabase caller) {
      new JdbcTemplate(caller.pool()).update("INSERT INTO caller_note (id) VALUES (?)", NOTE);
    }

    Stream<Arguments> writes() {
      return writes_with_auto_commit_on_and_off();
    }

    @ParameterizedTest(name = "auto-commit {0}: {1}")
    @MethodSource("writes")
    void a_store_write_does_not_commit_the_callers_jdbc_transaction(
        boolean autoCommit, Write write) {
      CallerDatabase caller = caller(autoCommit);
      JdbcTaskStore store = new JdbcTaskStore(caller.pool(), JdbcFixture.TABLE);
      write.setup().accept(store);

      transaction(caller)
          .executeWithoutResult(status -> {
            insert(caller);
            write.call().accept(store);
            status.setRollbackOnly();
          });

      assertThat(notes()).isZero();
      write.check().accept(observer());
    }

    @ParameterizedTest(name = "auto-commit {0}")
    @ValueSource(booleans = {true, false})
    void a_read_gives_its_connection_back(boolean autoCommit) {
      CallerDatabase caller = caller(autoCommit);
      JdbcTaskStore store = new JdbcTaskStore(caller.pool(), JdbcFixture.TABLE);

      transaction(caller)
          .executeWithoutResult(_ -> {
            insert(caller);
            store.get(ID);
            assertThat(caller.connectionsInUse()).isEqualTo(1);
          });
    }

    @ParameterizedTest(name = "auto-commit {0}")
    @ValueSource(booleans = {true, false})
    void a_later_read_sees_what_was_committed_after_an_earlier_one(boolean autoCommit) {
      CallerDatabase caller = caller(autoCommit);
      JdbcTaskStore store = new JdbcTaskStore(caller.pool(), JdbcFixture.TABLE);

      transaction(caller)
          .executeWithoutResult(_ -> {
            assertThat(store.get(ID)).isEmpty();
            CompletableFuture.runAsync(() -> observer().create(record(ID))).join();
            assertThat(store.get(ID)).isPresent();
          });
    }
  }
}
