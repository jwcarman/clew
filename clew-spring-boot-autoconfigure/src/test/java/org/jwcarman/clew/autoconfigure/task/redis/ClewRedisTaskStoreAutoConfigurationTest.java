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
package org.jwcarman.clew.autoconfigure.task.redis;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.autoconfigure.ClewEngineAutoConfiguration;
import org.jwcarman.clew.autoconfigure.task.DurableStoreClasses;
import org.jwcarman.clew.engine.task.InMemoryTaskStore;
import org.jwcarman.clew.engine.task.TaskStore;
import org.jwcarman.clew.task.redis.RedisTaskStore;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Runs with clew-task-redis on the classpath and clew-task-jdbc hidden, so that Redis is the only
 * durable store module.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewRedisTaskStoreAutoConfigurationTest {

  private static final String STORE = "clew.tasks.store=";

  /** Redis is configured but never contacted: a connection is made only when a task is stored. */
  private final ApplicationContextRunner withRedis =
      new ApplicationContextRunner()
          .withClassLoader(new DurableStoreClasses(DurableStoreClasses.REDIS))
          .withConfiguration(
              AutoConfigurations.of(
                  DataRedisAutoConfiguration.class,
                  ClewRedisTaskStoreAutoConfiguration.class,
                  ClewEngineAutoConfiguration.class))
          .withPropertyValues("spring.data.redis.host=127.0.0.1");

  private final ApplicationContextRunner withoutRedis =
      new ApplicationContextRunner()
          .withClassLoader(new DurableStoreClasses(DurableStoreClasses.REDIS))
          .withConfiguration(
              AutoConfigurations.of(
                  ClewRedisTaskStoreAutoConfiguration.class, ClewEngineAutoConfiguration.class));

  @Nested
  class With_a_connection_factory {

    @Test
    void the_redis_store_wins_over_memory() {
      withRedis.run(context -> {
        assertThat(context).hasSingleBean(TaskStore.class);
        assertThat(context.getBean(TaskStore.class)).isInstanceOf(RedisTaskStore.class);
      });
    }

    @Test
    void redis_can_be_chosen_explicitly() {
      withRedis
          .withPropertyValues(STORE + "redis")
          .run(context ->
              assertThat(context.getBean(TaskStore.class)).isInstanceOf(RedisTaskStore.class));
    }

    @Test
    void clew_tasks_store_memory_keeps_memory() {
      withRedis
          .withPropertyValues(STORE + "memory")
          .run(context -> {
            assertThat(context).hasSingleBean(TaskStore.class);
            assertThat(context.getBean(TaskStore.class)).isInstanceOf(InMemoryTaskStore.class);
          });
    }

    @Test
    void the_key_prefix_defaults_to_a_hash_tagged_clew_tasks() {
      withRedis.run(context ->
          assertThat(context.getBean(ClewRedisTaskStoreProperties.class).keyPrefix())
              .isEqualTo("{clew:tasks}:"));
    }

    @Test
    void the_key_prefix_binds_from_the_property() {
      withRedis
          .withPropertyValues("clew.tasks.redis.key-prefix=mine:")
          .run(context ->
              assertThat(context.getBean(ClewRedisTaskStoreProperties.class).keyPrefix())
                  .isEqualTo("mine:"));
    }

    @Test
    void a_connection_factory_alone_is_enough() {
      new ApplicationContextRunner()
          .withClassLoader(new DurableStoreClasses(DurableStoreClasses.REDIS))
          .withConfiguration(
              AutoConfigurations.of(
                  ClewRedisTaskStoreAutoConfiguration.class, ClewEngineAutoConfiguration.class))
          .withBean(
              RedisConnectionFactory.class, () -> new LettuceConnectionFactory("127.0.0.1", 6379))
          .run(context -> {
            assertThat(context).doesNotHaveBean(StringRedisTemplate.class);
            assertThat(context.getBean(TaskStore.class)).isInstanceOf(RedisTaskStore.class);
          });
    }

    @Test
    void an_application_store_replaces_the_redis_one() {
      TaskStore own = new InMemoryTaskStore(Clock.systemUTC());
      withRedis
          .withBean("ownStore", TaskStore.class, () -> own)
          .run(context -> assertThat(context.getBean(TaskStore.class)).isSameAs(own));
    }
  }

  @Nested
  class Without_a_connection_factory {

    @Test
    void the_engine_refuses_memory_and_says_why() {
      withoutRedis.run(context ->
          assertThat(context)
              .getFailure()
              .rootCause()
              .isExactlyInstanceOf(IllegalStateException.class)
              .hasMessage(
                  "clew-task-redis is on the classpath but no RedisConnectionFactory bean"
                      + " exists; configure Redis or set clew.tasks.store=memory"));
    }

    @Test
    void clew_tasks_store_memory_keeps_memory() {
      withoutRedis
          .withPropertyValues(STORE + "memory")
          .run(context ->
              assertThat(context.getBean(TaskStore.class)).isInstanceOf(InMemoryTaskStore.class));
    }
  }
}
