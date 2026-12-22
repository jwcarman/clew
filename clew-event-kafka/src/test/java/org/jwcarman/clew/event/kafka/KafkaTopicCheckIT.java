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
package org.jwcarman.clew.event.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.Config;
import org.apache.kafka.clients.admin.ConfigEntry;
import org.apache.kafka.clients.admin.DescribeConfigsOptions;
import org.apache.kafka.clients.admin.DescribeConfigsResult;
import org.apache.kafka.clients.admin.DescribeTopicsOptions;
import org.apache.kafka.clients.admin.DescribeTopicsResult;
import org.apache.kafka.clients.admin.ForwardingAdmin;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.TopicCollection;
import org.apache.kafka.common.config.ConfigResource;
import org.apache.kafka.common.errors.UnknownTopicOrPartitionException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.engine.event.EventDeclaration;
import org.slf4j.LoggerFactory;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

@Testcontainers
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class KafkaTopicCheckIT {

  @Container private static final KafkaContainer KAFKA = KafkaFixture.container();

  private static Admin admin;

  private final String name = "event-" + UUID.randomUUID();
  private final String topic = KafkaFixture.PREFIX + name;

  @BeforeAll
  static void connect() {
    admin = Admin.create(KafkaFixture.settings(KAFKA));
  }

  @AfterAll
  static void disconnect() {
    admin.close();
  }

  private record Payload(String id) {}

  private static KafkaTopicCheck check(Admin admin, String... names) {
    List<EventDeclaration> events = Stream.of(names).map(KafkaTopicCheckIT::event).toList();
    return new KafkaTopicCheck(admin, KafkaFixture.PREFIX, () -> events);
  }

  private static EventDeclaration event(String name) {
    return new EventDeclaration(
        Payload.class,
        name,
        null,
        "An event",
        Void.class,
        Duration.ofHours(1),
        Duration.ofSeconds(30),
        null,
        null,
        null,
        null);
  }

  private void createTopic(int partitions, String type, String retention) {
    KafkaFixture.createTopic(
        admin,
        topic,
        partitions,
        Map.of("message.timestamp.type", type, "retention.ms", retention));
  }

  private List<String> warnings() {
    return warnings(admin);
  }

  private List<String> warnings(Admin admin) {
    Logger logger = (Logger) LoggerFactory.getLogger(KafkaTopicCheck.class);
    ListAppender<ILoggingEvent> logs = new ListAppender<>();
    logs.start();
    logger.addAppender(logs);
    logger.setAdditive(false);
    try {
      check(admin, name).start();
    } finally {
      logger.setAdditive(true);
      logger.detachAppender(logs);
    }
    return logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
  }

  @ParameterizedTest
  @ValueSource(strings = {"3600000", "-1"})
  void a_topic_that_keeps_events_long_enough_passes(String retention) {
    createTopic(1, "LogAppendTime", retention);

    assertThat(warnings()).isEmpty();
  }

  @Test
  void a_missing_topic_is_refused_and_not_created() throws Exception {
    KafkaTopicCheck check = check(admin, name);

    assertThatThrownBy(check::start)
        .isInstanceOf(IllegalStateException.class)
        .hasMessage(missing(name));

    assertThat(check.isRunning()).isFalse();
    assertThat(admin.listTopics().names().get()).doesNotContain(topic);
  }

  private static String missing(String name) {
    return ("Event '%s': Kafka topic '%s' does not exist; create it with one partition and"
            + " message.timestamp.type=LogAppendTime")
        .formatted(name, KafkaFixture.PREFIX + name);
  }

  @Test
  void every_topic_that_cannot_be_used_is_named_at_once() {
    createTopic(1, "CreateTime", "-1");

    assertThatThrownBy(check(admin, name + "-1", name, name + "-2")::start)
        .isInstanceOf(IllegalStateException.class)
        .hasMessage(
            "%s\nEvent '%s': set message.timestamp.type=LogAppendTime on topic '%s'\n%s",
            missing(name + "-1"), name, topic, missing(name + "-2"));
  }

  /** As when a broker is a moment late to know a topic that has just been created. */
  @Test
  void a_topic_that_is_known_a_moment_later_passes() {
    AtomicBoolean asked = new AtomicBoolean();
    try (Admin late =
        new ForwardingAdmin(KafkaFixture.settings(KAFKA)) {
          @Override
          public DescribeTopicsResult describeTopics(
              TopicCollection topics, DescribeTopicsOptions options) {
            DescribeTopicsResult result = super.describeTopics(topics, options);
            if (!asked.getAndSet(true)) {
              assertThatThrownBy(result.allTopicNames()::get)
                  .hasCauseInstanceOf(UnknownTopicOrPartitionException.class);
              createTopic(1, "LogAppendTime", "-1");
            }
            return result;
          }
        }) {
      assertThatCode(check(late, name)::start).doesNotThrowAnyException();
    }
    assertThat(asked).isTrue();
  }

  @Test
  void more_than_one_partition_is_refused() {
    createTopic(3, "LogAppendTime", "-1");

    assertThatThrownBy(check(admin, name)::start)
        .isInstanceOf(IllegalStateException.class)
        .hasMessage(
            "Event '%s': Kafka topic '%s' has 3 partitions; clew 0.4.0 needs exactly one",
            name, topic);
  }

  @Test
  void timestamps_set_by_the_producer_are_refused() {
    createTopic(1, "CreateTime", "-1");

    assertThatThrownBy(check(admin, name)::start)
        .isInstanceOf(IllegalStateException.class)
        .hasMessage(
            "Event '%s': set message.timestamp.type=LogAppendTime on topic '%s'", name, topic);
  }

  @ParameterizedTest
  @ValueSource(strings = {"compact", "compact,delete"})
  void a_compacted_topic_is_refused(String policy) {
    KafkaFixture.createTopic(
        admin,
        topic,
        1,
        Map.of("message.timestamp.type", "LogAppendTime", "cleanup.policy", policy));

    assertThatThrownBy(check(admin, name)::start)
        .isInstanceOf(IllegalStateException.class)
        .hasMessage(
            "Event '%s': set cleanup.policy=delete on topic '%s'; compaction drops an event when"
                + " another with its ID is stored",
            name, topic);
  }

  /** Some brokers that speak Kafka's protocol do not report every setting. */
  @Nested
  class Settings_that_the_broker_does_not_report {

    private Admin reporting(ConfigEntry... entries) {
      createTopic(1, "LogAppendTime", "-1");
      return new ForwardingAdmin(KafkaFixture.settings(KAFKA)) {
        @Override
        public DescribeConfigsResult describeConfigs(
            Collection<ConfigResource> resources, DescribeConfigsOptions options) {
          return new DescribeConfigsResult(
              Map.of(
                  resources.iterator().next(),
                  KafkaFuture.completedFuture(new Config(List.of(entries))))) {};
        }
      };
    }

    @Test
    void the_timestamp_type_is_asked_for() {
      try (Admin silent = reporting()) {
        assertThatThrownBy(check(silent, name)::start)
            .isInstanceOf(IllegalStateException.class)
            .hasMessage(
                "Event '%s': set message.timestamp.type=LogAppendTime on topic '%s'", name, topic);
      }
    }

    @Test
    void nothing_is_said_of_the_others() {
      try (Admin silent =
          reporting(
              new ConfigEntry("message.timestamp.type", "LogAppendTime"),
              new ConfigEntry("retention.ms", null))) {
        assertThat(warnings(silent)).isEmpty();
      }
    }
  }

  @Test
  void a_topic_that_keeps_events_for_less_than_their_retention_is_warned_about() {
    createTopic(1, "LogAppendTime", "60000");

    assertThat(warnings())
        .containsExactly(
            ("Event '%s': topic '%s' keeps PT1M, shorter than the event's retention PT1H; clients"
                    + " will see gaps")
                .formatted(name, topic));
  }

  @ParameterizedTest
  @ValueSource(strings = {"incident opened", "incident/opened", "incident:opened"})
  void an_event_name_that_kafka_does_not_allow_is_refused(String invalid) {
    assertRefusedName(invalid);
  }

  @Test
  void an_event_name_too_long_for_a_topic_is_refused() {
    assertRefusedName("a".repeat(250 - KafkaFixture.PREFIX.length()));
  }

  private static void assertRefusedName(String invalid) {
    assertThatThrownBy(check(admin, invalid)::start)
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith(
            "Event '%s': Kafka does not allow the topic name 'clew.events.%s'; use only",
            invalid, invalid);
  }

  @Test
  void a_broker_that_does_not_answer_fails_startup() {
    Map<String, Object> nobody =
        Map.of(
            CommonClientConfigs.BOOTSTRAP_SERVERS_CONFIG,
            "127.0.0.1:1",
            AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG,
            500,
            AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG,
            1000);
    try (Admin unreachable = Admin.create(nobody)) {
      KafkaTopicCheck check = check(unreachable, name, "not-asked-for");

      assertThatThrownBy(check::start)
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith(
              "Event '%s': Kafka did not describe topic '%s'; check that Kafka is running",
              name, topic)
          .hasMessageNotContaining("not-asked-for");
    }
  }

  @Test
  void without_an_event_kafka_is_not_asked() {
    Admin closed = Admin.create(KafkaFixture.settings(KAFKA));
    closed.close();
    KafkaTopicCheck check = new KafkaTopicCheck(closed, KafkaFixture.PREFIX, List::of);

    assertThatCode(check::start).doesNotThrowAnyException();
    assertThat(check.isRunning()).isTrue();
    check.stop();
    assertThat(check.isRunning()).isFalse();
  }
}
