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

import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * Starts and stops a Spring Boot application on a database, with every auto-configuration on the
 * test classpath, as a user's application would run. Migratory and Spring Boot's Liquibase apply
 * their changelogs during startup; the application then closes, and the database keeps the result.
 */
final class MigratoryFixture {

  /** A master changelog that includes clew's changelog, for {@code migratory.enabled=false}. */
  static final String MASTER = "classpath:db/changelog/master.yaml";

  /** An application's own changelog, which creates {@code app_note}. */
  static final String APP = "classpath:db/changelog/app.yaml";

  static final String NO_APP_CHANGELOG = "spring.liquibase.enabled=false";
  static final String MIGRATORY_DISABLED = "migratory.enabled=false";
  static final String TABLE_PARAMETER = "spring.liquibase.parameters.clew_task_table=";
  static final String CHANGE_LOG = "spring.liquibase.change-log=";

  private MigratoryFixture() {}

  /** Where a database is reached. */
  record Database(String url, String username, String password) {

    /** An in-process H2 database that lives until the JVM exits. */
    static Database h2(String name) {
      return new Database("jdbc:h2:mem:" + name + ";DB_CLOSE_DELAY=-1", "sa", "");
    }

    DataSource dataSource() {
      return new DriverManagerDataSource(url, username, password);
    }
  }

  /** The application, configured by auto-configuration alone. */
  @SpringBootConfiguration(proxyBeanMethods = false)
  @EnableAutoConfiguration
  static class App {}

  /** Starts the application on {@code database} with {@code properties}, then closes it. */
  static void start(Database database, String... properties) {
    List<String> all =
        new ArrayList<>(
            List.of(
                "spring.main.banner-mode=off",
                "spring.main.log-startup-info=false",
                "spring.datasource.url=" + database.url(),
                "spring.datasource.username=" + database.username(),
                "spring.datasource.password=" + database.password()));
    all.addAll(List.of(properties));
    new SpringApplicationBuilder(App.class)
        .web(WebApplicationType.NONE)
        .properties(all.toArray(String[]::new))
        .run()
        .close();
  }

  /** Starts the application with migratory alone, which creates the default table. */
  static void migrate(Database database) {
    start(database, NO_APP_CHANGELOG);
  }

  /**
   * Starts the application with migratory off and a master changelog that includes clew's, creating
   * {@code table}. The run keeps its own history tables, so it can share a database with a run that
   * created the default table.
   */
  static void include(Database database, String table) {
    start(
        database,
        MIGRATORY_DISABLED,
        CHANGE_LOG + MASTER,
        TABLE_PARAMETER + table,
        "spring.liquibase.database-change-log-table=" + table + "_changelog",
        "spring.liquibase.database-change-log-lock-table=" + table + "_changelog_lock");
  }
}
