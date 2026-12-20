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

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTransactionRollbackException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.TakeoverPolicy;
import org.jwcarman.clew.engine.task.ActiveCounts;
import org.jwcarman.clew.engine.task.Lease;
import org.jwcarman.clew.engine.task.TaskPhase;
import org.jwcarman.clew.engine.task.TaskRecord;
import org.jwcarman.clew.engine.task.TaskRequest;
import org.jwcarman.clew.engine.task.TaskState;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class JdbcTaskStoreTest {

  private static final DataSource DATA_SOURCE = JdbcFixture.h2("store");
  private static final String TABLE = JdbcFixture.TABLE;
  private static final String CUSTOM_TABLE = "custom_task";
  private static final String UPDATE = "UPDATE " + TABLE + " SET ";
  private static final String TASK_IDS = "SELECT task_id FROM " + TABLE;
  private static final String TASK_ID = "task-1";
  private static final String ALICE = "alice";
  private static final String JOURNAL = "journal";
  private static final Instant NOW = Instant.parse("2030-01-01T00:00:00Z");
  private static final Duration TTL = Duration.ofHours(1);
  private static final Lease OWN = new Lease("node-a", NOW.plusSeconds(30));
  private static final Lease NEXT = new Lease("node-a", NOW.plusSeconds(40));
  private static final JsonNode RESULT = JsonNodeFactory.instance.objectNode().put("answer", 42);

  private final JdbcTemplate jdbc = new JdbcTemplate(DATA_SOURCE);
  private final MovableClock clock = new MovableClock(NOW);
  private final JdbcTaskStore store = new JdbcTaskStore(DATA_SOURCE, TABLE, clock);

  @BeforeAll
  static void createTables() {
    JdbcFixture.applySchema(DATA_SOURCE, "h2");
    JdbcFixture.applySchema(DATA_SOURCE, "h2", CUSTOM_TABLE);
  }

  JdbcTaskStoreTest() {
    jdbc.update("DELETE FROM " + TABLE);
    jdbc.update("DELETE FROM " + CUSTOM_TABLE);
  }

  private static TaskRecord task(String taskId) {
    return JdbcFixture.task(taskId, ALICE, NOW, TTL);
  }

  private int rows(String table) {
    Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    return count == null ? 0 : count;
  }

  /** Reads one column of the task's row as stored, text columns included. */
  private <T> T column(String name, Class<T> type) {
    return jdbc.queryForObject(
        "SELECT " + name + " FROM " + TABLE + " WHERE task_id = ?", type, TASK_ID);
  }

  /** A data source whose connections refuse to prepare a DELETE, and do the rest as usual. */
  private record FailingDeletes(DataSource target) {

    DataSource dataSource() {
      return (DataSource)
          Proxy.newProxyInstance(
              DataSource.class.getClassLoader(),
              new Class<?>[] {DataSource.class},
              (_, method, arguments) -> {
                Object result = invoke(target, method, arguments);
                return result instanceof Connection connection
                    ? refusingDeletes(connection)
                    : result;
              });
    }

    private static Connection refusingDeletes(Connection connection) {
      return (Connection)
          Proxy.newProxyInstance(
              Connection.class.getClassLoader(),
              new Class<?>[] {Connection.class},
              (_, method, arguments) -> {
                if (method.getName().equals("prepareStatement")
                    && arguments[0] instanceof String sql
                    && sql.startsWith("DELETE")) {
                  throw new SQLException("Deletes are refused");
                }
                return invoke(connection, method, arguments);
              });
    }

    private static Object invoke(Object target, Method method, Object[] arguments)
        throws Throwable {
      try {
        return method.invoke(target, arguments);
      } catch (InvocationTargetException e) {
        throw e.getCause();
      }
    }
  }

  /**
   * A data source that hands out {@code allowed} connections and then refuses each one, so a
   * transaction can no longer start.
   */
  private record RationedConnections(DataSource target, AtomicInteger allowed) {

    DataSource dataSource() {
      return (DataSource)
          Proxy.newProxyInstance(
              DataSource.class.getClassLoader(),
              new Class<?>[] {DataSource.class},
              (_, method, arguments) -> {
                if (method.getName().equals("getConnection") && allowed.getAndDecrement() <= 0) {
                  throw new SQLException("No more connections");
                }
                return FailingDeletes.invoke(target, method, arguments);
              });
    }
  }

  /**
   * A data source whose connections reject the next {@code failures} INSERTs with {@code sqlState},
   * as a database that chose them as deadlock victims would, and count every INSERT.
   */
  private record RejectedInserts(
      DataSource target, String sqlState, AtomicInteger failures, AtomicInteger inserts) {

    DataSource dataSource() {
      return (DataSource)
          Proxy.newProxyInstance(
              DataSource.class.getClassLoader(),
              new Class<?>[] {DataSource.class},
              (_, method, arguments) -> {
                Object result = FailingDeletes.invoke(target, method, arguments);
                return result instanceof Connection connection ? rejecting(connection) : result;
              });
    }

    private Connection rejecting(Connection connection) {
      return (Connection)
          Proxy.newProxyInstance(
              Connection.class.getClassLoader(),
              new Class<?>[] {Connection.class},
              (_, method, arguments) -> {
                if (method.getName().equals("prepareStatement")
                    && arguments[0] instanceof String sql
                    && sql.startsWith("INSERT")) {
                  inserts.incrementAndGet();
                  if (failures.getAndDecrement() > 0) {
                    throw new SQLTransactionRollbackException("Deadlock found", sqlState, 1213);
                  }
                }
                return FailingDeletes.invoke(connection, method, arguments);
              });
    }
  }

  /** A data source whose connections record each transaction call made on them, by name. */
  private record TransactionCalls(DataSource target, List<String> calls) {

    DataSource dataSource() {
      return (DataSource)
          Proxy.newProxyInstance(
              DataSource.class.getClassLoader(),
              new Class<?>[] {DataSource.class},
              (_, method, arguments) -> {
                Object result = FailingDeletes.invoke(target, method, arguments);
                return result instanceof Connection connection ? recording(connection) : result;
              });
    }

    private Connection recording(Connection connection) {
      return (Connection)
          Proxy.newProxyInstance(
              Connection.class.getClassLoader(),
              new Class<?>[] {Connection.class},
              (_, method, arguments) -> {
                String name = method.getName();
                if (name.equals("commit")
                    || name.equals("rollback")
                    || (name.equals("setAutoCommit") && Boolean.FALSE.equals(arguments[0]))) {
                  calls.add(name);
                }
                return FailingDeletes.invoke(connection, method, arguments);
              });
    }
  }

  /** A clock a test moves forward by hand. */
  private static final class MovableClock extends Clock {

    private Instant now;

    MovableClock(Instant now) {
      this.now = now;
    }

    void advance(Duration duration) {
      now = now.plus(duration);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  @Nested
  class The_probe {

    @Test
    void reads_no_row_of_the_table() {
      JdbcTemplate jdbc = new JdbcTemplate(DATA_SOURCE);

      assertThat(jdbc.queryForList(JdbcTaskStore.probe(TABLE))).isEmpty();
    }

    @Test
    void refuses_a_name_that_is_not_an_identifier() {
      assertThatThrownBy(() -> JdbcTaskStore.probe("clew_task; DROP TABLE clew_task"))
          .isExactlyInstanceOf(IllegalArgumentException.class);
    }
  }

  @Nested
  class Writing_only_what_changed {

    /** A journal text no rewrite would produce: only an untouched column keeps it. */
    private static final String PLANTED = "[ \"step\" ]";

    private void plantJournal() {
      store.create(task(TASK_ID).withLease(OWN));
      jdbc.update(UPDATE + "journal = ? WHERE task_id = ?", PLANTED, TASK_ID);
    }

    @Test
    void a_lease_renewal_leaves_the_journal_untouched() {
      plantJournal();

      assertThat(store.renewLease(TASK_ID, OWN, NEXT)).isTrue();

      assertThat(column(JOURNAL, String.class)).isEqualTo(PLANTED);
      assertThat(column("lease_expires_at", Long.class)).isEqualTo(NEXT.expiresAt().toEpochMilli());
    }

    @Test
    void a_lease_release_leaves_the_journal_untouched_and_expires_the_lease_now() {
      plantJournal();

      assertThat(store.releaseLease(TASK_ID, OWN, NOW)).isTrue();

      assertThat(column(JOURNAL, String.class)).isEqualTo(PLANTED);
      assertThat(column("lease_owner", String.class)).isEqualTo(OWN.owner());
      assertThat(column("lease_expires_at", Long.class)).isEqualTo(NOW.toEpochMilli());
    }

    @Test
    void a_status_report_leaves_the_journal_untouched() {
      plantJournal();

      assertThat(store.reportStatus(TASK_ID, OWN, "halfway", NOW)).isTrue();

      assertThat(column(JOURNAL, String.class)).isEqualTo(PLANTED);
      assertThat(column("status_message", String.class)).isEqualTo("halfway");
    }

    @Test
    void a_settle_leaves_the_journal_untouched_and_clears_the_lease_columns() {
      plantJournal();

      assertThat(store.settle(TASK_ID, OWN, TaskState.COMPLETED, RESULT, NOW)).isTrue();

      assertThat(column(JOURNAL, String.class)).isEqualTo(PLANTED);
      assertThat(column("lease_owner", String.class)).isNull();
      assertThat(column("lease_expires_at", Long.class)).isNull();
    }
  }

  @Nested
  class Resume {

    private static final String KEY = "name";

    private void storeWaiting() {
      ObjectNode request =
          JsonNodeFactory.instance.objectNode().put("method", "elicitation/create");
      store.create(
          task(TASK_ID).awaitInput(KEY, request, JsonNodeFactory.instance.arrayNode(), NOW));
    }

    /** {@code others} members that answer nothing, then the pending key's answer. */
    private static ObjectNode responses(int others) {
      ObjectNode responses = JsonNodeFactory.instance.objectNode();
      for (int i = 0; i < others; i++) {
        responses.putObject("other-" + i).put("action", "decline");
      }
      responses.putObject(KEY).put("action", "accept");
      return responses;
    }

    private void assertResumedWithOnlyTheAnswer(ObjectNode responses) {
      Optional<TaskRecord> resumed = store.resume(TASK_ID, ALICE, responses, OWN, NOW);

      assertThat(resumed).isPresent();
      assertThat(resumed.orElseThrow().phase().state()).isEqualTo(TaskState.WORKING);
      assertThat(column("input_responses", String.class))
          .isEqualTo("{\"" + KEY + "\":{\"action\":\"accept\"}}");
    }

    @Test
    void the_pending_key_last_of_many_members_resumes_the_task() {
      storeWaiting();

      assertResumedWithOnlyTheAnswer(responses(20));
    }

    @Test
    void ten_thousand_members_that_answer_nothing_do_not_stop_the_answer() {
      storeWaiting();

      assertResumedWithOnlyTheAnswer(responses(10_000));
    }

    @Test
    void a_waiting_row_with_no_pending_key_resumes_nothing() {
      storeWaiting();
      jdbc.update(UPDATE + "pending_key = NULL, pending_request = NULL");

      assertThat(store.resume(TASK_ID, ALICE, responses(0), OWN, NOW)).isEmpty();
      assertThat(column("state", String.class)).isEqualTo("INPUT_REQUIRED");
    }

    @Test
    void members_that_answer_nothing_resume_nothing() {
      storeWaiting();
      ObjectNode responses = responses(10_000);
      responses.remove(KEY);

      assertThat(store.resume(TASK_ID, ALICE, responses, OWN, NOW)).isEmpty();
      assertThat(column("state", String.class)).isEqualTo("INPUT_REQUIRED");
    }
  }

  @Nested
  class Transactions {

    @Test
    void create_inside_a_rolled_back_transaction_still_persists() {
      TransactionTemplate application =
          new TransactionTemplate(new DataSourceTransactionManager(DATA_SOURCE));

      application.executeWithoutResult(status -> {
        store.create(task(TASK_ID));
        status.setRollbackOnly();
      });

      assertThat(store.get(TASK_ID)).isPresent();
    }

    @Test
    void a_get_runs_in_autocommit() {
      store.create(task(TASK_ID));
      List<String> calls = new CopyOnWriteArrayList<>();
      JdbcTaskStore recorded =
          new JdbcTaskStore(new TransactionCalls(DATA_SOURCE, calls).dataSource(), TABLE, clock);

      assertThat(recorded.get(TASK_ID)).isPresent();
      assertThat(calls).isEmpty();
    }

    @Test
    void a_get_inside_an_application_transaction_does_not_join_it() {
      store.create(task(TASK_ID));
      TransactionTemplate application =
          new TransactionTemplate(new DataSourceTransactionManager(DATA_SOURCE));

      Optional<TaskRecord> read =
          application.execute(status -> {
            jdbc.update("DELETE FROM " + TABLE);
            status.setRollbackOnly();
            return store.get(TASK_ID);
          });

      assertThat(read).isPresent();
    }
  }

  @Nested
  class Expiry {

    @Test
    void an_expired_task_reads_as_absent() {
      store.create(task(TASK_ID));

      clock.advance(TTL);

      assertThat(store.get(TASK_ID)).isEmpty();
      assertThat(rows(TABLE)).isOne();
    }

    @Test
    void a_task_short_of_its_ttl_is_read() {
      store.create(task(TASK_ID));

      clock.advance(TTL.minusMillis(1));

      assertThat(store.get(TASK_ID)).isPresent();
    }

    @Test
    void the_expires_at_column_is_created_plus_ttl() {
      store.create(task(TASK_ID));

      assertThat(column("expires_at", Long.class)).isEqualTo(NOW.plus(TTL).toEpochMilli());
    }

    @Test
    void delete_expired_removes_only_expired_rows() {
      store.create(task("old"));
      store.create(JdbcFixture.task("young", ALICE, NOW.plus(TTL), TTL));

      int deleted = store.deleteExpired(NOW.plus(TTL));

      assertThat(deleted).isOne();
      assertThat(jdbc.queryForList(TASK_IDS, String.class)).containsExactly("young");
    }

    @Test
    void a_failing_sweep_does_not_fail_the_create() {
      JdbcTaskStore failingSweeps =
          new JdbcTaskStore(new FailingDeletes(DATA_SOURCE).dataSource(), TABLE, clock);
      failingSweeps.create(JdbcFixture.task("old", ALICE, NOW.minus(TTL), TTL));
      clock.advance(Duration.ofMinutes(1));

      TaskRecord created = failingSweeps.create(task("new"));

      assertThat(created.taskId()).isEqualTo("new");
      assertThat(jdbc.queryForList(TASK_IDS, String.class)).containsExactlyInAnyOrder("old", "new");
    }

    @Test
    void a_sweep_whose_transaction_cannot_start_does_not_fail_the_create() {
      AtomicInteger allowed = new AtomicInteger(Integer.MAX_VALUE);
      JdbcTaskStore rationed =
          new JdbcTaskStore(
              new RationedConnections(DATA_SOURCE, allowed).dataSource(), TABLE, clock);
      clock.advance(Duration.ofMinutes(1));
      // One connection for the insert; the sweep's transaction gets none.
      allowed.set(1);

      TaskRecord created = rationed.create(task(TASK_ID));

      assertThat(created.taskId()).isEqualTo(TASK_ID);
      assertThat(allowed.get()).isNegative();
      assertThat(jdbc.queryForList(TASK_IDS, String.class)).containsExactly(TASK_ID);
    }

    @Test
    void a_create_sweeps_expired_rows_at_most_once_a_minute() {
      store.create(JdbcFixture.task("old", ALICE, NOW.minus(TTL), TTL));

      store.create(task("first"));
      assertThat(rows(TABLE)).isEqualTo(2);

      clock.advance(Duration.ofMinutes(1));
      store.create(task("second"));
      assertThat(jdbc.queryForList(TASK_IDS, String.class))
          .containsExactlyInAnyOrder("first", "second");
    }
  }

  @Nested
  class Table_name {

    /** Fails the test if the store so much as asks for a connection. */
    private final DataSource untouchable =
        (DataSource)
            Proxy.newProxyInstance(
                DataSource.class.getClassLoader(),
                new Class<?>[] {DataSource.class},
                (_, method, _) -> {
                  throw new AssertionError("The data source was used: " + method.getName());
                });

    @Test
    void an_unsafe_table_name_fails_before_any_sql_runs() {
      for (String unsafe :
          List.of(
              "clew_task; DROP TABLE clew_task",
              "clew task",
              "1clew",
              "a.b.c",
              "clew-task",
              "\"clew_task\"",
              "",
              ".clew")) {
        assertThatThrownBy(() -> new JdbcTaskStore(untouchable, unsafe, clock))
            .isExactlyInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("table name");
      }
    }

    @Test
    void a_schema_qualified_name_is_accepted() {
      assertThat(new JdbcTaskStore(untouchable, "clew.clew_task", clock)).isNotNull();
    }

    @Test
    void a_custom_table_name_is_used() {
      JdbcTaskStore custom = new JdbcTaskStore(DATA_SOURCE, CUSTOM_TABLE, clock);

      custom.create(task(TASK_ID));

      assertThat(rows(CUSTOM_TABLE)).isOne();
      assertThat(rows(TABLE)).isZero();
      assertThat(custom.get(TASK_ID)).isPresent();
      assertThat(store.get(TASK_ID)).isEmpty();
    }
  }

  @Nested
  class Stored_rows {

    @Test
    void a_row_with_an_unknown_state_fails_reads_loudly() {
      store.create(task(TASK_ID));
      jdbc.update(UPDATE + "state = 'DANCING'");

      assertThatThrownBy(() -> store.get(TASK_ID)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void a_row_whose_journal_is_not_an_array_fails_reads_loudly() {
      store.create(task(TASK_ID));
      jdbc.update(UPDATE + "journal = '{}'");

      assertThatThrownBy(() -> store.get(TASK_ID)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void a_row_whose_client_capabilities_are_not_an_object_fails_reads_loudly() {
      store.create(task(TASK_ID));
      jdbc.update(UPDATE + "client_capabilities = '[]'");

      assertThatThrownBy(() -> store.get(TASK_ID))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("The task's 'client_capabilities' is not an object");
    }

    @Test
    void a_waiting_row_with_no_pending_request_fails_reads_loudly() {
      store.create(
          task(TASK_ID).awaitInput("name", RESULT, JsonNodeFactory.instance.arrayNode(), NOW));
      jdbc.update(UPDATE + "pending_request = NULL");

      assertThatThrownBy(() -> store.get(TASK_ID))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("The task's 'pending_request' is null");
    }

    @Test
    void a_leased_row_with_no_lease_deadline_fails_reads_loudly() {
      store.create(task(TASK_ID).withLease(OWN));
      jdbc.update(UPDATE + "lease_expires_at = NULL");

      assertThatThrownBy(() -> store.get(TASK_ID))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("The task's 'lease_expires_at' is null");
    }

    @Test
    void a_task_with_no_client_capabilities_or_arguments_is_read_back_without_them() {
      TaskRecord bare =
          new TaskRecord(
              TASK_ID,
              "exec-bare",
              new TaskRequest(
                  "slow",
                  null,
                  null,
                  null,
                  JsonNodeFactory.instance.objectNode(),
                  TakeoverPolicy.FAIL,
                  NOW,
                  TTL),
              new TaskPhase(TaskState.WORKING, null, NOW, null),
              JsonNodeFactory.instance.arrayNode(),
              null,
              null,
              0);
      store.create(bare);

      TaskRecord read = store.get(TASK_ID).orElseThrow();

      assertThat(column("client_capabilities", String.class)).isNull();
      assertThat(column("owner", String.class)).isNull();
      assertThat(read.request().clientCapabilities()).isNull();
      assertThat(read.request().arguments()).isNull();
      assertThat(read.request().owner()).isNull();
      assertThat(read.request().onTakeover()).isEqualTo(TakeoverPolicy.FAIL);
    }

    @Test
    void a_task_has_a_column_per_part() {
      TaskRecord task = task(TASK_ID).withLease(OWN);

      store.create(task);

      assertThat(column("owner", String.class)).isEqualTo(ALICE);
      assertThat(column("state", String.class)).isEqualTo("WORKING");
      assertThat(column("on_takeover", String.class)).isEqualTo("RESUME");
      assertThat(column("created_at", Long.class)).isEqualTo(NOW.toEpochMilli());
      assertThat(column("ttl_ms", Long.class)).isEqualTo(TTL.toMillis());
      assertThat(column("lease_owner", String.class)).isEqualTo(OWN.owner());
      assertThat(column("attributes", String.class)).isEqualTo("{}");
      assertThat(column("attempts", Integer.class)).isZero();
    }

    @Test
    void a_row_whose_attributes_are_not_an_object_fails_reads_loudly() {
      store.create(task(TASK_ID));
      jdbc.update(UPDATE + "attributes = '[]'");

      assertThatThrownBy(() -> store.get(TASK_ID))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("The task's 'attributes' is not an object");
    }

    @Test
    void a_claim_counts_its_attempt_in_the_row_only_over_an_expired_lease() {
      store.create(task(TASK_ID));

      store.claim(TASK_ID, OWN, NOW);
      assertThat(column("attempts", Integer.class)).isZero();
      store.claim(TASK_ID, NEXT, OWN.expiresAt());

      assertThat(column("attempts", Integer.class)).isOne();
      assertThat(column("lease_expires_at", Long.class)).isEqualTo(NEXT.expiresAt().toEpochMilli());
    }
  }

  @Nested
  class Deadlocks {

    private static final String DEADLOCK = "40001";

    private final AtomicInteger failures = new AtomicInteger();
    private final AtomicInteger inserts = new AtomicInteger();

    private JdbcTaskStore rejecting(String sqlState) {
      return new JdbcTaskStore(
          new RejectedInserts(DATA_SOURCE, sqlState, failures, inserts).dataSource(), TABLE, clock);
    }

    @Test
    void a_create_chosen_as_a_deadlock_victim_is_made_again() {
      JdbcTaskStore deadlocking = rejecting(DEADLOCK);
      failures.set(2);

      deadlocking.create(task(TASK_ID));

      assertThat(inserts).hasValue(3);
      assertThat(jdbc.queryForList(TASK_IDS, String.class)).containsExactly(TASK_ID);
    }

    @Test
    void a_retry_that_finds_the_winners_row_fails_as_already_existing() {
      store.create(task(TASK_ID));
      JdbcTaskStore deadlocking = rejecting(DEADLOCK);
      failures.set(1);
      TaskRecord again = task(TASK_ID);

      assertThatThrownBy(() -> deadlocking.create(again))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage("Task already exists: task-1");
      assertThat(inserts).hasValue(2);
    }

    @Test
    void a_create_that_keeps_deadlocking_gives_up_after_five_tries() {
      JdbcTaskStore deadlocking = rejecting(DEADLOCK);
      failures.set(Integer.MAX_VALUE);
      TaskRecord task = task(TASK_ID);

      assertThatThrownBy(() -> deadlocking.create(task))
          .isInstanceOf(DataAccessException.class)
          .hasRootCauseInstanceOf(SQLTransactionRollbackException.class);
      assertThat(inserts).hasValue(JdbcTaskStore.INSERT_TRIES).hasValue(5);
      assertThat(rows(TABLE)).isZero();
    }

    @Test
    void another_failure_is_not_retried() {
      JdbcTaskStore failing = rejecting("HY000");
      failures.set(1);
      TaskRecord task = task(TASK_ID);

      assertThatThrownBy(() -> failing.create(task)).isInstanceOf(DataAccessException.class);
      assertThat(inserts).hasValue(1);
      assertThat(rows(TABLE)).isZero();
    }
  }

  @Nested
  class Owner_hash {

    /** The lowercase hex SHA-256 of the owner's UTF-8 bytes. */
    private static String sha256(String owner) {
      try {
        return HexFormat.of()
            .formatHex(
                MessageDigest.getInstance("SHA-256")
                    .digest(owner.getBytes(StandardCharsets.UTF_8)));
      } catch (NoSuchAlgorithmException e) {
        throw new IllegalStateException(e);
      }
    }

    private List<String> indexes(String table) {
      return jdbc.queryForList(
          "SELECT INDEX_NAME FROM INFORMATION_SCHEMA.INDEXES WHERE TABLE_NAME = ?",
          String.class,
          table.toUpperCase(Locale.ROOT));
    }

    @Test
    void a_task_stores_the_sha256_of_its_owner() {
      store.create(task(TASK_ID));

      assertThat(column("owner_hash", String.class)).isEqualTo(sha256(ALICE)).hasSize(64);
    }

    @Test
    void a_task_hashes_its_owner_as_utf8() {
      String accented = "jos\u00e9";
      store.create(JdbcFixture.task(TASK_ID, accented, NOW, TTL));

      assertThat(column("owner_hash", String.class))
          .isEqualTo("d994e1d001886fe5b45b1267bd1fa2b752ac50742579bd3dad7b2a2aa0ed6866");
    }

    @Test
    void an_anonymous_task_has_no_owner_hash() {
      store.create(JdbcFixture.task(TASK_ID, null, NOW, TTL));

      assertThat(column("owner_hash", String.class)).isNull();
    }

    @Test
    void the_owners_count_needs_the_hash_to_match_as_well() {
      store.create(task(TASK_ID));
      jdbc.update(UPDATE + "owner_hash = ?", sha256("bob"));

      ActiveCounts counts = store.countActive(ALICE, NOW);

      assertThat(counts.owner()).isZero();
      assertThat(counts.total()).isOne();
    }

    @Test
    void the_owners_count_needs_the_owner_to_match_as_well() {
      store.create(task(TASK_ID));
      jdbc.update(UPDATE + "owner = 'mallory'");

      assertThat(store.countActive(ALICE, NOW).owner()).isZero();
      assertThat(store.countActive("mallory", NOW).owner()).isZero();
    }

    @Test
    void the_anonymous_count_reads_tasks_with_neither_owner_nor_hash() {
      store.create(JdbcFixture.task(TASK_ID, null, NOW, TTL));
      store.create(task("task-2"));

      ActiveCounts counts = store.countActive(null, NOW);

      assertThat(counts.owner()).isOne();
      assertThat(counts.total()).isEqualTo(2);
    }

    @Test
    void the_schema_indexes_the_hash_with_the_state_and_expiry() {
      assertThat(indexes(TABLE)).contains("CLEW_TASK_OWNER");
      assertThat(indexes(CUSTOM_TABLE)).contains("CUSTOM_TASK_OWNER");
    }
  }
}
