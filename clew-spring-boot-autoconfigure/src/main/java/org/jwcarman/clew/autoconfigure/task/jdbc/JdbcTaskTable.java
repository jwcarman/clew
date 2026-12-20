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
package org.jwcarman.clew.autoconfigure.task.jdbc;

import java.sql.DatabaseMetaData;
import java.util.Set;
import javax.sql.DataSource;
import org.jwcarman.clew.task.jdbc.JdbcTaskStore;
import org.springframework.boot.jdbc.DatabaseDriver;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.support.JdbcUtils;
import org.springframework.jdbc.support.MetaDataAccessException;

/**
 * The startup check that the JDBC store's table exists. clew never creates it, so the application
 * may have forgotten to: without this check that shows only at the first task call, as a raw SQL
 * error. This fails startup instead, naming the script for the database and the property.
 */
final class JdbcTaskTable {

  /** Where clew-task-jdbc's reference scripts are, by Spring Boot's platform name. */
  static final String SCRIPT = "classpath:org/jwcarman/clew/task/jdbc/schema-%s.sql";

  /** The platforms clew-task-jdbc ships a script for. */
  private static final Set<String> SCRIPTED = Set.of("postgresql", "mysql", "mariadb", "h2");

  /** The ID the startup check reads: no task has it, so the read finds no row. */
  private static final String PROBE_ID = "clew-table-probe";

  private JdbcTaskTable() {}

  /**
   * Checks that {@code tableName} can be queried.
   *
   * @throws IllegalStateException naming the script and the property, if the table does not exist
   */
  static void require(DataSource dataSource, String tableName) {
    try {
      new JdbcTaskStore(dataSource, tableName).get(PROBE_ID);
    } catch (BadSqlGrammarException e) {
      throw new IllegalStateException(missing(platform(dataSource), tableName), e);
    }
  }

  /** The message for a missing table on {@code platform}, a Spring Boot platform name. */
  static String missing(String platform, String tableName) {
    String script = SCRIPT.formatted(SCRIPTED.contains(platform) ? platform : "<platform>");
    String create =
        SCRIPTED.contains(platform)
            ? "Create it with " + script
            : "clew-task-jdbc has scripts for PostgreSQL, MySQL, MariaDB and H2 only; create it"
                + " from one of them, "
                + script;
    return ("The JDBC task store's table '%s' does not exist. %s, through Flyway, Liquibase or by"
            + " hand, or with spring.sql.init.mode=always and spring.sql.init.schema-locations=%s;"
            + " or set clew.tasks.jdbc.table-name to the table you created.")
        .formatted(tableName, create, script);
  }

  private static String platform(DataSource dataSource) {
    try {
      String product =
          JdbcUtils.extractDatabaseMetaData(dataSource, DatabaseMetaData::getDatabaseProductName);
      return DatabaseDriver.fromProductName(product).getId();
    } catch (MetaDataAccessException _) {
      return DatabaseDriver.UNKNOWN.getId();
    }
  }
}
