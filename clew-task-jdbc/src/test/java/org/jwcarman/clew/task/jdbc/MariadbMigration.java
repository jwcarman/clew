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

import java.util.List;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;

/** What a MariaDB database shows after the shipped changelog has run on it. */
final class MariadbMigration {

  static final String COLLATION = "utf8mb4_nopad_bin";

  private MariadbMigration() {}

  /** Asserts that the MariaDB change set ran, the MySQL one did not, and the table's collation. */
  static void assertApplied(DataSource dataSource) {
    JdbcTemplate jdbc = new JdbcTemplate(dataSource);
    List<String> executed =
        jdbc.queryForList(
            "SELECT id FROM DATABASECHANGELOG WHERE EXECTYPE = 'EXECUTED'", String.class);
    String collation =
        jdbc.queryForObject(
            "SELECT TABLE_COLLATION FROM information_schema.TABLES"
                + " WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ?",
            String.class,
            JdbcFixture.TABLE);
    List<String> indexes =
        jdbc.queryForList(
            "SELECT INDEX_NAME FROM information_schema.STATISTICS"
                + " WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ?",
            String.class,
            JdbcFixture.TABLE);

    assertThat(executed).contains("clew-task-1-mariadb").doesNotContain("clew-task-1-mysql");
    assertThat(collation).isEqualTo(COLLATION);
    assertThat(indexes).contains("clew_task_expires_at", "clew_task_active", "clew_task_owner");
  }
}
