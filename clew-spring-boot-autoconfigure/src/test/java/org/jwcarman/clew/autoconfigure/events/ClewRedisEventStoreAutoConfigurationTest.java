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
package org.jwcarman.clew.autoconfigure.events;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import java.time.Clock;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.autoconfigure.ClewEngineAutoConfiguration;
import org.jwcarman.clew.autoconfigure.LogCapture;
import org.jwcarman.clew.autoconfigure.aot.ProbedNames;
import org.jwcarman.clew.autoconfigure.events.published.Published;
import org.jwcarman.clew.engine.event.EventStore;
import org.jwcarman.clew.engine.event.InMemoryEventStore;
import org.jwcarman.clew.event.jdbc.JdbcEventStore;
import org.jwcarman.clew.event.redis.RedisEventStore;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurationPackages;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceInitializationAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/** Runs with both store modules on the classpath. */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewRedisEventStoreAutoConfigurationTest {

  private static final String STORE = "clew.events.store=";

  private final ApplicationContextRunner withoutRedis =
      new ApplicationContextRunner()
          .withPropertyValues("clew.tasks.store=memory", "clew.events.enabled=true")
          .withConfiguration(
              AutoConfigurations.of(
                  ClewEngineAutoConfiguration.class,
                  ClewEventsAutoConfiguration.class,
                  ClewJdbcEventStoreAutoConfiguration.class,
                  ClewRedisEventStoreAutoConfiguration.class))
          .withInitializer(context ->
              AutoConfigurationPackages.register(
                  (BeanDefinitionRegistry) context, Published.class.getPackageName()));

  /** Redis is configured but never contacted: a connection is made only when the store is used. */
  private final ApplicationContextRunner withRedis =
      withoutRedis
          .withConfiguration(AutoConfigurations.of(DataRedisAutoConfiguration.class))
          .withPropertyValues("spring.data.redis.host=127.0.0.1");

  private record ChannelsUser(RedisMessageListenerContainer channels) {}

  /** Asks for a listener container by its type alone, and makes one if there is none. */
  @AutoConfiguration(after = ClewRedisEventStoreAutoConfiguration.class)
  static class OtherChannels {

    @Bean
    @ConditionalOnMissingBean
    RedisMessageListenerContainer otherChannels(RedisConnectionFactory connectionFactory) {
      RedisMessageListenerContainer channels = new RedisMessageListenerContainer();
      channels.setConnectionFactory(connectionFactory);
      return channels;
    }

    @Bean
    ChannelsUser channelsUser(RedisMessageListenerContainer channels) {
      return new ChannelsUser(channels);
    }
  }

  @Nested
  class Selection {

    @ParameterizedTest
    @ValueSource(strings = {"clew.unset=", STORE + "redis", STORE + "REDIS"})
    void redis_is_used_unless_another_store_is_named(String property) {
      withRedis
          .withPropertyValues(property)
          .run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(EventStore.class);
            assertThat(context.getBean(EventStore.class)).isInstanceOf(RedisEventStore.class);
          });
    }

    @Test
    void jdbc_can_be_named_beside_it() {
      withRedis
          .withConfiguration(
              AutoConfigurations.of(
                  DataSourceAutoConfiguration.class,
                  DataSourceTransactionManagerAutoConfiguration.class,
                  DataSourceInitializationAutoConfiguration.class))
          .withPropertyValues(
              STORE + "jdbc",
              "spring.sql.init.schema-locations="
                  + "classpath:org/jwcarman/clew/event/jdbc/schema-h2.sql")
          .run(context ->
              assertThat(context.getBean(EventStore.class)).isInstanceOf(JdbcEventStore.class));
    }

    @Test
    void memory_can_be_named() {
      withoutRedis
          .withPropertyValues(STORE + "memory")
          .run(context ->
              assertThat(context.getBean(EventStore.class)).isInstanceOf(InMemoryEventStore.class));
    }

    @Test
    void an_application_store_replaces_it() {
      withoutRedis
          .withBean("own", EventStore.class, () -> new InMemoryEventStore(Clock.systemUTC(), 1))
          .run(context ->
              assertThat(context.getBean(EventStore.class)).isInstanceOf(InMemoryEventStore.class));
    }

    @Test
    void naming_it_without_the_module_fails_startup() {
      withRedis
          .withClassLoader(new FilteredClassLoader(RedisEventStore.class))
          .withPropertyValues(STORE + "redis")
          .run(context ->
              assertThat(context)
                  .getFailure()
                  .rootCause()
                  .hasMessageStartingWith(
                      "clew.events.store is redis, but no clew-event-redis store is configured"));
    }

    @Test
    void with_events_off_nothing_looks_for_redis() {
      withoutRedis
          .withPropertyValues("clew.events.enabled=false")
          .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(EventStore.class));
    }

    @Test
    void the_store_class_the_condition_probes_is_a_native_hint() {
      assertThat(ProbedNames.all()).contains(ClewEventStores.REDIS_STORE_CLASS);
      assertThat(RedisEventStore.class.getName()).isEqualTo(ClewEventStores.REDIS_STORE_CLASS);
    }
  }

  @Nested
  class What_it_needs {

    @Test
    void without_a_connection_factory_startup_fails_naming_it() {
      withoutRedis.run(context ->
          assertThat(context)
              .getFailure()
              .rootCause()
              .isInstanceOf(NoSuchBeanDefinitionException.class)
              .hasMessageContaining(RedisConnectionFactory.class.getName()));
    }

    @Test
    void its_channels_do_not_keep_another_configuration_from_making_some() {
      withoutRedis
          .withBean(LettuceConnectionFactory.class)
          .withConfiguration(AutoConfigurations.of(OtherChannels.class))
          .run(context -> assertUsed(context, "otherChannels"));
    }

    @Test
    void its_channels_are_not_taken_for_those_of_spring_boot() {
      withRedis
          .withConfiguration(AutoConfigurations.of(OtherChannels.class))
          .run(context -> assertUsed(context, "redisMessageListenerContainer"));
    }

    private void assertUsed(AssertableApplicationContext context, String channels) {
      assertThat(context).hasNotFailed().hasBean("clewEventChannels").hasBean(channels);
      assertThat(context.getBean(ChannelsUser.class).channels())
          .isSameAs(context.getBean(channels));
    }

    @Test
    void its_channels_are_not_made_for_an_application_store() {
      withRedis
          .withBean("own", EventStore.class, () -> new InMemoryEventStore(Clock.systemUTC(), 1))
          .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean("clewEventChannels"));
    }

    @Test
    void the_key_prefix_binds_from_the_property() {
      withRedis
          .withPropertyValues("clew.events.redis.key-prefix=mine:")
          .run(context ->
              assertThat(context.getBean(ClewRedisEventStoreProperties.class).keyPrefix())
                  .isEqualTo("mine:"));
    }

    @Test
    void a_per_process_key_is_warned_about() {
      assertThat(
              LogCapture.capture(
                  ClewEventsAutoConfiguration.class,
                  Level.WARN,
                  () -> withRedis.run(context -> assertThat(context).hasNotFailed())))
          .extracting(ILoggingEvent::getFormattedMessage)
          .singleElement()
          .asString()
          .startsWith("Event cursors are sealed with a per-process key");
    }
  }
}
