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
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.apache.kafka.clients.admin.NewTopic;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.autoconfigure.ClewEngineAutoConfiguration;
import org.jwcarman.clew.autoconfigure.LogCapture;
import org.jwcarman.clew.autoconfigure.events.elsewhere.Elsewhere;
import org.jwcarman.clew.engine.event.EventStore;
import org.jwcarman.clew.engine.event.StoredEvent;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.AutoConfigurationPackages;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.event.ApplicationStartedEvent;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.kafka.config.TopicBuilder;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

/** One event, stored in the broker, with a topic prefix of each test's own. */
@Testcontainers
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewKafkaEventStoreAutoConfigurationIT {

  private static final String NOBODY = "spring.kafka.bootstrap-servers=127.0.0.1:1";

  @Container private static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.4.0");

  private static final String NAME = "elsewhere_happened";

  private final String prefix = "test-" + UUID.randomUUID() + ".";

  private final ApplicationContextRunner serving =
      new ApplicationContextRunner()
          .withConfiguration(
              AutoConfigurations.of(
                  ClewEngineAutoConfiguration.class,
                  ClewEventsAutoConfiguration.class,
                  ClewKafkaEventStoreAutoConfiguration.class,
                  KafkaAutoConfiguration.class))
          .withInitializer(context ->
              AutoConfigurationPackages.register(
                  (BeanDefinitionRegistry) context, Elsewhere.class.getPackageName()))
          .withPropertyValues(
              "clew.tasks.store=memory",
              "clew.events.enabled=true",
              "clew.events.store=kafka",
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
    return store.read(NAME, "kafka:0", null, 10).events().stream().map(StoredEvent::json).toList();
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
        .anyMatch(m -> m.contains("1 event · KafkaEventStore store · poll and push · beta"))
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
