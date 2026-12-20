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
package org.jwcarman.clew.autoconfigure.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.autoconfigure.ClewEngineAutoConfiguration;
import org.jwcarman.clew.autoconfigure.ClewProperties;
import org.jwcarman.clew.autoconfigure.LogCapture;
import org.jwcarman.clew.autoconfigure.aot.ProbedNames;
import org.jwcarman.clew.engine.task.InMemoryTaskStore;
import org.jwcarman.clew.engine.task.TaskStore;
import org.jwcarman.clew.task.jdbc.JdbcTaskStore;
import org.jwcarman.clew.task.redis.RedisTaskStore;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration;
import org.springframework.boot.diagnostics.LoggingFailureAnalysisReporter;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceInitializationAutoConfiguration;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/**
 * Which store keeps the tasks, over the store modules on the classpath and {@code
 * clew.tasks.store}. The test classpath has both modules; {@link DurableStoreClasses} hides one.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class TaskStoreSelectionTest {

  private static final String STORE = "clew.tasks.store=";

  /** Binds clew's properties, as the engine's auto-configuration does, and nothing else. */
  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(ClewProperties.class)
  static class BindsProperties {}

  /** Both store modules, without their connections. */
  private final ApplicationContextRunner withoutConnections =
      new ApplicationContextRunner()
          .withConfiguration(
              AutoConfigurations.of(
                  ClewRedisTaskStoreAutoConfiguration.class,
                  ClewJdbcTaskStoreAutoConfiguration.class,
                  ClewEngineAutoConfiguration.class));

  /**
   * Both store modules, with Redis configured but never contacted, and Boot's embedded H2 with the
   * table created from the shipped H2 script.
   */
  private final ApplicationContextRunner bothModules =
      withoutConnections
          .withConfiguration(
              AutoConfigurations.of(
                  DataRedisAutoConfiguration.class,
                  DataSourceAutoConfiguration.class,
                  DataSourceInitializationAutoConfiguration.class))
          .withPropertyValues(
              "spring.data.redis.host=127.0.0.1",
              "spring.sql.init.schema-locations=classpath:org/jwcarman/clew/task/jdbc/schema-h2.sql");

  @Nested
  class With_both_modules {

    @Test
    void both_modules_and_no_property_choose_redis() {
      bothModules.run(context -> {
        assertThat(context).hasSingleBean(TaskStore.class);
        assertThat(context.getBean(TaskStore.class)).isInstanceOf(RedisTaskStore.class);
      });
    }

    @Test
    void property_jdbc_with_both_modules_chooses_jdbc() {
      bothModules
          .withPropertyValues(STORE + "jdbc")
          .run(context -> {
            assertThat(context).hasSingleBean(TaskStore.class);
            assertThat(context.getBean(TaskStore.class)).isInstanceOf(JdbcTaskStore.class);
          });
    }

    @Test
    void property_redis_with_both_modules_chooses_redis() {
      bothModules
          .withPropertyValues(STORE + "redis")
          .run(context ->
              assertThat(context.getBean(TaskStore.class)).isInstanceOf(RedisTaskStore.class));
    }

    @Test
    void the_property_is_read_in_any_case() {
      bothModules
          .withPropertyValues(STORE + "JDBC")
          .run(context -> {
            assertThat(context.getBean(TaskStore.class)).isInstanceOf(JdbcTaskStore.class);
            assertThat(context.getBean(ClewProperties.class).tasks().store())
                .isEqualTo(ClewProperties.TaskStoreType.JDBC);
          });
    }

    @Test
    void property_memory_always_chooses_memory() {
      bothModules
          .withPropertyValues(STORE + "memory")
          .run(context -> {
            assertThat(context).hasSingleBean(TaskStore.class);
            assertThat(context.getBean(TaskStore.class)).isInstanceOf(InMemoryTaskStore.class);
          });
      withoutConnections
          .withPropertyValues(STORE + "memory")
          .run(context ->
              assertThat(context.getBean(TaskStore.class)).isInstanceOf(InMemoryTaskStore.class));
    }

    @Test
    void an_application_store_replaces_every_other() {
      TaskStore own = new InMemoryTaskStore();
      bothModules
          .withBean("ownStore", TaskStore.class, () -> own)
          .run(context -> {
            assertThat(context).hasSingleBean(TaskStore.class);
            assertThat(context.getBean(TaskStore.class)).isSameAs(own);
          });
    }
  }

  @Nested
  class Without_a_module {

    @Test
    void no_module_and_no_property_choose_memory() {
      withoutConnections
          .withClassLoader(new DurableStoreClasses())
          .run(context -> {
            assertThat(context.getBean(TaskStore.class)).isInstanceOf(InMemoryTaskStore.class);
            assertThat(context.getBean(ClewProperties.class).tasks().store()).isNull();
          });
    }

    @Test
    void property_redis_without_the_module_fails_naming_the_dependency() {
      bothModules
          .withClassLoader(new DurableStoreClasses(DurableStoreClasses.JDBC))
          .withPropertyValues(STORE + "redis")
          .run(context ->
              assertThat(context)
                  .getFailure()
                  .rootCause()
                  .isExactlyInstanceOf(IllegalStateException.class)
                  .hasMessage(
                      "clew.tasks.store is redis, but no clew-task-redis store is configured; add"
                          + " the org.jwcarman.clew:clew-task-redis dependency (its"
                          + " auto-configuration not excluded), or set clew.tasks.store=memory"));
    }

    @Test
    void property_redis_with_its_auto_configuration_excluded_fails_without_blaming_the_classpath() {
      new ApplicationContextRunner()
          .withConfiguration(
              AutoConfigurations.of(
                  ClewJdbcTaskStoreAutoConfiguration.class,
                  ClewEngineAutoConfiguration.class,
                  DataRedisAutoConfiguration.class))
          .withPropertyValues("spring.data.redis.host=127.0.0.1", STORE + "redis")
          .run(context ->
              assertThat(context)
                  .getFailure()
                  .rootCause()
                  .isExactlyInstanceOf(IllegalStateException.class)
                  .hasMessageContaining("no clew-task-redis store is configured")
                  .hasMessageNotContaining("classpath"));
    }

    @Test
    void property_jdbc_without_the_module_fails_naming_the_dependency() {
      bothModules
          .withClassLoader(new DurableStoreClasses(DurableStoreClasses.REDIS))
          .withPropertyValues(STORE + "jdbc")
          .run(context ->
              assertThat(context)
                  .getFailure()
                  .rootCause()
                  .hasMessageContaining("org.jwcarman.clew:clew-task-jdbc"));
    }
  }

  @Nested
  class Without_a_connection {

    @Test
    void a_durable_module_without_its_connection_fails_with_springs_missing_bean_message() {
      withoutConnections.run(context ->
          assertThat(context)
              .getFailure()
              .rootCause()
              .isInstanceOf(NoSuchBeanDefinitionException.class)
              .hasMessageContaining(
                  "org.springframework.data.redis.connection.RedisConnectionFactory"));
      withoutConnections
          .withPropertyValues(STORE + "jdbc")
          .run(context ->
              assertThat(context)
                  .getFailure()
                  .rootCause()
                  .isInstanceOf(NoSuchBeanDefinitionException.class)
                  .hasMessageContaining("javax.sql.DataSource"));
    }
  }

  @Nested
  class The_property {

    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    void an_empty_store_name_fails_listing_the_accepted_values(String value) {
      bothModules
          .withPropertyValues(STORE + value)
          .run(context ->
              assertThat(context)
                  .getFailure()
                  .rootCause()
                  .isExactlyInstanceOf(IllegalStateException.class)
                  .hasMessage(
                      "clew.tasks.store is blank; set it to memory, redis or jdbc, or remove it"));
    }

    @Test
    void an_unknown_store_name_fails_listing_the_accepted_values() {
      SpringApplicationBuilder application =
          new SpringApplicationBuilder(BindsProperties.class)
              .web(WebApplicationType.NONE)
              .bannerMode(Banner.Mode.OFF)
              .logStartupInfo(false);

      // Boot's own logging setup would replace the appender that captures the failure analysis.
      System.setProperty(LoggingSystem.SYSTEM_PROPERTY, LoggingSystem.NONE);
      List<ILoggingEvent> reported;
      try {
        reported =
            LogCapture.capture(
                LoggingFailureAnalysisReporter.class,
                Level.ERROR,
                () ->
                    assertThatThrownBy(() -> application.run("--" + STORE + "mongo"))
                        .hasRootCauseInstanceOf(IllegalArgumentException.class));
      } finally {
        System.clearProperty(LoggingSystem.SYSTEM_PROPERTY);
      }

      assertThat(reported)
          .singleElement()
          .extracting(ILoggingEvent::getFormattedMessage)
          .asString()
          .contains("clew.tasks.store")
          .contains("mongo")
          .contains("The following values are valid")
          .contains("JDBC")
          .contains("MEMORY")
          .contains("REDIS");
    }
  }

  @Nested
  class Probes {

    @Test
    void every_store_class_the_conditions_probe_is_a_native_hint() {
      assertThat(ProbedNames.all())
          .contains(ClewTaskStores.REDIS_STORE_CLASS, ClewTaskStores.JDBC_STORE_CLASS);
    }
  }
}
