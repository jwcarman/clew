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

import static org.jwcarman.clew.task.jdbc.JdbcTaskColumns.json;
import static org.jwcarman.clew.task.jdbc.JdbcTaskColumns.millis;
import static org.jwcarman.clew.task.jdbc.JdbcTaskColumns.ownerHash;
import static org.jwcarman.clew.task.jdbc.JdbcTaskColumns.text;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.jwcarman.clew.engine.task.ActiveCounts;
import org.jwcarman.clew.engine.task.Lease;
import org.jwcarman.clew.engine.task.TaskIds;
import org.jwcarman.clew.engine.task.TaskRecord;
import org.jwcarman.clew.engine.task.TaskState;
import org.jwcarman.clew.engine.task.TaskStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.jdbc.core.ArgumentPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * A {@link TaskStore} in a relational database. Each task is one row, with a column for each part
 * of the task. The table must exist: the store never runs DDL. Reference scripts for PostgreSQL,
 * MySQL 8.0 or later, MariaDB 10.6 or later and H2 ship in this module as {@code
 * org/jwcarman/clew/task/jdbc/schema-<platform>.sql}, for the application to apply with Flyway,
 * Liquibase, {@code spring.sql.init} or by hand.
 *
 * <p>Every operation is one conditional {@code UPDATE} that checks its guard in its {@code WHERE}
 * clause and sets only the columns its effect changes: a lease renewal writes the lease and leaves
 * the journal alone. Nothing is read first and nothing is retried; the update count says whether
 * the guard held. An operation that returns the task reads it back afterwards, in the same
 * transaction.
 *
 * <p>Every operation runs on a connection of its own, never on the one a transaction of the calling
 * thread holds, whichever transaction manager began it: the store neither commits, rolls back nor
 * reads inside the application's transaction. Each call that writes runs in a transaction of its
 * own, on a transaction manager the store owns, so a task created inside an application's
 * transaction is stored even if that transaction rolls back. {@link #get} is one {@code SELECT}
 * outside any transaction, so a poll pays no transaction round trips and sees what is committed (on
 * a pool that hands out connections with autocommit off, the driver's implicit transaction
 * remains). The data source must therefore be able to hand out a second connection to a thread that
 * already holds one.
 *
 * <p>The store keeps no clock: {@link #get} returns a row whatever its expiry, and the caller
 * judges it. Expired rows are deleted after a successful {@link #create}, at most once a minute,
 * judged by the created task's creation time, in a transaction of their own; that only collects
 * garbage. A sweep that fails is logged at WARN and does not fail the create, whose task is already
 * stored.
 */
public final class JdbcTaskStore implements TaskStore {

  private static final Logger LOG = LoggerFactory.getLogger(JdbcTaskStore.class);
  private static final Duration SWEEP_INTERVAL = Duration.ofMinutes(1);
  private static final String TASK_ID_ARG = "taskId";

  /** How many times a create is made in all, when the database keeps choosing it as a victim. */
  static final int INSERT_TRIES = 5;

  /** The SQLState of a transaction rolled back as a deadlock or serialization victim. */
  private static final String DEADLOCK = "40001";

  private final JdbcTaskStatements sql;
  private final DataSource database;
  private final JdbcTemplate jdbc;
  private final TransactionTemplate transactions;
  private final AtomicReference<Instant> lastSweep = new AtomicReference<>(Instant.MIN);

  /**
   * Creates a store over the given table. Nothing is sent to the database until the first
   * operation.
   *
   * @param dataSource the database that holds the table
   * @param tableName the table, as {@code name} or {@code schema.name}
   * @throws IllegalArgumentException if the table name is not a plain or schema-qualified
   *     identifier
   */
  public JdbcTaskStore(DataSource dataSource, String tableName) {
    this.sql = new JdbcTaskStatements(tableName);
    this.database = ownKey(Objects.requireNonNull(dataSource, "dataSource"));
    this.jdbc = new JdbcTemplate(database);
    DataSourceTransactionManager manager = new DataSourceTransactionManager(database);
    this.transactions = new TransactionTemplate(manager);
    this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  }

  /**
   * The same database under a key of the store's own. Spring binds a thread's connection to the
   * data source instance, so under the application's instance the store would be handed the
   * connection of the application's JPA transaction, which its manager does not see as a
   * transaction to suspend: it would commit it or roll it back. A transaction-aware proxy would
   * hand out that connection all the same, so its target is used.
   */
  private static DataSource ownKey(DataSource dataSource) {
    DataSource target =
        dataSource instanceof TransactionAwareDataSourceProxy proxy
            ? Objects.requireNonNull(proxy.getTargetDataSource(), "targetDataSource")
            : dataSource;
    return new DelegatingDataSource(target);
  }

  /**
   * {@inheritDoc}
   *
   * <p>The task is one {@code INSERT}; a duplicate key is the existing task, and nothing is read
   * first. On MySQL and MariaDB (InnoDB), concurrent inserts of one ID can deadlock: each takes a
   * shared lock on the duplicate index record (a row an earlier delete left delete-marked, until it
   * is purged), and each then needs an exclusive lock to insert. The database rolls one back with
   * SQLState {@code 40001} and the other goes on. The rolled-back insert stored nothing, so it is
   * made again, at most five times in all: it then either stores the task or finds the winner's row
   * and fails as the task already existing.
   */
  @Override
  public TaskRecord create(TaskRecord initial) {
    Objects.requireNonNull(initial, "initial");
    Object[] values = JdbcTaskColumns.values(initial);
    insert(initial.taskId(), values);
    sweepIfDue(initial.request().createdAt());
    return initial;
  }

  /**
   * {@inheritDoc}
   *
   * <p>One {@code SELECT} outside any transaction, on a connection taken for it and closed after
   * it, so the read sees what other transactions committed, never a snapshot the caller's
   * transaction holds.
   *
   * <p>It does not go through the {@link JdbcTemplate}: in a caller's transaction, Spring would
   * keep the template's connection until that transaction ended, and the next read would see the
   * same snapshot.
   */
  @Override
  public Optional<TaskRecord> get(String taskId) {
    Objects.requireNonNull(taskId, TASK_ID_ARG);
    try (Connection connection = connect();
        PreparedStatement statement = connection.prepareStatement(sql.select)) {
      new ArgumentPreparedStatementSetter(new Object[] {text(taskId)}).setValues(statement);
      try (ResultSet row = statement.executeQuery()) {
        return row.next() ? Optional.of(JdbcTaskColumns.task(row)) : Optional.empty();
      }
    } catch (SQLException e) {
      throw translated(e);
    }
  }

  /** A connection that no transaction of the calling thread holds. */
  private Connection connect() {
    try {
      return database.getConnection();
    } catch (SQLException e) {
      throw new CannotGetJdbcConnectionException("Failed to obtain JDBC Connection", e);
    }
  }

  /** The exception the {@link JdbcTemplate} would have thrown for a failed read. */
  private DataAccessException translated(SQLException failure) {
    return Objects.requireNonNullElseGet(
        jdbc.getExceptionTranslator().translate("get", sql.select, failure),
        () -> new UncategorizedSQLException("get", sql.select, failure));
  }

  @Override
  public Optional<TaskRecord> claim(String taskId, Lease lease, Instant now) {
    Objects.requireNonNull(lease, "lease");
    Objects.requireNonNull(now, "now");
    return updateAndRead(
        taskId,
        sql.claim,
        text(lease.owner()),
        millis(lease.expiresAt()),
        text(lease.token()),
        millis(now),
        text(taskId),
        millis(now),
        millis(now));
  }

  @Override
  public boolean renewLease(String taskId, Lease held, Lease next) {
    Objects.requireNonNull(next, "next");
    return fenced(
        sql.renewLease,
        taskId,
        held,
        text(next.owner()),
        millis(next.expiresAt()),
        text(next.token()));
  }

  @Override
  public boolean recordJournal(String taskId, Lease held, ArrayNode journal) {
    Objects.requireNonNull(journal, "journal");
    return fenced(sql.recordJournal, taskId, held, json(journal));
  }

  @Override
  public boolean reportStatus(String taskId, Lease held, String message, Instant now) {
    Objects.requireNonNull(now, "now");
    return fenced(sql.reportStatus, taskId, held, text(message), millis(now));
  }

  @Override
  public boolean settle(String taskId, Lease held, TaskState state, JsonNode outcome, Instant now) {
    Objects.requireNonNull(state, "state");
    if (state != TaskState.COMPLETED && state != TaskState.FAILED) {
      throw new IllegalArgumentException("Cannot settle as " + state.wireName());
    }
    Objects.requireNonNull(outcome, "outcome");
    Objects.requireNonNull(now, "now");
    if (state == TaskState.COMPLETED) {
      return fenced(sql.complete, taskId, held, millis(now), json(outcome));
    }
    return fenced(
        sql.fail, taskId, held, millis(now), json(outcome), text(TaskRecord.failedStatus(outcome)));
  }

  @Override
  public boolean awaitInput(
      String taskId,
      Lease held,
      String key,
      JsonNode pendingRequest,
      ArrayNode journal,
      Instant now) {
    Objects.requireNonNull(key, "key");
    Objects.requireNonNull(pendingRequest, "pendingRequest");
    Objects.requireNonNull(journal, "journal");
    Objects.requireNonNull(now, "now");
    return fenced(
        sql.awaitInput, taskId, held, millis(now), json(journal), text(key), json(pendingRequest));
  }

  /**
   * {@inheritDoc}
   *
   * <p>The guard needs the pending key, which only the row knows, to have an answer among {@code
   * inputResponses}. So the pending key of a live task waiting for input is read first, by primary
   * key; if {@code inputResponses} has no member by that name, nothing is written. Otherwise one
   * guarded {@code UPDATE}, which also requires that pending key, decides the outcome: a task that
   * changed in between is simply not resumed. That is two statements, however many members {@code
   * inputResponses} has.
   */
  @Override
  public Optional<TaskRecord> resume(
      String taskId, String owner, JsonNode inputResponses, Lease lease, Instant now) {
    Objects.requireNonNull(taskId, TASK_ID_ARG);
    Objects.requireNonNull(inputResponses, "inputResponses");
    Objects.requireNonNull(now, "now");
    String statement = owner == null ? sql.resumeAnonymous : sql.resumeNamed;
    return inTransaction(() -> {
      String key = pendingKey(taskId, now);
      if (key == null || !inputResponses.has(key)) {
        return Optional.empty();
      }
      // The effect keeps only the pending key's answer, as TaskRecord.resume does.
      ObjectNode kept = JsonNodeFactory.instance.objectNode();
      kept.set(key, inputResponses.get(key));
      Object[] values = resumeValues(taskId, owner, key, kept, lease, now);
      return jdbc.update(statement, values) == 1
          ? read(sql.select, text(taskId))
          : Optional.empty();
    });
  }

  /** The pending key of a live task waiting for input, or null if it has none. */
  private String pendingKey(String taskId, Instant now) {
    List<String> pending =
        jdbc.queryForList(sql.pendingKey, String.class, text(taskId), millis(now));
    return pending.isEmpty() ? null : pending.getFirst();
  }

  /** The values of a resume's guarded {@code UPDATE}, the owner last when there is one. */
  private Object[] resumeValues(
      String taskId, String owner, String key, ObjectNode kept, Lease lease, Instant now) {
    List<Object> values =
        new ArrayList<>(
            List.of(
                millis(now),
                json(kept),
                text(lease == null ? null : lease.owner()),
                millis(lease == null ? null : lease.expiresAt()),
                text(lease == null ? null : lease.token()),
                text(taskId),
                text(key),
                millis(now)));
    if (owner != null) {
      values.add(text(owner));
    }
    return values.toArray();
  }

  @Override
  public boolean cancel(String taskId, String owner, Instant now) {
    Objects.requireNonNull(taskId, TASK_ID_ARG);
    Objects.requireNonNull(now, "now");
    Object[] values =
        owner == null
            ? new Object[] {millis(now), text(taskId), millis(now)}
            : new Object[] {millis(now), text(taskId), millis(now), text(owner)};
    String statement = owner == null ? sql.cancelAnonymous : sql.cancelNamed;
    return applied(inTransaction(() -> jdbc.update(statement, values)));
  }

  /**
   * {@inheritDoc}
   *
   * <p>Two {@code SELECT}s in one transaction over the rows that are neither terminal nor expired:
   * the total, which the schemas' index on {@code (state, expires_at)} serves, and the owner's,
   * which their index on {@code (owner_hash, state, expires_at)} serves, the owner itself compared
   * exactly as well. The owner's count is read second, so a create between the two can make it
   * exceed the total; it is clamped to the total.
   */
  @Override
  public ActiveCounts countActive(String owner, Instant now) {
    Objects.requireNonNull(now, "now");
    String ownerStatement = owner == null ? sql.countOwnerAnonymous : sql.countOwnerNamed;
    Object[] ownerValues =
        owner == null
            ? new Object[] {millis(now)}
            : new Object[] {text(ownerHash(owner)), text(owner), millis(now)};
    return inTransaction(() -> {
      long total = count(sql.countActive, millis(now));
      long owners = count(ownerStatement, ownerValues);
      return new ActiveCounts(Math.min(owners, total), total);
    });
  }

  /** Runs a {@code COUNT(*)} query. */
  private long count(String statement, Object... values) {
    return Objects.requireNonNullElse(jdbc.queryForObject(statement, Long.class, values), 0L);
  }

  /** Inserts the task's row, again after each deadlock while tries are left. */
  private void insert(String taskId, Object[] values) {
    for (int tries = 1; ; tries++) {
      try {
        inTransaction(() -> jdbc.update(sql.insert, values));
        return;
      } catch (DuplicateKeyException _) {
        throw new IllegalStateException("Task already exists: " + TaskIds.shortId(taskId));
      } catch (DataAccessException e) {
        if (tries == INSERT_TRIES || !deadlocked(e)) {
          throw e;
        }
        LOG.debug(
            "Creating task {} deadlocked with a concurrent create; trying again",
            TaskIds.shortId(taskId));
      }
    }
  }

  /** Whether the database rolled the statement back as a deadlock victim (SQLState 40001). */
  private static boolean deadlocked(Throwable failure) {
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      if (cause instanceof SQLException sqlException
          && DEADLOCK.equals(sqlException.getSQLState())) {
        return true;
      }
    }
    return false;
  }

  /**
   * Deletes every task that has expired at {@code now}.
   *
   * @param now the time to judge expiry by
   * @return how many tasks were deleted
   */
  int deleteExpired(Instant now) {
    Objects.requireNonNull(now, "now");
    return inTransaction(() -> jdbc.update(sql.deleteExpired, millis(now)));
  }

  /**
   * Deletes the tasks expired at {@code now} if the last sweep was at least {@link #SWEEP_INTERVAL}
   * before it. A sweep that fails is logged and left to the next one: it only collects garbage.
   */
  private void sweepIfDue(Instant now) {
    // Of concurrent creates, only the one that moves the last sweep forward sweeps.
    Instant previous = lastSweep.getAndUpdate(last -> due(last, now) ? now : last);
    if (!due(previous, now)) {
      return;
    }
    try {
      deleteExpired(now);
    } catch (DataAccessException | TransactionException e) {
      LOG.warn("Could not delete the expired tasks; the next sweep will try again", e);
    }
  }

  /** Whether a sweep is due at {@code now}, the last one having run at {@code last}. */
  private static boolean due(Instant last, Instant now) {
    return !now.isBefore(last.plus(SWEEP_INTERVAL));
  }

  /**
   * Runs a fenced write: its statement ends with the {@code WHERE task_id = ? AND <held>} guard,
   * whose parameters follow {@code values}.
   */
  private boolean fenced(String statement, String taskId, Lease held, Object... values) {
    Objects.requireNonNull(taskId, TASK_ID_ARG);
    Objects.requireNonNull(held, "held");
    List<Object> all = new ArrayList<>(List.of(values));
    all.add(text(taskId));
    all.add(text(held.owner()));
    all.add(millis(held.expiresAt()));
    all.add(text(held.token()));
    Object[] parameters = all.toArray();
    return applied(inTransaction(() -> jdbc.update(statement, parameters)));
  }

  /** Runs a guarded write and, if it applied, reads the task back in the same transaction. */
  private Optional<TaskRecord> updateAndRead(String taskId, String statement, Object... values) {
    Objects.requireNonNull(taskId, TASK_ID_ARG);
    return inTransaction(() ->
        jdbc.update(statement, values) == 1 ? read(sql.select, text(taskId)) : Optional.empty());
  }

  private Optional<TaskRecord> read(String query, Object... values) {
    List<TaskRecord> found = jdbc.query(query, (row, _) -> JdbcTaskColumns.task(row), values);
    return found.stream().findFirst();
  }

  private static boolean applied(int count) {
    return count == 1;
  }

  /**
   * Runs {@code work} in a new transaction, apart from any the calling thread is in, and returns
   * what it returned, which is never null.
   */
  private <T> T inTransaction(Supplier<T> work) {
    return Objects.requireNonNull(transactions.execute(_ -> work.get()), "result");
  }
}
