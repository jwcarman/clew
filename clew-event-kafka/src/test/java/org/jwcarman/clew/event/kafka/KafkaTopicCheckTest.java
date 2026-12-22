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
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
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
class KafkaTopicCheckTest {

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

  private static KafkaTopicCheck check(Admin admin, String name) {
    EventDeclaration event =
        new EventDeclaration(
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
    return new KafkaTopicCheck(admin, KafkaFixture.PREFIX, () -> List.of(event));
  }

  private void createTopic(int partitions, String type, String retention) {
    KafkaFixture.createTopic(
        admin,
        topic,
        partitions,
        Map.of("message.timestamp.type", type, "retention.ms", retention));
  }

  private List<String> warnings() {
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
  void a_missing_topic_is_refused_and_not_created() {
    KafkaTopicCheck check = check(admin, name);

    for (int attempt = 0; attempt < 2; attempt++) {
      assertThatThrownBy(check::start)
          .isInstanceOf(IllegalStateException.class)
          .hasMessage(
              "Event '%s': Kafka topic '%s' does not exist; create it with one partition and"
                  + " message.timestamp.type=LogAppendTime",
              name, topic);
    }
    assertThat(check.isRunning()).isFalse();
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
      KafkaTopicCheck check = check(unreachable, name);

      assertThatThrownBy(check::start)
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith(
              "Event '%s': Kafka did not describe topic '%s'; check that Kafka is running",
              name, topic);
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
