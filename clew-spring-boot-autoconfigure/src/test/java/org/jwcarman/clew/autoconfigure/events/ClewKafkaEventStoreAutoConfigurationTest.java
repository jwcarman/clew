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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.autoconfigure.ClewEngineAutoConfiguration;
import org.jwcarman.clew.autoconfigure.LogCapture;
import org.jwcarman.clew.autoconfigure.aot.ProbedNames;
import org.jwcarman.clew.autoconfigure.events.elsewhere.Elsewhere;
import org.jwcarman.clew.engine.event.EventStore;
import org.jwcarman.clew.engine.event.InMemoryEventStore;
import org.jwcarman.clew.engine.event.StoredEvent;
import org.jwcarman.clew.event.jdbc.JdbcEventStore;
import org.jwcarman.clew.event.kafka.KafkaEventStore;
import org.jwcarman.clew.event.kafka.KafkaTopicCheck;
import org.jwcarman.clew.event.redis.RedisEventStore;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.AutoConfigurationPackages;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.event.ApplicationStartedEvent;
import org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceInitializationAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

/** Runs with every store module on the classpath, unless a test hides some. */
@Testcontainers
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewKafkaEventStoreAutoConfigurationTest {

  private static final String STORE = "clew.events.store=";
  private static final String NOBODY = "spring.kafka.bootstrap-servers=127.0.0.1:1";

  @Container private static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.4.0");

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
        return Admin.create(
            Map.of(CommonClientConfigs.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()));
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

  /** One event, stored in the broker, with a topic prefix of each test's own. */
  @Nested
  class With_an_event {

    private static final String NAME = "elsewhere_happened";

    private final String prefix = "test-" + UUID.randomUUID() + ".";

    private final ApplicationContextRunner serving =
        withKafka
            .withInitializer(context ->
                AutoConfigurationPackages.register(
                    (BeanDefinitionRegistry) context, Elsewhere.class.getPackageName()))
            .withPropertyValues(
                STORE + "kafka",
                "clew.events.kafka.topic-prefix=" + prefix,
                "spring.kafka.bootstrap-servers=" + KAFKA.getBootstrapServers());

    /** Spring Kafka creates the topic of such a bean before the check runs. */
    private ApplicationContextRunner withTopic(ApplicationContextRunner runner) {
      return runner.withBean(
          NewTopic.class,
          () ->
              TopicBuilder.name(prefix + NAME)
                  .partitions(1)
                  .config("message.timestamp.type", "LogAppendTime")
                  .build());
    }

    private static List<String> stored(EventStore store) {
      return store.read(NAME, "0", null, 10).events().stream().map(StoredEvent::json).toList();
    }

    @Test
    void a_published_event_is_stored_whatever_the_application_does_with_kafka() {
      withTopic(serving)
          .withPropertyValues(
              "spring.kafka.client-id=app",
              "spring.kafka.producer.transaction-id-prefix=app-",
              "spring.kafka.producer.value-serializer="
                  + "org.springframework.kafka.support.serializer.JacksonJsonSerializer",
              "spring.kafka.consumer.group-id=app",
              "spring.kafka.consumer.auto-offset-reset=latest",
              "spring.kafka.consumer.value-deserializer="
                  + "org.springframework.kafka.support.serializer.JacksonJsonDeserializer")
          .run(context -> {
            assertThat(context).hasNotFailed();

            context.publishEvent(new Elsewhere("1"));

            assertThat(stored(context.getBean(EventStore.class))).containsExactly("{\"id\":\"1\"}");
          });
    }

    @Test
    void connection_details_replace_the_properties() {
      KafkaConnectionDetails details = () -> List.of(KAFKA.getBootstrapServers());
      withTopic(serving)
          .withPropertyValues(NOBODY)
          .withBean(KafkaConnectionDetails.class, () -> details)
          .run(context -> {
            assertThat(context).hasNotFailed();

            context.publishEvent(new Elsewhere("1"));

            assertThat(stored(context.getBean(EventStore.class))).hasSize(1);
          });
    }

    @Test
    void a_missing_topic_fails_startup() {
      serving.run(context ->
          assertThat(context)
              .getFailure()
              .rootCause()
              .hasMessageContaining("This server does not host this topic-partition"));
      serving.run(context ->
          assertThat(context.getStartupFailure())
              .hasStackTraceContaining(
                  "Event '%s': Kafka topic '%s' does not exist; create it with one partition and"
                          .formatted(NAME, prefix + NAME)
                      + " message.timestamp.type=LogAppendTime"));
    }

    @Test
    void a_broker_that_does_not_answer_fails_startup() {
      serving
          .withPropertyValues(
              NOBODY,
              "spring.kafka.admin.properties[default.api.timeout.ms]=1000",
              "spring.kafka.admin.properties[request.timeout.ms]=500")
          .run(context ->
              assertThat(context.getStartupFailure())
                  .hasStackTraceContaining(
                      "Event '%s': Kafka did not describe topic '%s'"
                          .formatted(NAME, prefix + NAME)));
    }

    @Test
    void the_banner_names_the_store_and_a_per_process_key_is_warned_about() {
      List<ILoggingEvent> logs =
          LogCapture.capture(
              "org.jwcarman.clew.autoconfigure",
              Level.INFO,
              () ->
                  withTopic(serving)
                      .run(context -> {
                        assertThat(context).hasNotFailed();
                        context.publishEvent(
                            new ApplicationStartedEvent(
                                new SpringApplication(),
                                new String[0],
                                context.getSourceApplicationContext(),
                                Duration.ZERO));
                      }));

      assertThat(logs)
          .extracting(ILoggingEvent::getFormattedMessage)
          .anyMatch(m -> m.contains("1 events · KafkaEventStore store · beta"))
          .anyMatch(m -> m.startsWith("Event cursors are sealed with a per-process key"));
    }

    @Test
    void the_clients_are_closed_with_the_context() {
      withTopic(serving)
          .run(context -> {
            EventStore store = context.getBean(EventStore.class);
            context.publishEvent(new Elsewhere("1"));
            assertThat(stored(store)).hasSize(1);

            context.close();

            assertThatThrownBy(() -> store.head(NAME))
                .hasStackTraceContaining("AdminClient is closing");
            assertThat(Thread.getAllStackTraces().keySet())
                .extracting(Thread::getName)
                .noneMatch(name -> name.startsWith("kafka-producer-network-thread"));
          });
    }
  }
}
