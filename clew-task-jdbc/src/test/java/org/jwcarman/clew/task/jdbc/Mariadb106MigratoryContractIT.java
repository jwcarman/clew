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

import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.task.TaskStore;
import org.jwcarman.clew.task.jdbc.MigratoryFixture.Database;
import org.jwcarman.clew.task.tck.TaskStoreContract;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * The shipped changelog on MariaDB 10.6, the oldest supported version, applied at startup with no
 * DDL run by hand.
 */
@Testcontainers
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class Mariadb106MigratoryContractIT {

  @Container
  private static final MariaDBContainer MARIADB =
      new MariaDBContainer(DockerImageName.parse("mariadb:10.6"));

  @Nested
  class Migratory_alone extends TaskStoreContract {

    private static DataSource dataSource;

    private final TaskStore store = JdbcFixture.emptyStore(dataSource);

    @BeforeAll
    static void startTheApplication() {
      Database database = JdbcFixture.database(MARIADB);
      MigratoryFixture.migrate(database);
      dataSource = database.dataSource();
    }

    @Override
    protected TaskStore store() {
      return store;
    }

    @Test
    void ran_the_mariadb_change_set_and_created_a_nopad_table() {
      MariadbMigration.assertApplied(dataSource);
    }
  }

  @Nested
  class Another_table_name_through_an_included_changelog extends TaskStoreContract {

    private static final String TABLE = "mcp_tasks";

    private static DataSource dataSource;

    private final TaskStore store = JdbcFixture.emptyStore(dataSource, TABLE);

    @BeforeAll
    static void startTheApplication() {
      Database database = JdbcFixture.database(MARIADB);
      MigratoryFixture.include(database, TABLE);
      dataSource = database.dataSource();
    }

    @Override
    protected TaskStore store() {
      return store;
    }
  }
}
