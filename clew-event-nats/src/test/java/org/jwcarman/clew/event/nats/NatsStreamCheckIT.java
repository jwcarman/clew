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
package org.jwcarman.clew.event.nats;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.nats.client.Connection;
import io.nats.client.JetStreamOptions;
import io.nats.client.api.RetentionPolicy;
import io.nats.client.api.StreamConfiguration;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.engine.event.EventDeclaration;
import org.slf4j.LoggerFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class NatsStreamCheckIT {

  @Container private static final GenericContainer<?> NATS = NatsFixture.container("2.15.4");

  private final String name = "event-" + UUID.randomUUID();
  private final String subject = NatsFixture.PREFIX + name;
  private final String stream = NatsFixture.streamName(name);
  private Connection connection;

  @BeforeEach
  void connect() throws IOException, InterruptedException {
    connection = NatsFixture.connect(NATS);
  }

  @AfterEach
  void disconnect() throws InterruptedException {
    connection.close();
  }

  private record Payload(String id) {}

  private static NatsStreamCheck check(Connection connection, String... names) {
    List<EventDeclaration> events = Stream.of(names).map(NatsStreamCheckIT::event).toList();
    return new NatsStreamCheck(
        connection, JetStreamOptions.defaultOptions(), NatsFixture.PREFIX, () -> events);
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

  private void create(StreamConfiguration.Builder stream) {
    NatsFixture.create(connection, stream.build());
  }

  private void assertRefused(String message, Object... values) {
    assertThatThrownBy(check(connection, name)::start)
        .isInstanceOf(IllegalStateException.class)
        .hasMessage(message, values);
  }

  private List<String> warnings() {
    Logger logger = (Logger) LoggerFactory.getLogger(NatsStreamCheck.class);
    ListAppender<ILoggingEvent> logs = new ListAppender<>();
    logs.start();
    logger.addAppender(logs);
    logger.setAdditive(false);
    try {
      check(connection, name).start();
    } finally {
      logger.setAdditive(true);
      logger.detachAppender(logs);
    }
    return logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
  }

  @ParameterizedTest
  @ValueSource(strings = {"PT0S", "PT1H", "PT2H"})
  void a_stream_that_keeps_events_long_enough_passes(Duration maxAge) {
    create(NatsFixture.stream(name).maxAge(maxAge));

    assertThat(warnings()).isEmpty();
  }

  @Test
  void a_stream_that_keeps_events_for_less_than_their_retention_is_warned_about() {
    create(NatsFixture.stream(name).maxAge(Duration.ofMinutes(1)));

    assertThat(warnings())
        .containsExactly(
            ("Event '%s': NATS stream '%s' keeps PT1M, shorter than the event's retention PT1H;"
                    + " clients will see gaps")
                .formatted(name, stream));
  }

  private static String missing(String name) {
    return ("Event '%s': no NATS stream has the subject 'clew.events.%s'; create one with that"
            + " subject alone and allow_direct")
        .formatted(name, name);
  }

  @Test
  void the_check_comes_before_anything_that_may_use_the_events() {
    assertThat(check(connection, name).getPhase()).isEqualTo(Integer.MIN_VALUE);
  }

  @Test
  void a_missing_stream_is_refused_and_not_created() throws Exception {
    NatsStreamCheck check = check(connection, name);

    assertThatThrownBy(check::start)
        .isInstanceOf(IllegalStateException.class)
        .hasMessage(missing(name));

    assertThat(check.isRunning()).isFalse();
    assertThat(connection.jetStreamManagement().getStreamNames(subject)).isEmpty();
  }

  @Test
  void every_stream_that_cannot_be_used_is_named_at_once() {
    create(NatsFixture.stream(name).allowDirect(false));

    assertThatThrownBy(check(connection, name + "-1", name, name + "-2")::start)
        .isInstanceOf(IllegalStateException.class)
        .hasMessage(
            "%s\nEvent '%s': NATS stream '%s' cannot be read in batches; set allow_direct on it\n%s",
            missing(name + "-1"), name, stream, missing(name + "-2"));
  }

  @Test
  void a_stream_with_other_subjects_is_refused() {
    create(NatsFixture.stream(name).subjects(subject, subject + ".more"));

    assertRefused(
        "Event '%s': NATS stream '%s' has the subjects [%s, %s.more]; clew needs one with '%s'"
            + " alone",
        name, stream, subject, subject, subject);
  }

  @Test
  void a_stream_with_a_wildcard_is_refused() {
    create(NatsFixture.stream(name + ".x").subjects(subject + ".*"));

    assertThatThrownBy(check(connection, name + ".x")::start)
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("has the subjects [%s.*]; clew needs one", subject);
  }

  @Test
  void a_stream_that_drops_what_was_read_is_refused() {
    create(NatsFixture.stream(name).retentionPolicy(RetentionPolicy.WorkQueue));

    assertRefused(
        "Event '%s': NATS stream '%s' drops events that consumers have read; set its retention to"
            + " limits",
        name, stream);
  }

  @Test
  void a_stream_that_cannot_be_purged_is_refused() {
    create(NatsFixture.stream(name).denyPurge(true));

    assertRefused(
        "Event '%s': NATS stream '%s' has deny_purge, but clew has to remove its old events; create"
            + " it without",
        name, stream);
  }

  @ParameterizedTest
  @ValueSource(strings = {"incident opened", "incident.*", "incident.>", "incident..opened", "x."})
  void an_event_name_that_is_no_subject_is_refused(String invalid) {
    assertThatThrownBy(check(connection, invalid)::start)
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith(
            "Event '%s': 'clew.events.%s' is not a NATS subject;", invalid, invalid);
  }

  @Test
  void a_server_that_reads_no_batches_is_refused() throws Exception {
    try (GenericContainer<?> old = NatsFixture.container("2.10.29")) {
      old.start();
      Connection outdated = NatsFixture.connect(old);
      try {
        assertThatThrownBy(check(outdated, name)::start)
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("NATS 2.10.29 is too old to keep events; clew needs 2.11.0 or later");
      } finally {
        outdated.close();
      }
    }
  }

  @Test
  void a_server_without_jetstream_fails_startup() throws Exception {
    try (GenericContainer<?> plain = NatsFixture.container("2.15.4").withCommand("-p", "4222")) {
      plain.start();
      Connection without = NatsFixture.connect(plain);
      try {
        assertThatThrownBy(check(without, name, "not-asked-for")::start)
            .isInstanceOf(IllegalStateException.class)
            .hasMessageStartingWith(
                "Event '%s': NATS did not describe its stream; check that NATS is running, with"
                    + " JetStream",
                name)
            .hasMessageNotContaining("not-asked-for");
      } finally {
        without.close();
      }
    }
  }

  @Test
  void without_an_event_nats_is_not_asked() throws Exception {
    connection.close();
    NatsStreamCheck check = check(connection);

    assertThatCode(check::start).doesNotThrowAnyException();
    assertThat(check.isRunning()).isTrue();
    check.stop();
    assertThat(check.isRunning()).isFalse();
  }
}
