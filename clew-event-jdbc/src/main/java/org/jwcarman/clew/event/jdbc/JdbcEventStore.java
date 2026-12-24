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

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import javax.sql.DataSource;
import org.jwcarman.clew.api.ClewBeta;
import org.jwcarman.clew.engine.event.EventRead;
import org.jwcarman.clew.engine.event.EventStore;
import org.jwcarman.clew.engine.event.NewEvent;
import org.jwcarman.clew.engine.event.StoredEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.support.SQLExceptionTranslator;
import org.springframework.jdbc.support.SQLStateSQLExceptionTranslator;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * An {@link EventStore} in the application's relational database. An event published in a
 * transaction is written in that transaction, so the event and the change it tells of commit or
 * roll back together. The tables must exist: the store never runs DDL. Reference scripts for
 * PostgreSQL, MySQL 8.0 or later, MariaDB 10.6 or later and H2 ship in this module as {@code
 * org/jwcarman/clew/event/jdbc/schema-<platform>.sql}.
 *
 * <p>A position is {@code jdbc:} and a number, the first event's being 1. Each event name has a row
 * in the counter table, which holds its newest number. An append moves the counter on, and the
 * database keeps that row locked until the transaction ends, so positions are committed in order
 * and without gaps, and a reader never goes past an event that commits later.
 *
 * <p><strong>Appends of one event name therefore wait for each other</strong>, from the first
 * append of a transaction until it commits or rolls back. clew appends a transaction's events just
 * before it commits, and an append first flushes what the transaction still holds back, as JPA does
 * with entities, so the wait is short, unless something else holds up the commit after that. How
 * long a waiting append is allowed to wait is the application's setting: the database's lock
 * timeout, or the transaction's.
 *
 * <p>Isolation levels that refuse to update a row changed since the transaction first read refuse
 * an append too, if another transaction has published the same event in between; the transaction
 * then fails and can be tried again. That is repeatable read on MariaDB 11.6.2 or later, where it
 * is the default: use read committed there, or add {@code
 * ?sessionVariables=innodb_snapshot_isolation=OFF} to the JDBC URL. It is also repeatable read and
 * serializable on PostgreSQL, where, as the database's default, they can refuse the store's own
 * transactions too. At read uncommitted, on any database, a reader can go past an event that
 * commits later, and miss it.
 *
 * <p>On MySQL and MariaDB, if the first append ever of an event name rolls back, publishers that
 * wait for it can fail with a deadlock; they can try again.
 *
 * <p>After restoring a backup, raise every counter before the application starts: {@code UPDATE
 * clew_event_counter SET position = position + 1000000}. New events else take positions that
 * clients have read past, and the clients miss them and are not told. If you restore the same
 * backup again, add more than the last time.
 *
 * <p>Reads and trims never take part in the caller's transaction: a read inside one sees what is
 * committed, and nothing that the transaction itself has appended. They need a second connection
 * then, as does an append on a thread whose transaction has ended. The database is asked to end a
 * read that takes longer than the store's read timeout, and the read then fails; when the database
 * itself does not answer, only a timeout of the driver's connections ends it.
 */
@ClewBeta
public final class JdbcEventStore implements EventStore {

  private static final Logger LOG = LoggerFactory.getLogger(JdbcEventStore.class);

  /** What a position starts with, so that no other store's is taken for one of this store's. */
  private static final String PREFIX = "jdbc:";

  /** The most events one transaction of a trim deletes. */
  private static final int TRIM_BATCH = 1_000;

  private final JdbcEventStatements sql;
  private final JdbcTemplate jdbc;
  private final JdbcTemplate reads;
  private final JdbcTemplate inserts;
  private final TransactionTemplate joined;
  private final TransactionTemplate separate;
  private final TransactionTemplate outside;
  private final Clock clock;

  /** One name's counter row. */
  private record Counter(long position, long lastAppendedAt) {}

  /** What a read found: the counter's position and the page's events, all of one moment. */
  private record Page(long head, List<StoredEvent> events) {}

  /**
   * Creates a store, and asks the database which one it is.
   *
   * @param dataSource the database that holds the tables
   * @param transactions the manager of the application's transactions on {@code dataSource}. An
   *     event published in a transaction of another manager is committed on its own, before it
   * @param tablePrefix what the table names start with, as {@code prefix} or {@code schema.prefix}
   * @param readTimeout how long a read may take, in whole seconds: a fraction is dropped
   * @param clock gives the append times
   * @throws IllegalArgumentException if the prefix is not a plain or schema-qualified identifier,
   *     or the timeout is less than a second
   * @throws IllegalStateException if the store does not support the database, or the manager does
   *     not manage {@code dataSource}, which cannot be seen on a pool with auto-commit off
   */
  public JdbcEventStore(
      DataSource dataSource,
      PlatformTransactionManager transactions,
      String tablePrefix,
      Duration readTimeout,
      Clock clock) {
    if (readTimeout.toSeconds() < 1) {
      throw new IllegalArgumentException("readTimeout must be at least 1s, not " + readTimeout);
    }
    this.jdbc = new JdbcTemplate(dataSource);
    this.reads = new JdbcTemplate(dataSource);
    this.reads.setQueryTimeout(Math.toIntExact(readTimeout.toSeconds()));
    this.inserts = new JdbcTemplate(dataSource);
    this.inserts.setExceptionTranslator(withoutValues());
    this.joined = template(transactions, TransactionDefinition.PROPAGATION_REQUIRED);
    this.separate = template(transactions, TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    this.outside = template(transactions, TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
    this.clock = Objects.requireNonNull(clock, "clock");
    ConnectionCallback<String> product = this::product;
    this.sql = new JdbcEventStatements(separate.execute(_ -> jdbc.execute(product)), tablePrefix);
  }

  /** Returns the database's name, given a connection inside a transaction. */
  private String product(Connection connection) throws SQLException {
    if (connection.getAutoCommit()) {
      // Each statement would commit alone, so a counter's lock would not last until the commit.
      throw new IllegalStateException(
          "The JDBC event store's transaction manager does not manage its DataSource, so clients"
              + " could miss events. With two data sources, mark the DataSource and its own"
              + " transaction manager both @Primary, or define a JdbcEventStore bean with the two"
              + " that belong together.");
    }
    String product = connection.getMetaData().getDatabaseProductName();
    if (product.equals("MariaDB")
        && connection.getTransactionIsolation() == Connection.TRANSACTION_REPEATABLE_READ
        && jdbc.queryForList(JdbcEventStatements.SNAPSHOT_ISOLATION, String.class).contains("ON")) {
      LOG.warn(
          "MariaDB runs with innodb_snapshot_isolation on at repeatable read: it fails most"
              + " transactions that publish the same event at once. Use READ COMMITTED, or add"
              + " ?sessionVariables=innodb_snapshot_isolation=OFF to the JDBC URL.");
    }
    return product;
  }

  private static TransactionTemplate template(
      PlatformTransactionManager transactions, int propagation) {
    TransactionTemplate template = new TransactionTemplate(transactions);
    template.setPropagationBehavior(propagation);
    return template;
  }

  /**
   * Translates a failure by its SQLState alone. A driver's message may quote the row, as
   * PostgreSQL's does for a failed batch, and whoever logs the exception would log the payload.
   */
  private static SQLExceptionTranslator withoutValues() {
    SQLExceptionTranslator translator = new SQLStateSQLExceptionTranslator();
    return (task, statement, failure) -> {
      LOG.debug("The database refused events", failure);
      String state = failure.getSQLState();
      SQLException told =
          new SQLException(
              "the database refused the events (SQLState %s, error code %d); DEBUG shows its message"
                  .formatted(state, failure.getErrorCode()),
              state,
              failure.getErrorCode());
      DataAccessException translated = translator.translate(task, statement, told);
      return translated == null ? new UncategorizedSQLException(task, statement, told) : translated;
    };
  }

  /** Returns where the reference script for this database is, as a {@code classpath:} location. */
  public String schemaScript() {
    return "classpath:" + sql.schemaScript;
  }

  /**
   * {@inheritDoc}
   *
   * <p>The events are written in the caller's transaction, or without one in a transaction of their
   * own. So are those of an {@code afterCompletion} callback, where Spring accepts no more
   * synchronizations, but the ended transaction's connection may still be bound to the thread. Do
   * not call this from an {@code afterCommit} callback: the events would join the ended transaction
   * and be lost.
   *
   * <p>What the transaction has yet to write is flushed first, so that the counters are its last
   * locks: else two publishers could each hold what the other waits for. That also writes changes
   * that JPA's {@code FlushMode.MANUAL} holds back. The counters are locked in the order in which
   * their names first appear in the list.
   */
  @Override
  public void append(List<NewEvent> events) {
    LinkedHashMap<String, List<NewEvent>> byName =
        events.stream()
            .collect(
                Collectors.groupingBy(NewEvent::name, LinkedHashMap::new, Collectors.toList()));
    TransactionTemplate transaction =
        TransactionSynchronizationManager.isSynchronizationActive() ? joined : separate;
    transaction.executeWithoutResult(status -> {
      status.flush();
      byName.forEach(this::append);
    });
  }

  private void append(String name, List<NewEvent> events) {
    int count = events.size();
    long now = clock.millis();
    jdbc.update(sql.create, name);
    jdbc.update(sql.advance, count, now, name);
    // The row is this transaction's until it ends, so this reads what the update wrote.
    Counter counter = counter(jdbc, name);
    long before = counter.position() - count;
    inserts.batchUpdate(
        sql.insert,
        IntStream.range(0, count)
            .mapToObj(i -> row(events.get(i), before + 1 + i, counter.lastAppendedAt()))
            .toList());
  }

  private static Object[] row(NewEvent event, long position, long appendedAt) {
    return new Object[] {
      event.name(),
      position,
      event.eventId(),
      event.occurredAt().toEpochMilli(),
      appendedAt,
      event.json()
    };
  }

  @Override
  public String head(String name) {
    Counter counter = Objects.requireNonNull(outside.execute(_ -> counter(reads, name)));
    return format(counter.position());
  }

  /** {@inheritDoc} This is one query. */
  @Override
  public Map<String, String> heads(Collection<String> names) {
    Map<String, String> heads = new HashMap<>();
    names.forEach(name -> heads.put(name, format(0)));
    if (!heads.isEmpty()) {
      RowCallbackHandler counters = row -> heads.put(row.getString(1), format(row.getLong(2)));
      outside.executeWithoutResult(
          _ -> reads.query(sql.heads(heads.size()), counters, heads.keySet().toArray()));
    }
    return heads;
  }

  /** Returns a name's counter, at 0 if it has no row yet. */
  private Counter counter(JdbcTemplate template, String name) {
    List<Counter> found =
        template.query(sql.counter, (row, _) -> new Counter(row.getLong(1), row.getLong(2)), name);
    return found.isEmpty() ? new Counter(0, 0) : found.getFirst();
  }

  @Override
  public EventRead read(String name, String after, Instant notBefore, int limit) {
    if (limit < 1) {
      throw new IllegalArgumentException("limit must be at least 1, not " + limit);
    }
    long from = parse(after);
    long earliest = notBefore == null ? Long.MIN_VALUE : notBefore.toEpochMilli();
    Page page = page(name, from, earliest, limit);
    List<StoredEvent> events = page.events();
    // Positions have no gaps, so everything between the start and the first event was missed, and
    // without an event, everything up to the head.
    long reached = events.isEmpty() ? page.head() : parse(events.getFirst().position()) - 1;
    long next = events.isEmpty() ? page.head() : parse(events.getLast().position());
    return new EventRead(events, format(next), reached != from, next == page.head());
  }

  private Page page(String name, long from, long earliest, int limit) {
    ResultSetExtractor<Page> page = JdbcEventStore::page;
    return Objects.requireNonNull(
        outside.execute(_ -> reads.query(sql.read, page, name, from, earliest, limit, name)));
  }

  private static Page page(ResultSet rows) throws SQLException {
    long head = 0;
    List<StoredEvent> events = new ArrayList<>();
    while (rows.next()) {
      head = rows.getLong("head");
      if (rows.getString("event_id") != null) {
        events.add(
            new StoredEvent(
                format(rows.getLong("position")),
                rows.getString("event_id"),
                Instant.ofEpochMilli(rows.getLong("occurred_at")),
                Instant.ofEpochMilli(rows.getLong("appended_at")),
                rows.getString("data")));
      }
    }
    events.sort(Comparator.comparingLong(event -> parse(event.position())));
    return new Page(head, events);
  }

  private static String format(long number) {
    return PREFIX + number;
  }

  /** The number of a position, or one past every log's head if this store did not make it. */
  private static long parse(String position) {
    if (!position.startsWith(PREFIX)) {
      return Long.MAX_VALUE;
    }
    try {
      long number = Long.parseLong(position.substring(PREFIX.length()));
      return number < 0 ? Long.MAX_VALUE : number;
    } catch (NumberFormatException _) {
      return Long.MAX_VALUE;
    }
  }

  /**
   * {@inheritDoc}
   *
   * <p>The oldest events go first, in batches that each are a transaction of their own, so that a
   * reader sees only the front of the log missing, and an append never waits for more than a batch.
   * On MariaDB a batch can wait for a transaction that has appended to end.
   */
  @Override
  public void trim(String name, Instant appendedBefore) {
    long last = committed(sql.newestBefore, name, appendedBefore.toEpochMilli());
    long first = committed(sql.oldest, name);
    // Another node may have trimmed the log to its end between the two.
    for (long from = first; from > 0 && from <= last; from += TRIM_BATCH) {
      Object[] batch = {name, from, Math.min(from + TRIM_BATCH - 1, last)};
      separate.executeWithoutResult(_ -> jdbc.update(sql.delete, batch));
    }
  }

  /** Returns the position a query finds outside the caller's transaction, or 0 if it finds none. */
  private long committed(String query, Object... values) {
    List<Long> found =
        Objects.requireNonNull(outside.execute(_ -> reads.queryForList(query, Long.class, values)));
    return found.isEmpty() ? 0 : found.getFirst();
  }

  @Override
  public boolean joinsTransactions() {
    return true;
  }
}
