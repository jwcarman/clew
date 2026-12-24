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
import io.nats.client.Connection;
import io.nats.client.JetStreamOptions;
import io.nats.client.Nats;
import io.nats.client.api.StreamConfiguration;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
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
import org.jwcarman.clew.event.nats.NatsEventStore;
import org.jwcarman.clew.event.nats.NatsStreamCheck;
import org.jwcarman.clew.event.redis.RedisEventStore;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.AutoConfigurationPackages;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.event.ApplicationStartedEvent;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** One event, stored in NATS, with a subject prefix of each test's own. */
@Testcontainers
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewNatsEventStoreAutoConfigurationIT {

  private static final String STORE = "clew.events.store=";
  private static final String NAME = "elsewhere_happened";

  @Container
  private static final GenericContainer<?> NATS =
      new GenericContainer<>("nats:2.15.4").withCommand("-js").withExposedPorts(4222);

  private final String prefix = "test-" + UUID.randomUUID() + ".";
  private Connection connection;

  private final ApplicationContextRunner withoutConnection =
      new ApplicationContextRunner()
          .withConfiguration(
              AutoConfigurations.of(
                  ClewEngineAutoConfiguration.class,
                  ClewEventsAutoConfiguration.class,
                  ClewJdbcEventStoreAutoConfiguration.class,
                  ClewRedisEventStoreAutoConfiguration.class,
                  ClewKafkaEventStoreAutoConfiguration.class,
                  ClewNatsEventStoreAutoConfiguration.class))
          .withInitializer(context ->
              AutoConfigurationPackages.register(
                  (BeanDefinitionRegistry) context, Elsewhere.class.getPackageName()))
          .withPropertyValues(
              "clew.tasks.store=memory",
              "clew.events.enabled=true",
              "clew.events.nats.subject-prefix=" + prefix);

  private ApplicationContextRunner serving;

  @BeforeEach
  void connect() throws Exception {
    connection = Nats.connect("nats://" + NATS.getHost() + ":" + NATS.getMappedPort(4222));
    serving =
        withoutConnection.withBean(
            Connection.class, () -> connection, bean -> bean.setDestroyMethodName(""));
  }

  @AfterEach
  void disconnect() throws InterruptedException {
    connection.close();
  }

  private void createStream() throws Exception {
    connection
        .jetStreamManagement()
        .addStream(
            StreamConfiguration.builder()
                .name(prefix.replace('.', '-') + NAME)
                .subjects(prefix + NAME)
                .allowDirect(true)
                .build());
  }

  private static List<String> stored(EventStore store) {
    return store.read(NAME, "nats:0", null, 10).events().stream().map(StoredEvent::json).toList();
  }

  @Test
  void it_is_used_and_stores_a_published_event_when_its_module_is_the_only_one() throws Exception {
    createStream();
    serving
        .withClassLoader(
            new FilteredClassLoader(
                RedisEventStore.class, JdbcEventStore.class, KafkaEventStore.class))
        .run(context -> {
          assertThat(context).hasNotFailed().hasSingleBean(NatsEventStore.class);

          context.publishEvent(new Elsewhere("1"));

          assertThat(stored(context.getBean(EventStore.class))).containsExactly("{\"id\":\"1\"}");
        });
  }

  @ParameterizedTest
  @ValueSource(strings = {"nats", "NATS"})
  void it_can_be_named_beside_the_others(String named) throws Exception {
    createStream();
    serving
        .withPropertyValues(STORE + named)
        .run(context -> {
          assertThat(context).hasNotFailed().hasSingleBean(EventStore.class);
          assertThat(context.getBean(EventStore.class)).isInstanceOf(NatsEventStore.class);
        });
  }

  @Test
  void kafka_is_used_before_it() {
    serving
        .withClassLoader(new FilteredClassLoader(RedisEventStore.class, JdbcEventStore.class))
        .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class))
        .withInitializer(context ->
            context.addBeanFactoryPostProcessor(beans ->
                assertThat(beans.getBeanNamesForType(EventStore.class, true, false))
                    .singleElement()
                    .extracting(beans::getType)
                    .isEqualTo(KafkaEventStore.class)))
        .withPropertyValues(
            "spring.kafka.bootstrap-servers=127.0.0.1:1",
            "spring.kafka.admin.properties[default.api.timeout.ms]=1000",
            "spring.kafka.admin.properties[request.timeout.ms]=500")
        .run(context ->
            assertThat(context.getStartupFailure())
                .hasStackTraceContaining("Kafka did not describe topic"));
  }

  @Test
  void an_application_store_replaces_it_and_its_stream_check() {
    serving
        .withPropertyValues(STORE + "nats")
        .withBean("own", EventStore.class, () -> new InMemoryEventStore(Clock.systemUTC(), 1))
        .run(context ->
            assertThat(context)
                .hasNotFailed()
                .hasSingleBean(EventStore.class)
                .doesNotHaveBean(NatsStreamCheck.class));
  }

  @Test
  void naming_it_without_the_module_fails_startup() {
    serving
        .withClassLoader(new FilteredClassLoader(NatsEventStore.class))
        .withPropertyValues(STORE + "nats")
        .run(context ->
            assertThat(context)
                .getFailure()
                .rootCause()
                .hasMessageStartingWith(
                    "clew.events.store is nats, but no clew-event-nats store is configured"));
  }

  @Test
  void without_a_connection_startup_fails_naming_what_is_missing() {
    withoutConnection
        .withPropertyValues(STORE + "nats")
        .run(context ->
            assertThat(context)
                .getFailure()
                .rootCause()
                .isInstanceOf(NoSuchBeanDefinitionException.class)
                .hasMessageContaining(Connection.class.getName()));
  }

  @Test
  void a_missing_stream_fails_startup() {
    serving
        .withPropertyValues(STORE + "nats")
        .run(context ->
            assertThat(context.getStartupFailure())
                .hasStackTraceContaining(
                    "Event '%s': no NATS stream has the subject '%s'"
                        .formatted(NAME, prefix + NAME)));
  }

  /** Nothing answers under this prefix, so the options have reached the store's calls. */
  @Test
  void the_applications_options_are_used() throws Exception {
    createStream();
    serving
        .withPropertyValues(STORE + "nats")
        .withBean(
            JetStreamOptions.class, () -> JetStreamOptions.builder().prefix("nowhere").build())
        .run(context ->
            assertThat(context.getStartupFailure())
                .hasStackTraceContaining("NATS did not describe its stream"));
  }

  @Test
  void the_banner_names_the_store_and_a_per_process_key_is_warned_about() throws Exception {
    createStream();
    List<ILoggingEvent> logs =
        LogCapture.capture(
            "org.jwcarman.clew.autoconfigure",
            Level.INFO,
            () ->
                serving
                    .withPropertyValues(STORE + "nats")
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
        .anyMatch(m -> m.contains("1 event · NatsEventStore store · poll and push · beta"))
        .anyMatch(m -> m.startsWith("Event cursors are sealed with a per-process key"));
  }

  @Test
  void the_store_class_the_condition_probes_is_a_native_hint() {
    assertThat(ProbedNames.all()).contains(ClewEventStores.NATS_STORE_CLASS);
    assertThat(NatsEventStore.class.getName()).isEqualTo(ClewEventStores.NATS_STORE_CLASS);
  }
}
