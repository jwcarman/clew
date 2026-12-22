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
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.task.TaskStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.utility.DockerImageName;

/** The shipped MariaDB script on MariaDB 10.6, the oldest supported version. */
@Testcontainers
class Mariadb106TaskStoreContractIT extends JdbcTaskStoreContract {

  @Container
  private static final MariaDBContainer MARIADB =
      new MariaDBContainer(DockerImageName.parse("mariadb:10.6"));

  private static DataSource dataSource;

  private final TaskStore store = JdbcFixture.emptyStore(dataSource);

  @BeforeAll
  static void createTable() {
    dataSource = JdbcFixture.dataSource(MARIADB);
    JdbcFixture.applySchema(dataSource, "mariadb");
  }

  @Override
  DataSource database() {
    return dataSource;
  }

  @Override
  protected TaskStore store() {
    return store;
  }

  @Test
  void the_table_compares_exactly_and_has_its_indexes() {
    JdbcTemplate jdbc = new JdbcTemplate(dataSource);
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

    assertThat(collation).isEqualTo("utf8mb4_nopad_bin");
    assertThat(indexes).contains("clew_task_expires_at", "clew_task_active", "clew_task_owner");
  }
}
