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

import java.time.Clock;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.autoconfigure.ClewEngineAutoConfiguration;
import org.jwcarman.clew.autoconfigure.ClewProperties;
import org.jwcarman.clew.engine.task.InMemoryTaskStore;
import org.jwcarman.clew.engine.task.TaskStore;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class TaskStoreSelectionTest {

  private static final String STORE = "clew.tasks.store=";
  private static final String BOTH_PRESENT =
      "Both clew-task-redis and clew-task-jdbc are on the classpath; set clew.tasks.store to redis"
          + " or jdbc";

  private final ApplicationContextRunner plain =
      new ApplicationContextRunner()
          .withConfiguration(AutoConfigurations.of(ClewEngineAutoConfiguration.class))
          .withClassLoader(new DurableStoreClasses());

  private final ApplicationContextRunner redisOnly =
      plain.withClassLoader(new DurableStoreClasses(DurableStoreClasses.REDIS));

  private final ApplicationContextRunner jdbcOnly =
      plain.withClassLoader(new DurableStoreClasses(DurableStoreClasses.JDBC));

  private final ApplicationContextRunner bothDurableStores =
      plain.withClassLoader(
          new DurableStoreClasses(DurableStoreClasses.REDIS, DurableStoreClasses.JDBC));

  private static TaskStore someStore() {
    return new InMemoryTaskStore(Clock.systemUTC());
  }

  /** Claims the store a module would provide, so a test can see which store the condition picks. */
  @Configuration(proxyBeanMethods = false)
  static class Claims {
    @Bean
    @ConditionalOnClewTaskStore("redis")
    String redisClaim() {
      return "redis";
    }

    @Bean
    @ConditionalOnClewTaskStore("jdbc")
    String jdbcClaim() {
      return "jdbc";
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class Unknown {
    @Bean
    @ConditionalOnClewTaskStore("mongo")
    String mongoClaim() {
      return "mongo";
    }
  }

  @Nested
  class Memory {

    @Test
    void is_the_store_when_the_property_is_unset_and_no_durable_store_is_present() {
      plain.run(context ->
          assertThat(context.getBean(TaskStore.class)).isInstanceOf(InMemoryTaskStore.class));
    }

    @Test
    void the_property_has_no_default() {
      plain.run(
          context -> assertThat(context.getBean(ClewProperties.class).tasks().store()).isNull());
    }

    @Test
    void is_the_store_when_asked_for_even_with_a_durable_store_present() {
      bothDurableStores
          .withPropertyValues(STORE + "memory")
          .run(context ->
              assertThat(context.getBean(TaskStore.class)).isInstanceOf(InMemoryTaskStore.class));
    }

    @Test
    void is_never_replaced_by_a_store_the_application_supplies() {
      TaskStore supplied = someStore();
      bothDurableStores
          .withBean(TaskStore.class, () -> supplied)
          .run(context -> assertThat(context.getBean(TaskStore.class)).isSameAs(supplied));
    }
  }

  @Nested
  class Guard {

    @Test
    void refuses_two_durable_stores_without_a_choice() {
      bothDurableStores.run(
          context -> assertThat(context.getStartupFailure()).rootCause().hasMessage(BOTH_PRESENT));
    }

    @Test
    void asks_for_a_connection_factory_when_only_redis_is_present() {
      redisOnly.run(context ->
          assertThat(context.getStartupFailure())
              .rootCause()
              .hasMessage(
                  "clew-task-redis is on the classpath but no RedisConnectionFactory bean"
                      + " exists; configure Redis or set clew.tasks.store=memory"));
    }

    @Test
    void asks_for_a_data_source_when_only_jdbc_is_present() {
      jdbcOnly.run(context ->
          assertThat(context.getStartupFailure())
              .rootCause()
              .hasMessage(
                  "clew-task-jdbc is on the classpath but no DataSource bean exists;"
                      + " configure a DataSource or set clew.tasks.store=memory"));
    }

    @Test
    void refuses_a_chosen_store_whose_module_is_absent() {
      plain
          .withPropertyValues(STORE + "redis")
          .run(context ->
              assertThat(context.getStartupFailure())
                  .rootCause()
                  .hasMessage(
                      "clew.tasks.store=redis but clew-task-redis is not on the classpath"));
    }
  }

  @Nested
  class Property {

    @Test
    void refuses_an_unknown_value_naming_the_valid_ones() {
      plain
          .withPropertyValues(STORE + "mongo")
          .run(context ->
              assertThat(context.getStartupFailure())
                  .rootCause()
                  .hasMessage(
                      "clew.tasks.store must be one of memory, redis, jdbc, but is 'mongo'"));
    }
  }

  @Nested
  class Condition {

    @Test
    void unset_selects_redis_when_jdbc_is_absent() {
      redisOnly
          .withUserConfiguration(Claims.class)
          .withBean(TaskStore.class, TaskStoreSelectionTest::someStore)
          .withPropertyValues(STORE + "memory")
          .run(context -> assertThat(context).doesNotHaveBean("redisClaim"));
      redisOnly
          .withUserConfiguration(Claims.class)
          .withBean(TaskStore.class, TaskStoreSelectionTest::someStore)
          .run(context -> {
            assertThat(context).hasBean("redisClaim");
            assertThat(context).doesNotHaveBean("jdbcClaim");
          });
    }

    @Test
    void unset_selects_jdbc_when_redis_is_absent() {
      jdbcOnly
          .withUserConfiguration(Claims.class)
          .withBean(TaskStore.class, TaskStoreSelectionTest::someStore)
          .run(context -> {
            assertThat(context).hasBean("jdbcClaim");
            assertThat(context).doesNotHaveBean("redisClaim");
          });
    }

    @Test
    void unset_selects_neither_when_both_are_present() {
      bothDurableStores
          .withUserConfiguration(Claims.class)
          .withBean(TaskStore.class, TaskStoreSelectionTest::someStore)
          .run(context -> {
            assertThat(context).doesNotHaveBean("redisClaim");
            assertThat(context).doesNotHaveBean("jdbcClaim");
          });
    }

    @Test
    void a_chosen_store_wins_even_when_both_are_present() {
      bothDurableStores
          .withUserConfiguration(Claims.class)
          .withBean(TaskStore.class, TaskStoreSelectionTest::someStore)
          .withPropertyValues(STORE + "jdbc")
          .run(context -> {
            assertThat(context).hasBean("jdbcClaim");
            assertThat(context).doesNotHaveBean("redisClaim");
          });
    }

    @Test
    void a_value_other_than_redis_or_jdbc_is_a_mistake() {
      plain
          .withUserConfiguration(Unknown.class)
          .withBean(TaskStore.class, TaskStoreSelectionTest::someStore)
          .run(context ->
              assertThat(context.getStartupFailure())
                  .rootCause()
                  .hasMessageContaining("redis")
                  .hasMessageContaining("jdbc")
                  .hasMessageContaining("mongo"));
    }
  }
}
