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

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.TakeoverPolicy;
import org.jwcarman.clew.autoconfigure.ClewEngineAutoConfiguration;
import org.jwcarman.clew.autoconfigure.task.DurableStoreClasses;
import org.jwcarman.clew.engine.task.InMemoryTaskStore;
import org.jwcarman.clew.engine.task.TaskRecord;
import org.jwcarman.clew.engine.task.TaskRequest;
import org.jwcarman.clew.engine.task.TaskStore;
import org.jwcarman.clew.task.jdbc.JdbcTaskStore;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceInitializationAutoConfiguration;
import org.springframework.boot.jdbc.init.DataSourceScriptDatabaseInitializer;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

/**
 * Runs with clew-task-jdbc on the classpath and clew-task-redis hidden, so that JDBC is the only
 * durable store module.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewJdbcTaskStoreAutoConfigurationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String STORE = "clew.tasks.store=";
  private static final String TABLE_NAME = "clew.tasks.jdbc.table-name=";

  /** Boot's embedded H2, with no table: nothing creates one. */
  private final ApplicationContextRunner withoutTable =
      new ApplicationContextRunner()
          .withClassLoader(new DurableStoreClasses(DurableStoreClasses.JDBC))
          .withConfiguration(
              AutoConfigurations.of(
                  DataSourceAutoConfiguration.class,
                  ClewJdbcTaskStoreAutoConfiguration.class,
                  ClewEngineAutoConfiguration.class));

  /** Boot's embedded H2, with the table created by spring.sql.init from the shipped H2 script. */
  private final ApplicationContextRunner withDataSource =
      withoutTable
          .withConfiguration(AutoConfigurations.of(DataSourceInitializationAutoConfiguration.class))
          .withPropertyValues(
              "spring.sql.init.schema-locations=classpath:org/jwcarman/clew/task/jdbc/schema-h2.sql");

  private final ApplicationContextRunner withoutDataSource =
      new ApplicationContextRunner()
          .withClassLoader(new DurableStoreClasses(DurableStoreClasses.JDBC))
          .withConfiguration(
              AutoConfigurations.of(
                  ClewJdbcTaskStoreAutoConfiguration.class, ClewEngineAutoConfiguration.class));

  @Nested
  class With_a_data_source {

    @Test
    void the_jdbc_store_wins_over_memory() {
      withDataSource.run(context -> {
        assertThat(context).hasSingleBean(TaskStore.class);
        assertThat(context.getBean(TaskStore.class)).isInstanceOf(JdbcTaskStore.class);
      });
    }

    @Test
    void jdbc_can_be_chosen_explicitly() {
      withDataSource
          .withPropertyValues(STORE + "jdbc")
          .run(context ->
              assertThat(context.getBean(TaskStore.class)).isInstanceOf(JdbcTaskStore.class));
    }

    @Test
    void clew_tasks_store_memory_keeps_memory() {
      withDataSource
          .withPropertyValues(STORE + "memory")
          .run(context -> {
            assertThat(context).hasSingleBean(TaskStore.class);
            assertThat(context.getBean(TaskStore.class)).isInstanceOf(InMemoryTaskStore.class);
          });
    }

    @Test
    void the_store_is_created_after_the_database_is_initialized() {
      withDataSource.run(context -> {
        String[] initializers =
            context.getBeanNamesForType(DataSourceScriptDatabaseInitializer.class);
        assertThat(initializers).hasSize(1);
        assertThat(context.getBeanFactory().getBeanDefinition("clewTaskStore").getDependsOn())
            .contains(initializers[0]);
      });
    }

    @Test
    void the_table_name_defaults_to_clew_task() {
      withDataSource.run(context ->
          assertThat(context.getBean(ClewJdbcTaskStoreProperties.class).tableName())
              .isEqualTo("clew_task"));
    }

    @Test
    void the_table_name_binds_from_the_property() {
      // The application's own store, so that no JDBC store looks for a table of that name.
      withDataSource
          .withBean("ownStore", TaskStore.class, () -> new InMemoryTaskStore(Clock.systemUTC()))
          .withPropertyValues(TABLE_NAME + "clew.tasks")
          .run(context ->
              assertThat(context.getBean(ClewJdbcTaskStoreProperties.class).tableName())
                  .isEqualTo("clew.tasks"));
    }

    @Test
    void an_unsafe_table_name_fails_startup_naming_the_property() {
      withDataSource
          .withPropertyValues(TABLE_NAME + "clew_task; DROP TABLE users")
          .run(context ->
              assertThat(context)
                  .getFailure()
                  .rootCause()
                  .isExactlyInstanceOf(IllegalArgumentException.class)
                  .hasMessageContaining("clew.tasks.jdbc.table-name")
                  .hasMessageContaining("clew_task; DROP TABLE users"));
    }

    @Test
    void the_jdbc_store_judges_expiry_by_the_application_clock() {
      Instant created = Instant.parse("2020-06-01T00:00:00Z");
      withDataSource
          .withBean(Clock.class, () -> Clock.fixed(created.plusSeconds(60), ZoneOffset.UTC))
          .run(context -> {
            TaskRequest request =
                new TaskRequest(
                    "slow",
                    JSON.createObjectNode(),
                    null,
                    null,
                    JsonNodeFactory.instance.objectNode(),
                    TakeoverPolicy.RESUME,
                    created,
                    Duration.ofHours(1));
            TaskStore store = context.getBean(TaskStore.class);
            store.create(TaskRecord.of("t1", "e1", request, JSON.createArrayNode()));

            // Live a minute after creation by the application clock; the system clock would
            // find the task's ttl long up.
            assertThat(store.get("t1")).isPresent();
          });
    }

    @Test
    void an_application_store_replaces_the_jdbc_one() {
      TaskStore own = new InMemoryTaskStore(Clock.systemUTC());
      withDataSource
          .withBean("ownStore", TaskStore.class, () -> own)
          .run(context -> assertThat(context.getBean(TaskStore.class)).isSameAs(own));
    }
  }

  @Nested
  class Without_the_table {

    /** The check's own failure, which the context's startup failure wraps. */
    private static Throwable tableFailure(AssertableApplicationContext context) {
      Throwable failure = context.getStartupFailure();
      while (failure != null && !(failure instanceof IllegalStateException)) {
        failure = failure.getCause();
      }
      return failure;
    }

    @Test
    void startup_fails_naming_the_script_and_the_property() {
      withoutTable.run(context ->
          assertThat(tableFailure(context))
              .hasMessageContaining("The JDBC task store's table 'clew_task' does not exist")
              .hasMessageContaining(
                  "spring.sql.init.mode=always and spring.sql.init.schema-locations="
                      + "classpath:org/jwcarman/clew/task/jdbc/schema-h2.sql")
              .hasMessageContaining("clew.tasks.jdbc.table-name"));
    }

    @Test
    void a_database_with_no_script_is_told_to_adapt_one() {
      assertThat(JdbcTaskTable.missing("db2", "clew_task"))
          .contains("scripts for PostgreSQL, MySQL, MariaDB and H2 only")
          .contains("classpath:org/jwcarman/clew/task/jdbc/schema-<platform>.sql");
    }

    @Test
    void a_store_named_by_the_property_is_checked_under_that_name() {
      withDataSource
          .withPropertyValues(TABLE_NAME + "mcp_tasks")
          .run(context ->
              assertThat(tableFailure(context))
                  .hasMessageContaining("table 'mcp_tasks' does not exist"));
    }
  }

  @Nested
  class Without_a_data_source {

    @Test
    void the_engine_refuses_memory_and_says_why() {
      withoutDataSource.run(context ->
          assertThat(context)
              .getFailure()
              .rootCause()
              .isExactlyInstanceOf(IllegalStateException.class)
              .hasMessage(
                  "clew-task-jdbc is on the classpath but no DataSource bean exists;"
                      + " configure a DataSource or set clew.tasks.store=memory"));
    }

    @Test
    void clew_tasks_store_memory_keeps_memory() {
      withoutDataSource
          .withPropertyValues(STORE + "memory")
          .run(context ->
              assertThat(context.getBean(TaskStore.class)).isInstanceOf(InMemoryTaskStore.class));
    }
  }
}
