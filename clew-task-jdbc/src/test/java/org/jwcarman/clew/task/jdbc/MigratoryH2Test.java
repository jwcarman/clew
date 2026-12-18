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

import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.task.TaskStore;
import org.jwcarman.clew.task.jdbc.MigratoryFixture.Database;
import org.jwcarman.clew.task.tck.TaskStoreContract;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The shipped changelog on H2, applied at startup by migratory (or, with migratory off, by an
 * application changelog that includes it), with no DDL run by hand.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class MigratoryH2Test {

  private static final String CUSTOM_TABLE = "mcp_tasks";
  private static final String APP_TABLE = "app_note";
  private static final String CHANGESET =
      "clew-task-1-h2 clew org/jwcarman/clew/task/jdbc/clew-task.changelog.yaml";

  private static List<String> tables(DataSource dataSource) {
    return new JdbcTemplate(dataSource)
        .queryForList(
            "SELECT LOWER(table_name) FROM information_schema.tables"
                + " WHERE table_schema = 'PUBLIC' ORDER BY 1",
            String.class);
  }

  private static String column(DataSource dataSource, String column) {
    return new JdbcTemplate(dataSource)
        .queryForObject(
            "SELECT " + column + " FROM DATABASECHANGELOG WHERE id = 'clew-task-1-h2'",
            String.class);
  }

  private static List<String> history(DataSource dataSource) {
    return new JdbcTemplate(dataSource)
        .queryForList(
            "SELECT id || ' ' || author || ' ' || filename FROM DATABASECHANGELOG"
                + " WHERE author = 'clew'",
            String.class);
  }

  @Nested
  class Migratory_alone extends TaskStoreContract {

    private static final Database DATABASE = Database.h2("migratory-alone");

    private final TaskStore store = JdbcFixture.emptyStore(DATABASE.dataSource());

    @BeforeAll
    static void startTheApplication() {
      MigratoryFixture.migrate(DATABASE);
    }

    @Override
    protected TaskStore store() {
      return store;
    }
  }

  @Nested
  class Another_table_name_through_an_included_changelog extends TaskStoreContract {

    private static final Database DATABASE = Database.h2("migratory-table-name");

    private final TaskStore store = JdbcFixture.emptyStore(DATABASE.dataSource(), CUSTOM_TABLE);

    @BeforeAll
    static void startTheApplication() {
      MigratoryFixture.include(DATABASE, CUSTOM_TABLE);
    }

    @Override
    protected TaskStore store() {
      return store;
    }
  }

  @Nested
  class Startup {

    @Test
    void creates_the_table_with_no_ddl_run_by_hand() {
      Database database = Database.h2("startup-creates");
      MigratoryFixture.migrate(database);

      assertThat(tables(database.dataSource())).contains(JdbcFixture.TABLE);
      assertThat(history(database.dataSource())).containsExactly(CHANGESET);
    }

    @Test
    void records_the_released_checksum() {
      Database database = Database.h2("startup-checksum");
      MigratoryFixture.migrate(database);

      assertThat(column(database.dataSource(), "MD5SUM"))
          .isEqualTo(ClewTaskChangelogTest.CHECKSUMS.get("clew-task-1-h2"));
    }

    @Test
    void adopts_a_table_created_by_hand() {
      Database database = Database.h2("startup-adopt");
      JdbcFixture.applySchema(database.dataSource(), "h2");
      MigratoryFixture.migrate(database);

      assertThat(column(database.dataSource(), "EXECTYPE")).isEqualTo("MARK_RAN");
    }

    @Test
    void halts_on_a_database_it_does_not_support() {
      Database hsqldb = new Database("jdbc:hsqldb:mem:unsupported", "sa", "");

      assertThatThrownBy(() -> MigratoryFixture.migrate(hsqldb))
          .rootCause()
          .hasMessageContaining(
              "clew's task table supports PostgreSQL, MySQL (8.0 or later is required by the"
                  + " schema) and H2 only (MariaDB is not supported)");
    }

    @Test
    void runs_the_applications_own_changelog_as_well() {
      Database database = Database.h2("startup-app");
      MigratoryFixture.start(database, MigratoryFixture.CHANGE_LOG + MigratoryFixture.APP);

      assertThat(tables(database.dataSource())).contains(JdbcFixture.TABLE, APP_TABLE);
    }

    @Test
    void applies_nothing_when_migratory_is_disabled() {
      Database database = Database.h2("startup-disabled");
      MigratoryFixture.start(
          database, MigratoryFixture.MIGRATORY_DISABLED, MigratoryFixture.NO_APP_CHANGELOG);

      assertThat(tables(database.dataSource())).isEmpty();
    }

    @Test
    void creates_only_the_named_table_when_another_name_is_given() {
      Database database = Database.h2("startup-table-name");
      MigratoryFixture.include(database, CUSTOM_TABLE);

      assertThat(tables(database.dataSource()))
          .containsExactly(
              CUSTOM_TABLE, CUSTOM_TABLE + "_changelog", CUSTOM_TABLE + "_changelog_lock");
    }

    /**
     * Migratory 0.2.0 does not hand Spring Boot's Liquibase parameters to its run, so another table
     * name needs the changelog included by the application's own Liquibase.
     */
    @Test
    void migratory_keeps_the_default_name_whatever_the_parameter_says() {
      Database database = Database.h2("startup-migratory-parameter");
      MigratoryFixture.start(
          database,
          MigratoryFixture.NO_APP_CHANGELOG,
          MigratoryFixture.TABLE_PARAMETER + CUSTOM_TABLE);

      assertThat(tables(database.dataSource()))
          .contains(JdbcFixture.TABLE)
          .doesNotContain(CUSTOM_TABLE);
    }

    @Test
    void applies_nothing_twice_after_switching_from_migratory_to_an_include() {
      Database database = Database.h2("startup-switch");
      MigratoryFixture.migrate(database);
      MigratoryFixture.start(
          database,
          MigratoryFixture.MIGRATORY_DISABLED,
          MigratoryFixture.CHANGE_LOG + MigratoryFixture.MASTER);

      assertThat(history(database.dataSource())).containsExactly(CHANGESET);
    }
  }
}
