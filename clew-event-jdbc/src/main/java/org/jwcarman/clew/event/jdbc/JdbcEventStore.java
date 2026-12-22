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
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import javax.sql.DataSource;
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
 * <p>A position is a decimal number, the first event's being 1. Each event name has a row in the
 * counter table, which holds its newest position. An append moves the counter on, and the database
 * keeps that row locked until the transaction ends, so positions are committed in order and without
 * gaps, and a reader never goes past an event that commits later.
 *
 * <p><strong>Appends of one event name therefore wait for each other</strong>, from the first
 * append of a transaction until it commits or rolls back. clew appends a transaction's events just
 * before it commits, so the wait is short, unless something else holds up the commit after that.
 * How long a waiting append is allowed to wait is the application's setting: the database's lock
 * timeout, or the transaction's.
 *
 * <p>Isolation levels that refuse to update a row changed since the transaction first read refuse
 * an append too, if another transaction has published the same event in between; the transaction
 * then fails and can be tried again. That is repeatable read on PostgreSQL, where it is not the
 * default, and on MariaDB 11.6.2 or later, where it is: use read committed there, or set {@code
 * innodb_snapshot_isolation} to off.
 *
 * <p>Reads and trims never take part in the caller's transaction: a read inside one sees what is
 * committed, and nothing that the transaction itself has appended. They need a second connection
 * then, as does an append on a thread whose transaction has ended.
 */
public final class JdbcEventStore implements EventStore {

  private static final Logger LOG = LoggerFactory.getLogger(JdbcEventStore.class);

  /** The most events one transaction of a trim deletes, while appends of their name wait. */
  private static final int TRIM_BATCH = 1_000;

  private final JdbcEventStatements sql;
  private final JdbcTemplate jdbc;
  private final JdbcTemplate inserts;
  private final TransactionTemplate joined;
  private final TransactionTemplate separate;
  private final TransactionTemplate outside;
  private final Clock clock;

  /** One name's counter row. */
  private record Counter(long position, long lastAppendedAt) {}

  /** What a read found: the counter's row and the events of the page, all of one moment. */
  private record Page(long head, long trimmedThrough, List<StoredEvent> events) {}

  /**
   * Creates a store, and asks the database which one it is.
   *
   * @param dataSource the database that holds the tables
   * @param transactions the manager of the application's transactions on {@code dataSource}
   * @param tablePrefix what the table names start with, as {@code prefix} or {@code schema.prefix}
   * @param clock gives the append times
   * @throws IllegalArgumentException if the prefix is not a plain or schema-qualified identifier
   * @throws IllegalStateException if the store does not support the database
   */
  public JdbcEventStore(
      DataSource dataSource,
      PlatformTransactionManager transactions,
      String tablePrefix,
      Clock clock) {
    this.jdbc = new JdbcTemplate(dataSource);
    this.inserts = new JdbcTemplate(dataSource);
    this.inserts.setExceptionTranslator(withoutValues());
    this.joined = template(transactions, TransactionDefinition.PROPAGATION_REQUIRED);
    this.separate = template(transactions, TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    this.outside = template(transactions, TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
    this.clock = Objects.requireNonNull(clock, "clock");
    String product = jdbc.execute((ConnectionCallback<String>) JdbcEventStore::productName);
    this.sql = new JdbcEventStatements(product, tablePrefix);
  }

  private static String productName(Connection connection) throws SQLException {
    return connection.getMetaData().getDatabaseProductName();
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
   * <p>The events are written in the caller's transaction. Without one, or once it has ended, they
   * are written in a transaction of their own: after the end, Spring no longer accepts
   * synchronizations, but the connection may still be bound to the thread, and what is written to
   * it then is lost.
   *
   * <p>The counters are locked in the order in which their names first appear in the list.
   */
  @Override
  public void append(List<NewEvent> events) {
    LinkedHashMap<String, List<NewEvent>> byName =
        events.stream()
            .collect(
                Collectors.groupingBy(NewEvent::name, LinkedHashMap::new, Collectors.toList()));
    TransactionTemplate transaction =
        TransactionSynchronizationManager.isSynchronizationActive() ? joined : separate;
    transaction.executeWithoutResult(_ -> byName.forEach(this::append));
  }

  private void append(String name, List<NewEvent> events) {
    int count = events.size();
    long now = clock.millis();
    jdbc.update(sql.create, name);
    jdbc.update(sql.advance, count, now, name);
    // The row is this transaction's until it ends, so this reads what the update wrote.
    Counter counter =
        Objects.requireNonNull(
            jdbc.queryForObject(
                sql.appended, (row, _) -> new Counter(row.getLong(1), row.getLong(2)), name));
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
    return Long.toString(committed(sql.head, name));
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
    return new EventRead(
        events,
        Long.toString(next),
        page.trimmedThrough() > from || reached != from,
        next == page.head());
  }

  private Page page(String name, long from, long earliest, int limit) {
    ResultSetExtractor<Page> page = JdbcEventStore::page;
    return Objects.requireNonNull(
        outside.execute(_ -> jdbc.query(sql.read, page, name, from, earliest, limit, name)));
  }

  private static Page page(ResultSet rows) throws SQLException {
    long head = 0;
    long trimmedThrough = 0;
    List<StoredEvent> events = new ArrayList<>();
    while (rows.next()) {
      head = rows.getLong("head");
      trimmedThrough = rows.getLong("trimmed_through");
      if (rows.getString("event_id") != null) {
        events.add(
            new StoredEvent(
                Long.toString(rows.getLong("position")),
                rows.getString("event_id"),
                Instant.ofEpochMilli(rows.getLong("occurred_at")),
                Instant.ofEpochMilli(rows.getLong("appended_at")),
                rows.getString("data")));
      }
    }
    events.sort(Comparator.comparingLong(event -> parse(event.position())));
    return new Page(head, trimmedThrough, events);
  }

  /** The number of a position, or one past every log's head if this store did not make it. */
  private static long parse(String position) {
    try {
      long number = Long.parseLong(position);
      return number < 0 ? Long.MAX_VALUE : number;
    } catch (NumberFormatException _) {
      return Long.MAX_VALUE;
    }
  }

  /**
   * {@inheritDoc}
   *
   * <p>The events go in batches, each in a transaction of its own that locks the name's counter as
   * an append does, so an append waits for one batch at most. Each batch moves the counter's
   * trimmed position on together with the delete.
   */
  @Override
  public void trim(String name, Instant appendedBefore) {
    long last = committed(sql.newestBefore, name, appendedBefore.toEpochMilli());
    boolean more = last > 0;
    while (more) {
      more = Boolean.TRUE.equals(separate.execute(_ -> trimBatch(name, last)));
    }
  }

  /** Deletes the oldest events up to {@code last}, and returns whether some are left. */
  private boolean trimBatch(String name, long last) {
    if (jdbc.update(sql.advanceTrimmed, TRIM_BATCH, last, name, last) == 0) {
      return false; // another node has trimmed them
    }
    long through = first(sql.trimmed, name);
    jdbc.update(sql.deleteTrimmed, name, through - TRIM_BATCH, through);
    return through < last;
  }

  /** Returns the number a query finds outside the caller's transaction, or 0 if it finds none. */
  private long committed(String query, Object... values) {
    return Objects.requireNonNull(outside.execute(_ -> first(query, values)));
  }

  private long first(String query, Object... values) {
    List<Long> found = jdbc.queryForList(query, Long.class, values);
    return found.isEmpty() ? 0 : found.getFirst();
  }

  @Override
  public boolean joinsTransactions() {
    return true;
  }
}
