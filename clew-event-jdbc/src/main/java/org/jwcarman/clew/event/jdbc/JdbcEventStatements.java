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

import java.util.Collections;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * The store's SQL for one database and one pair of tables. Every statement is a fixed text with the
 * table names put in, whose prefix must be a plain or schema-qualified identifier; every value is a
 * bind parameter. Only {@link #heads} varies, in how many parameters it has.
 */
final class JdbcEventStatements {

  /** A plain identifier, optionally qualified by a schema: safe to put into SQL as it is. */
  private static final Pattern PREFIX = Pattern.compile("[A-Za-z_]\\w*(\\.[A-Za-z_]\\w*)?");

  /** MariaDB's setting, which older versions do not have, as the session sees it. */
  static final String SNAPSHOT_ISOLATION =
      """
      SELECT VARIABLE_VALUE FROM information_schema.SESSION_VARIABLES
      WHERE VARIABLE_NAME = 'innodb_snapshot_isolation'
      """;

  /** This database's reference script, as a class path resource. */
  final String schemaScript;

  /** Creates a name's counter at 0; does nothing, and never fails, if it is there. */
  final String create;

  /** Moves a name's counter on, which locks it until the transaction ends. */
  final String advance;

  final String insert;
  final String counter;
  final String read;
  final String newestBefore;
  final String oldest;
  final String delete;

  private final String counters;

  /**
   * Builds the statements.
   *
   * @param product the database's name, as its JDBC driver reports it
   * @param tablePrefix what the table names start with, as {@code prefix} or {@code schema.prefix}
   * @throws IllegalArgumentException if the prefix is not a plain or schema-qualified identifier
   * @throws IllegalStateException if the store does not support the database
   */
  JdbcEventStatements(String product, String tablePrefix) {
    Objects.requireNonNull(tablePrefix, "tablePrefix");
    if (!PREFIX.matcher(tablePrefix).matches()) {
      throw new IllegalArgumentException(
          "The event store's table prefix must be an identifier, optionally schema-qualified, but was '"
              + tablePrefix
              + "'");
    }
    String event = tablePrefix + "event";
    counters = tablePrefix + "event_counter";
    create =
        switch (product) {
          case "PostgreSQL" ->
              """
              INSERT INTO %s (name, position, last_appended_at)
              VALUES (?, 0, 0) ON CONFLICT (name) DO NOTHING
              """
                  .formatted(counters);
          // Not INSERT IGNORE: it would lock an existing row as shared, and two transactions that
          // then both want to update it deadlock.
          case "MySQL", "MariaDB" ->
              """
              INSERT INTO %s (name, position, last_appended_at)
              VALUES (?, 0, 0) ON DUPLICATE KEY UPDATE name = name
              """
                  .formatted(counters);
          // The schema's defaults fill the rest. MERGE ... USING can fail for a row that another
          // transaction creates.
          case "H2" -> "MERGE INTO %s (name) KEY (name) VALUES (?)".formatted(counters);
          default ->
              throw new IllegalStateException(
                  ("clew-event-jdbc does not support the database '%s'; use PostgreSQL, MySQL,"
                          + " MariaDB or H2, or define an EventStore bean of your own")
                      .formatted(product));
        };
    schemaScript =
        "org/jwcarman/clew/event/jdbc/schema-%s.sql".formatted(product.toLowerCase(Locale.ROOT));
    advance =
        """
        UPDATE %s SET
          position = position + ?, last_appended_at = GREATEST(last_appended_at, ?)
        WHERE name = ?
        """
            .formatted(counters);
    insert =
        """
        INSERT INTO %s (name, position, event_id, occurred_at, appended_at, data)
        VALUES (?, ?, ?, ?, ?, ?)
        """
            .formatted(event);
    counter = "SELECT position, last_appended_at FROM %s WHERE name = ?".formatted(counters);
    // One statement, so that the counter and the events are of one moment at every isolation level.
    // The page is chosen without the payloads, which a database may otherwise have to sort.
    read =
        """
        SELECT c.position AS head,
          e.position, e.event_id, e.occurred_at, e.appended_at, e.data
        FROM %s c
        LEFT JOIN (
          SELECT position FROM %s
          WHERE name = ? AND position > ? AND appended_at >= ?
          ORDER BY position LIMIT ?) p ON 1 = 1
        LEFT JOIN %s e ON e.name = c.name AND e.position = p.position
        WHERE c.name = ?
        """
            .formatted(counters, event, event);
    newestBefore =
        """
        SELECT position FROM %s
        WHERE name = ? AND appended_at < ?
        ORDER BY appended_at DESC, position DESC LIMIT 1
        """
            .formatted(event);
    oldest = "SELECT position FROM %s WHERE name = ? ORDER BY position LIMIT 1".formatted(event);
    delete = "DELETE FROM %s WHERE name = ? AND position >= ? AND position <= ?".formatted(event);
  }

  /** Finds the positions of the counters of this many names, at least one, that have a row. */
  String heads(int names) {
    return "SELECT name, position FROM %s WHERE name IN (%s)"
        .formatted(counters, String.join(", ", Collections.nCopies(names, "?")));
  }
}
