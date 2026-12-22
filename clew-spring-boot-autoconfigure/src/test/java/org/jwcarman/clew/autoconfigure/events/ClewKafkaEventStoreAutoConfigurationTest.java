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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.common.errors.TimeoutException;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.autoconfigure.ClewEngineAutoConfiguration;
import org.jwcarman.clew.autoconfigure.aot.ProbedNames;
import org.jwcarman.clew.engine.event.EventStore;
import org.jwcarman.clew.engine.event.InMemoryEventStore;
import org.jwcarman.clew.engine.event.NewEvent;
import org.jwcarman.clew.event.jdbc.JdbcEventStore;
import org.jwcarman.clew.event.kafka.KafkaEventStore;
import org.jwcarman.clew.event.kafka.KafkaTopicCheck;
import org.jwcarman.clew.event.redis.RedisEventStore;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceInitializationAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;

/**
 * Runs with every store module on the classpath, unless a test hides some, and without a broker.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewKafkaEventStoreAutoConfigurationTest {

  private static final String STORE = "clew.events.store=";
  private static final String NOBODY = "spring.kafka.bootstrap-servers=127.0.0.1:1";

  /** Every store's auto-configuration, and no event, so that no store is contacted. */
  private final ApplicationContextRunner withoutKafka =
      new ApplicationContextRunner()
          .withPropertyValues("clew.tasks.store=memory", "clew.events.enabled=true", NOBODY)
          .withConfiguration(
              AutoConfigurations.of(
                  ClewEngineAutoConfiguration.class,
                  ClewEventsAutoConfiguration.class,
                  ClewJdbcEventStoreAutoConfiguration.class,
                  ClewRedisEventStoreAutoConfiguration.class,
                  ClewKafkaEventStoreAutoConfiguration.class));

  private final ApplicationContextRunner withKafka =
      withoutKafka.withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class));

  @Nested
  class Selection {

    private static final FilteredClassLoader KAFKA_ALONE =
        new FilteredClassLoader(RedisEventStore.class, JdbcEventStore.class);

    @Test
    void kafka_is_used_when_its_module_is_the_only_one() {
      withKafka
          .withClassLoader(KAFKA_ALONE)
          .run(context -> assertThat(context).hasNotFailed().hasSingleBean(KafkaEventStore.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"kafka", "KAFKA"})
    void kafka_can_be_named_beside_the_others(String named) {
      withKafka
          .withPropertyValues(STORE + named)
          .run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(EventStore.class);
            assertThat(context.getBean(EventStore.class)).isInstanceOf(KafkaEventStore.class);
          });
    }

    @Test
    void redis_is_used_before_kafka() {
      withKafka
          .withConfiguration(AutoConfigurations.of(DataRedisAutoConfiguration.class))
          .run(context ->
              assertThat(context)
                  .hasNotFailed()
                  .hasSingleBean(RedisEventStore.class)
                  .doesNotHaveBean(KafkaEventStore.class)
                  .doesNotHaveBean(KafkaTopicCheck.class)
                  .doesNotHaveBean(Admin.class));
    }

    @Test
    void jdbc_is_used_before_kafka() {
      withKafka
          .withClassLoader(new FilteredClassLoader(RedisEventStore.class))
          .withConfiguration(
              AutoConfigurations.of(
                  DataSourceAutoConfiguration.class,
                  DataSourceTransactionManagerAutoConfiguration.class,
                  DataSourceInitializationAutoConfiguration.class))
          .withPropertyValues(
              "spring.sql.init.schema-locations="
                  + "classpath:org/jwcarman/clew/event/jdbc/schema-h2.sql")
          .run(context ->
              assertThat(context)
                  .hasNotFailed()
                  .hasSingleBean(JdbcEventStore.class)
                  .doesNotHaveBean(KafkaEventStore.class));
    }

    @Test
    void memory_can_be_named() {
      withKafka
          .withPropertyValues(STORE + "memory")
          .run(context ->
              assertThat(context.getBean(EventStore.class)).isInstanceOf(InMemoryEventStore.class));
    }

    @Test
    void an_application_store_replaces_it_and_its_topic_check() {
      withKafka
          .withClassLoader(KAFKA_ALONE)
          .withBean("own", EventStore.class, () -> new InMemoryEventStore(Clock.systemUTC(), 1))
          .run(context ->
              assertThat(context)
                  .hasNotFailed()
                  .hasSingleBean(EventStore.class)
                  .doesNotHaveBean(KafkaTopicCheck.class));
    }

    @Test
    void naming_it_without_the_module_fails_startup() {
      withKafka
          .withClassLoader(new FilteredClassLoader(KafkaEventStore.class))
          .withPropertyValues(STORE + "kafka")
          .run(context ->
              assertThat(context)
                  .getFailure()
                  .rootCause()
                  .hasMessageStartingWith(
                      "clew.events.store is kafka, but no clew-event-kafka store is configured"));
    }

    @Test
    void without_boots_kafka_configuration_startup_fails_naming_what_is_missing() {
      withoutKafka
          .withPropertyValues(STORE + "kafka")
          .run(context ->
              assertThat(context)
                  .getFailure()
                  .rootCause()
                  .isInstanceOf(NoSuchBeanDefinitionException.class)
                  .hasMessageContaining(KafkaProperties.class.getName()));
    }

    @Test
    void with_events_off_there_is_no_store() {
      withKafka
          .withPropertyValues("clew.events.enabled=false")
          .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(EventStore.class));
    }

    @Test
    void the_store_class_the_condition_probes_is_a_native_hint() {
      assertThat(ProbedNames.all()).contains(ClewEventStores.KAFKA_STORE_CLASS);
      assertThat(ClewEventStores.KAFKA_STORE_CLASS).isEqualTo(KafkaEventStore.class.getName());
    }
  }

  @Nested
  class Beans_of_the_application {

    /** Injects the application's admin client by its type alone. */
    @Configuration(proxyBeanMethods = false)
    static class Application {

      @Bean
      Admin applicationAdmin() {
        return Admin.create(Map.of(CommonClientConfigs.BOOTSTRAP_SERVERS_CONFIG, "127.0.0.1:1"));
      }

      @Bean
      Supplier<Admin> injected(Admin admin) {
        return () -> admin;
      }
    }

    @Test
    void they_stay_and_none_is_ambiguous() {
      withKafka
          .withPropertyValues(STORE + "kafka")
          .withUserConfiguration(Application.class)
          .run(context -> {
            assertThat(context)
                .hasNotFailed()
                .hasSingleBean(KafkaEventStore.class)
                .hasSingleBean(KafkaTemplate.class)
                .hasSingleBean(ProducerFactory.class)
                .hasSingleBean(ConsumerFactory.class)
                .hasSingleBean(KafkaAdmin.class);
            assertThat(context.getBean("injected", Supplier.class).get())
                .isSameAs(context.getBean("applicationAdmin"));
          });
    }
  }

  /** Kafka would refuse the producer if the store's own delivery timeout stood beside this one. */
  @Test
  void the_applications_limits_reach_the_producer() {
    List<NewEvent> events = List.of(new NewEvent("name", "id", Instant.EPOCH, "{}"));
    withKafka
        .withPropertyValues(
            STORE + "kafka",
            "spring.kafka.properties[request.timeout.ms]=30000",
            "spring.kafka.producer.properties[max.block.ms]=200")
        .run(context -> {
          EventStore store = context.getBean(EventStore.class);

          assertThatThrownBy(() -> store.append(events))
              .isInstanceOf(TimeoutException.class)
              .hasMessageContaining("after 200 ms");
        });
  }
}
