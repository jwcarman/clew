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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.nats.client.Connection;
import io.nats.client.Dispatcher;
import io.nats.client.JetStreamApiException;
import io.nats.client.JetStreamManagement;
import io.nats.client.JetStreamOptions;
import io.nats.client.Message;
import io.nats.client.impl.Headers;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.engine.event.EventRead;
import org.jwcarman.clew.engine.event.NewEvent;
import org.jwcarman.clew.engine.event.StoredEvent;
import org.slf4j.LoggerFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** What the contract does not say: stale answers, messages that are not events, and failures. */
@Testcontainers
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class NatsEventStoreIT {

  /** The oldest version the store works with. */
  @Container private static final GenericContainer<?> NATS = NatsFixture.container("2.11.0");

  private final String name = "event-" + UUID.randomUUID();
  private final String stream = NatsFixture.streamName(name);
  private Connection connection;
  private JetStreamManagement management;
  private NatsEventStore store;

  @BeforeEach
  void connect() throws IOException, InterruptedException {
    connection = NatsFixture.connect(NATS);
    management = connection.jetStreamManagement();
    store = store(JetStreamOptions.defaultOptions());
    NatsFixture.create(connection, NatsFixture.stream(name).build());
  }

  @AfterEach
  void disconnect() throws InterruptedException {
    connection.close();
  }

  private NatsEventStore store(JetStreamOptions options) {
    return new NatsEventStore(connection, options, NatsFixture.PREFIX);
  }

  private void append(String... ids) {
    store.append(
        Stream.of(ids)
            .map(id -> new NewEvent(name, id, Instant.EPOCH, "{\"secret\":\"" + id + "\"}"))
            .toList());
  }

  private static List<String> ids(EventRead read) {
    return read.events().stream().map(StoredEvent::eventId).toList();
  }

  private static List<String> warnings(Runnable task) {
    Logger logger = (Logger) LoggerFactory.getLogger(NatsEventStore.class);
    ListAppender<ILoggingEvent> logs = new ListAppender<>();
    logs.start();
    logger.addAppender(logs);
    logger.setAdditive(false);
    try {
      task.run();
    } finally {
      logger.setAdditive(true);
      logger.detachAppender(logs);
    }
    return logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
  }

  /**
   * A server whose copy is not the leader's answers the reads in batches. The store is told to
   * reach JetStream under a prefix of its own, where this stands in for that server and passes
   * everything else on.
   */
  @Nested
  class A_server_with_another_copy {

    private static final String API = "$JS.API.";

    private NatsEventStore reader(Consumer<Message> batches) {
      return reader(batches, this::pass);
    }

    /** Passes a request on to the server, which answers the store. */
    private void pass(Message request) {
      String subject = request.getSubject();
      connection.publish(
          API + subject.substring(subject.indexOf('.') + 1),
          request.getReplyTo(),
          request.getData());
    }

    private NatsEventStore reader(Consumer<Message> batches, Consumer<Message> leader) {
      String prefix = "other-" + UUID.randomUUID();
      Dispatcher proxy =
          connection.createDispatcher(request -> {
            String call = request.getSubject().substring(prefix.length() + 1);
            if (call.startsWith("DIRECT.GET.")) {
              batches.accept(request);
            } else if (call.startsWith("STREAM.MSG.GET.")) {
              leader.accept(request);
            } else {
              pass(request);
            }
          });
      proxy.subscribe(prefix + ".>");
      return store(JetStreamOptions.builder().prefix(prefix).build());
    }

    private void send(Message request, String id, long sequence) {
      connection.publish(
          request.getReplyTo(),
          new Headers()
              .add("Nats-Sequence", Long.toString(sequence))
              .add("Nats-Time-Stamp", Instant.now().toString()),
          ("{\"id\":\"" + id + "\",\"occurredAt\":\"1970-01-01T00:00:00Z\",\"data\":{}}")
              .getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Ends a batch as a server does, which only a server can do with a status: by a bad request.
     */
    private void end(Message request) {
      connection.publish(
          API + "DIRECT.GET." + stream,
          request.getReplyTo(),
          "{\"seq\":999999,\"batch\":1,\"next_by_subj\":\">\"}".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void that_has_none_of_the_new_events_hides_none() {
      append("a", "b", "c");

      EventRead read = reader(this::end).read(name, "nats:0", null, 10);

      assertThat(ids(read)).containsExactly("a", "b", "c");
      assertThat(read.truncated()).isFalse();
      assertThat(read.endOfLog()).isTrue();
    }

    @Test
    void that_has_only_the_first_events_hides_none() {
      append("a", "b", "c");

      EventRead read =
          reader(
                  request -> {
                    if (new String(request.getData(), StandardCharsets.UTF_8)
                        .contains("\"seq\":1,")) {
                      send(request, "a", 1);
                    }
                    end(request);
                  })
              .read(name, "nats:0", null, 10);

      assertThat(ids(read)).containsExactly("a", "b", "c");
      assertThat(read.truncated()).isFalse();
    }

    @Test
    void whose_answer_loses_a_message_on_the_way_hides_none() {
      append("a", "b", "c");

      EventRead read =
          reader(
                  request -> {
                    send(request, "a", 1);
                    send(request, "c", 3);
                    end(request);
                  })
              .read(name, "nats:0", null, 10);

      assertThat(ids(read)).containsExactly("a", "b", "c");
      assertThat(read.truncated()).isFalse();
    }

    @Test
    void that_does_not_answer_fails_the_read() {
      append("a");
      NatsEventStore reader = reader(_ -> {});

      assertThatThrownBy(() -> reader.read(name, "nats:0", null, 10))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("Event '%s': NATS failed: no answer within PT2S", name);
    }

    /** Has the server answer with a status, as it does to a request that it cannot read. */
    private void refuse(Message request) {
      connection.publish(
          API + "DIRECT.GET." + stream,
          request.getReplyTo(),
          "{}".getBytes(StandardCharsets.UTF_8));
    }

    private void assertReadFails(NatsEventStore reader, String reason) {
      assertThatThrownBy(() -> reader.read(name, "nats:0", null, 10))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("Event '%s': NATS failed: %s", name, reason);
    }

    @Test
    void that_refuses_the_batch_fails_the_read() {
      append("a");

      assertReadFails(reader(this::refuse), "408");
    }

    @Test
    void whose_leader_does_not_answer_fails_the_read() {
      append("a");

      assertReadFails(reader(this::end, _ -> {}), "no answer within PT2S");
    }

    @Test
    void whose_leader_refuses_fails_the_read() {
      append("a");

      assertReadFails(reader(this::end, this::refuse), "408");
    }

    @Test
    void whose_leader_has_lost_the_stream_fails_the_read() {
      append("a");

      assertReadFails(
          reader(
              this::end,
              request ->
                  connection.publish(
                      API + "STREAM.MSG.GET.gone", request.getReplyTo(), request.getData())),
          "stream not found");
    }

    @Test
    void does_not_keep_an_interrupted_reader_waiting() {
      append("a");
      Thread reading = Thread.currentThread();
      NatsEventStore reader = reader(_ -> reading.interrupt());

      try {
        assertThatThrownBy(() -> reader.read(name, "nats:0", null, 10))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("Event '%s': interrupted while waiting for NATS", name)
            .hasCauseInstanceOf(InterruptedException.class);
      } finally {
        assertThat(Thread.interrupted()).isTrue();
      }
    }
  }

  @Nested
  class Deleted_messages {

    private void delete(long sequence) throws IOException, JetStreamApiException {
      management.deleteMessage(stream, sequence);
    }

    @Test
    void between_events_are_reported_as_missed() throws Exception {
      append("a", "b", "c");
      delete(2);

      EventRead read = store.read(name, "nats:0", null, 10);

      assertThat(ids(read)).containsExactly("a", "c");
      assertThat(read.truncated()).isTrue();
      assertThat(store.read(name, "nats:2", null, 10).truncated()).isFalse();
    }

    @Test
    void at_the_end_are_reported_by_the_next_read_and_only_once() throws Exception {
      append("a", "b", "c");
      delete(2);
      delete(3);

      EventRead first = store.read(name, "nats:0", null, 10);
      EventRead second = store.read(name, first.next(), null, 10);

      assertThat(ids(first)).containsExactly("a");
      assertThat(first.truncated()).isFalse();
      assertThat(first.endOfLog()).isFalse();
      assertThat(second).isEqualTo(new EventRead(List.of(), "nats:3", true, true));
      assertThat(store.read(name, second.next(), null, 10))
          .isEqualTo(new EventRead(List.of(), "nats:3", false, true));
    }
  }

  @Nested
  class Messages {

    @Test
    void are_json_with_the_payload_as_it_was() throws Exception {
      store.append(
          List.of(
              new NewEvent(name, "a", Instant.parse("2020-02-29T23:59:59.123Z"), "{ \"b\": 1 }")));

      assertThat(new String(management.getMessage(stream, 1).getData(), StandardCharsets.UTF_8))
          .isEqualTo(
              "{\"id\":\"a\",\"occurredAt\":\"2020-02-29T23:59:59.123Z\",\"data\":{ \"b\": 1 }}");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "\"", "\\", "a\",\"occurredAt\":\"x\nb", "\\\"", "é 漢 😀"})
    void keep_any_event_id(String id) {
      append(id);

      EventRead read = store.read(name, "nats:0", null, 10);

      assertThat(ids(read)).containsExactly(id);
      assertThat(read.events().getFirst().json()).isEqualTo("{\"secret\":\"" + id + "\"}");
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "",
          "hello-secret",
          "{\"id\":\"secret\"}",
          "{\"id\":\"\\q\",\"occurredAt\":\"1970-01-01T00:00:00Z\",\"data\":{}}",
          "{\"id\":\"secret\",\"occurredAt\":\"yesterday\",\"data\":{}}"
        })
    void that_clew_did_not_write_are_skipped_with_a_warning(String foreign) throws Exception {
      append("a");
      connection
          .jetStream()
          .publish(NatsFixture.PREFIX + name, foreign.getBytes(StandardCharsets.UTF_8));
      append("b");

      List<String> warnings =
          warnings(() -> {
            EventRead read = store.read(name, "nats:0", null, 10);
            assertThat(ids(read)).containsExactly("a", "b");
            assertThat(read.truncated()).isFalse();
          });

      assertThat(warnings)
          .containsExactly(
              ("Event '%s': skipped 1 messages in NATS stream '%s' that clew did not write, the first"
                      + " at sequence 2; only clew may write to it")
                  .formatted(name, stream));
    }
  }

  @Test
  void an_empty_message_after_a_deleted_one_is_skipped() throws Exception {
    append("a", "b");
    connection.jetStream().publish(NatsFixture.PREFIX + name, new byte[0]);
    append("c");
    connection.jetStreamManagement().deleteMessage(stream, 2);

    EventRead read = store.read(name, "nats:0", null, 10);

    assertThat(ids(read)).containsExactly("a", "c");
    assertThat(read.truncated()).isTrue();
  }

  @Test
  void more_than_one_batch_can_hold_is_read_whole() {
    String large = "{\"x\":\"" + "x".repeat(900_000) + "\"}";
    store.append(
        IntStream.range(0, 25)
            .mapToObj(i -> new NewEvent(name, Integer.toString(i), Instant.EPOCH, large))
            .toList());

    EventRead read = store.read(name, "nats:0", null, 24);

    assertThat(ids(read)).isEqualTo(IntStream.range(0, 24).mapToObj(Integer::toString).toList());
    assertThat(read.events()).extracting(StoredEvent::json).containsOnly(large);
    assertThat(read.truncated()).isFalse();
    assertThat(read.endOfLog()).isFalse();
  }

  @Test
  void any_time_can_be_asked_for() {
    append("a");

    assertThat(ids(store.read(name, "nats:0", Instant.MIN, 10))).containsExactly("a");
    assertThat(store.read(name, "nats:0", Instant.MAX, 10))
        .isEqualTo(new EventRead(List.of(), "nats:1", true, true));
  }

  @ParameterizedTest
  @ValueSource(strings = {"nats:-1", "nats:", "nats:x", "kafka:1", ""})
  void a_position_that_is_not_the_stores_starts_again_from_the_head(String position) {
    append("a");

    assertThat(store.read(name, position, null, 10))
        .isEqualTo(new EventRead(List.of(), "nats:1", true, true));
  }

  @Nested
  class Failures {

    @Test
    void a_connection_that_is_closed_makes_no_store() throws Exception {
      Connection closed = NatsFixture.connect(NATS);
      closed.close();
      JetStreamOptions options = JetStreamOptions.defaultOptions();

      assertThatThrownBy(() -> new NatsEventStore(closed, options, NatsFixture.PREFIX))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("NATS JetStream cannot be used: ")
          .hasCauseInstanceOf(IOException.class);
    }

    @Test
    void an_event_larger_than_the_server_takes_is_refused() {
      String json = "{\"x\":\"" + "x".repeat(1024 * 1024) + "\"}";
      List<NewEvent> huge = List.of(new NewEvent(name, "a", Instant.EPOCH, json));

      assertThatThrownBy(() -> store.append(huge))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("payload size exceed");
      assertThat(store.head(name)).isEqualTo("nats:0");
    }

    @Test
    void a_stream_that_is_gone_fails_and_one_created_again_is_found() throws Exception {
      append("a");
      management.deleteStream(stream);

      assertThatThrownBy(() -> append("b"))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage(
              "Event '%s': NATS failed: Error Publishing: 503 No Responders Available For Request",
              name);
      assertThatThrownBy(() -> store.head(name))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("Event '%s': no NATS stream has the subject", name);

      NatsFixture.create(connection, NatsFixture.stream(name).name("another-" + name).build());
      append("c");
      assertThat(ids(store.read(name, "nats:0", null, 10))).containsExactly("c");
    }

    @Test
    void an_interrupted_read_says_so_and_the_connection_still_works() {
      append("a");

      Thread.currentThread().interrupt();
      try {
        assertThatThrownBy(() -> store.read(name, "nats:0", null, 10))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageStartingWith("Event '%s': ", name);
      } finally {
        assertThat(Thread.interrupted()).isTrue();
      }

      assertThat(ids(store.read(name, "nats:0", null, 10))).containsExactly("a");
    }

    /** As when it hangs, or the network drops everything. */
    @Test
    void a_server_that_stops_answering_fails_an_append_and_a_read_in_time() throws Exception {
      // The shell, not the server, is the container's first process, which cannot be stopped.
      try (GenericContainer<?> hanging =
          NatsFixture.container("2.11.0-alpine")
              .withCommand("sh", "-c", "nats-server -js -p 4222 & wait")) {
        hanging.start();
        Connection connected = NatsFixture.connect(hanging);
        try {
          NatsFixture.create(connected, NatsFixture.stream(name).build());
          NatsEventStore impatient =
              new NatsEventStore(
                  connected,
                  JetStreamOptions.builder().requestTimeout(Duration.ofMillis(500)).build(),
                  NatsFixture.PREFIX);
          assertThat(impatient.head(name)).isEqualTo("nats:0");
          assertThat(hanging.execInContainer("killall", "-STOP", "nats-server").getExitCode())
              .isZero();
          assertFailsInTime(impatient);
        } finally {
          hanging.execInContainer("killall", "-CONT", "nats-server");
          connected.close();
        }
      }
    }

    private void assertFailsInTime(NatsEventStore impatient) {
      List<NewEvent> events = List.of(new NewEvent(name, "b", Instant.EPOCH, "{\"secret\":1}"));
      long start = System.nanoTime();

      assertThatThrownBy(() -> impatient.append(events))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("Event '%s': NATS failed: no answer within PT0.5S", name);
      assertThatThrownBy(() -> impatient.read(name, "nats:0", null, 10))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("Event '%s': NATS failed:", name);
      assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(4));
    }
  }
}
