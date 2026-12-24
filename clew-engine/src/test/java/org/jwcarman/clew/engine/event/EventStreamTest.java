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
package org.jwcarman.clew.engine.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.jwcarman.clew.api.ClewClaims;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.event.ClewEventContext;
import org.jwcarman.clew.api.event.ClewEventPredicate;
import org.jwcarman.clew.engine.ResponseSink;
import org.jwcarman.clew.engine.access.HandlerGate;
import org.jwcarman.clew.engine.encryption.EncryptionKeys;
import org.jwcarman.clew.engine.encryption.Sealer;
import org.jwcarman.clew.engine.event.CatchUps.Turn;
import org.jwcarman.clew.engine.event.EventStream.Subscription;
import org.jwcarman.clew.engine.event.EventStream.Timing;
import org.jwcarman.clew.engine.event.EventTail.Listener;
import org.jwcarman.clew.engine.handler.ExceptionTranslators;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import org.jwcarman.clew.engine.tool.ToolSchemaGenerator;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

/**
 * Streams over an in-memory store. All but the last group run in a {@link Simulation}, where a
 * message is noted as the second it was sent in and what it was, such as {@code "6 event 1"}.
 */
@Timeout(60)
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EventStreamTest {

  private static final long BUFFER = 4_000_000;

  record Order(String id) {}

  private record Caller(ClewIdentity identity) implements ClewEventContext {}

  /** One read of the store; a stream's asks for 100 events, a tail's for 500. */
  private record Read(String after, Instant notBefore, int limit) {}

  /** Passes every call on, and notes each read; fails while it is broken. */
  private static final class WatchedStore implements EventStore {

    private final EventStore store;
    private final List<Read> reads = new CopyOnWriteArrayList<>();
    private volatile boolean broken;
    private Runnable beforeHead = () -> {};

    /** The ids of records that a reader passes over, as those of a Kafka topic that are none. */
    private Set<String> noEvents = Set.of();

    private Consumer<Read> beforeRead = _ -> {};
    private Consumer<Read> afterRead = _ -> {};

    /** What the next read of a stream returns in place of the log's own events. */
    private EventRead instead;

    /**
     * Whether the tail's reads find nothing and do not reach the end, as when a backend is slow.
     */
    private boolean tailStalls;

    WatchedStore(EventStore store) {
      this.store = store;
    }

    @Override
    public void append(List<NewEvent> events) {
      store.append(events);
    }

    @Override
    public String head(String name) {
      beforeHead.run();
      requireWhole();
      return store.head(name);
    }

    @Override
    public EventRead read(String name, String after, Instant notBefore, int limit) {
      Read read = new Read(after, notBefore, limit);
      reads.add(read);
      beforeRead.accept(read);
      requireWhole();
      if (limit == 500 && tailStalls) {
        return new EventRead(List.of(), after, false, false);
      }
      if (limit == 100 && instead != null) {
        EventRead replaced = instead;
        instead = null;
        return replaced;
      }
      EventRead found = store.read(name, after, notBefore, limit);
      afterRead.accept(read);
      return withoutNoEvents(found);
    }

    @Override
    public void trim(String name, Instant appendedBefore) {
      store.trim(name, appendedBefore);
    }

    /** The end stays past the last event only if there is none, as the contract has it. */
    private EventRead withoutNoEvents(EventRead read) {
      List<StoredEvent> events =
          read.events().stream().filter(event -> !noEvents.contains(event.eventId())).toList();
      return new EventRead(
          events,
          events.isEmpty() ? read.next() : events.getLast().position(),
          read.truncated(),
          read.endOfLog());
    }

    private void requireWhole() {
      if (broken) {
        throw new IllegalStateException("SECRET");
      }
    }

    private long readsByStreams() {
      return reads.stream().filter(read -> read.limit() == 100).count();
    }
  }

  /** Notes every message with the time it was sent. */
  private final class NotingSink implements ResponseSink {

    private final List<String> sent = new ArrayList<>();
    private final List<JsonNode> params = new ArrayList<>();
    private Consumer<String> onMessage = _ -> {};
    private boolean cancelled;
    private boolean keptOpen;

    @Override
    public void notify(JsonRpcNotification n) {
      JsonNode body = n.params();
      String kind = n.method().substring("notifications/events/".length());
      String detail =
          switch (kind) {
            case "active" -> body.required("truncated").booleanValue() ? " truncated" : "";
            case "event" -> " " + body.required("eventId").stringValue();
            case "heartbeat" -> "";
            default -> " " + body.required("error").required("code").intValue();
          };
      assertThat(keptOpen).isTrue();
      assertThat(body.required("_meta").required("io.modelcontextprotocol/subscriptionId"))
          .isEqualTo(ID);
      sent.add(time.elapsed().toSeconds() + " " + kind + detail);
      params.add(body);
      onMessage.accept(kind + detail);
    }

    @Override
    public void respond(JsonRpcResponse r) {
      throw new UnsupportedOperationException("the engine sends the result");
    }

    @Override
    public void keepOpen() {
      keptOpen = true;
    }

    @Override
    public boolean cancelRequested() {
      return cancelled;
    }

    private List<String> events() {
      return params.stream()
          .filter(body -> body.has("eventId"))
          .map(body -> body.required("eventId").stringValue())
          .toList();
    }

    private String lastCursor() {
      return params.getLast().required("cursor").stringValue();
    }
  }

  private static final String ORDER = "order_shipped";
  private static final JsonNode ID = JsonNodeFactory.instance.stringNode("sub-1");
  private static final ClewIdentity ALICE = new ClewIdentity(null, "alice", ClewClaims.NONE);
  private static final CursorBinding BINDING = CursorBinding.of(ORDER, null, ALICE);
  private static final Duration HEARTBEAT = Duration.ofSeconds(30);
  private static final Duration LIFETIME = Duration.ofSeconds(100);
  private static final Duration RETENTION = Duration.ofHours(1);

  private final JsonMapper wire = JsonRpcCodec.wireMapper();
  private final JsonMapper binding = JsonMapper.builder().build();
  private final EventCursors cursors =
      new EventCursors(new Sealer(EncryptionKeys.ephemeral()), wire);
  private final Simulation time = new Simulation();
  private final WatchedStore store = new WatchedStore(new InMemoryEventStore(time, 100_000));
  private final EventWatch watch =
      new EventWatch(store, Duration.ofSeconds(1), BUFFER, (EventTime) time);
  private final NotingSink sink = new NotingSink();
  private final List<String> pushed = Collections.synchronizedList(new ArrayList<>());
  private final Logger logger = (Logger) LoggerFactory.getLogger("org.jwcarman.clew.engine");
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

  /** Which events the subscriber gets. */
  private Predicate<String> wanted = _ -> true;

  private Runnable access = () -> {};
  private Duration lifetime = LIFETIME;
  private CatchUps catchUps = new CatchUps(4, time);
  private EventStream stream;

  @BeforeEach
  void attach_log_appender() {
    logger.setLevel(Level.DEBUG);
    logger.setAdditive(false);
    logs.start();
    logger.addAppender(logs);
  }

  @AfterEach
  void detach_log_appender() {
    logger.detachAppender(logs);
    logger.setLevel(null);
    logger.setAdditive(true);
    logs.stop();
    // Clears any interrupt flag a test left behind.
    Thread.interrupted();
  }

  private static NewEvent order(int id) {
    return new NewEvent(ORDER, "" + id, Instant.EPOCH, "{\"id\":\"" + id + "\"}");
  }

  private void publish(int from, int to) {
    store.append(IntStream.rangeClosed(from, to).mapToObj(EventStreamTest::order).toList());
  }

  private static List<String> ids(int from, int to) {
    return IntStream.rangeClosed(from, to).mapToObj(Integer::toString).toList();
  }

  private String cursorAt(String position) {
    return cursors.seal(BINDING, JsonNodeFactory.instance.stringNode(position));
  }

  /** A cursor of the log's end. */
  private String cursorNow() {
    return cursorAt(store.store.head(ORDER));
  }

  private String position(String cursor) {
    return cursors.open(BINDING, cursor).orElseThrow().stringValue();
  }

  private EventSubscribers.Subscriber subscriber() {
    ClewEventPredicate<Order, Void> predicate = (order, _, _) -> wanted.test(order.id());
    EventDeclaration declaration =
        new EventDeclaration(
            Order.class,
            ORDER,
            null,
            "It happened",
            Void.class,
            Duration.ofHours(1),
            Duration.ofSeconds(30),
            null,
            EventBeans.of(predicate, Void.class),
            null,
            null);
    EventType type =
        EventCatalog.of(
                List.of(declaration),
                new ToolSchemaGenerator(binding),
                (handler, bean) -> HandlerGate.OPEN)
            .find(ORDER)
            .orElseThrow();
    HandlerFailures failures =
        new HandlerFailures(new ExceptionTranslators(List.of()), wire, binding);
    return new EventSubscribers(binding, failures).subscriber(type, null, new Caller(ALICE));
  }

  private EventStream stream(
      EventStore from, ResponseSink to, String cursor, Instant notBefore, EventTime clock) {
    return new EventStream(
        from,
        catchUps,
        cursors,
        new Subscription(BINDING, subscriber(), () -> access.run(), cursor, notBefore, RETENTION),
        new StreamChannel(to, wire, ID),
        new Timing(HEARTBEAT, lifetime, null, clock),
        () -> pushed.add("event"));
  }

  /** Opens a stream and follows it to its end. */
  private StreamEnd run(String cursor, Instant notBefore) {
    stream = stream(store, sink, cursor, notBefore, time);
    try (EventStream opened = stream;
        Listener listener = watch.open(ORDER)) {
      opened.open(listener);
      return opened.follow();
    }
  }

  private StreamEnd run(String cursor) {
    return run(cursor, null);
  }

  private void endAt(double seconds) {
    time.at(seconds, () -> stream.end());
  }

  private List<String> logged(Level level) {
    return logs.list.stream()
        .filter(event -> event.getLevel() == level)
        .map(ILoggingEvent::getFormattedMessage)
        .toList();
  }

  @Nested
  class Opening {

    @Test
    void a_null_cursor_starts_from_now() {
      publish(1, 3);
      time.at(5.5, () -> publish(4, 5));
      endAt(10);

      run(null);

      assertThat(sink.sent).containsExactly("0 active", "6 event 4", "6 event 5");
      assertThat(sink.params.getFirst().required("heartbeatMs").longValue()).isEqualTo(30_000);
      assertThat(pushed).hasSize(2);
    }

    @Test
    void a_cursor_gets_everything_after_it() {
      String start = cursorNow();
      publish(1, 250);
      endAt(1);

      run(start);

      assertThat(sink.sent.getFirst()).isEqualTo("0 active");
      assertThat(position(sink.params.getFirst().required("cursor").stringValue()))
          .isEqualTo(position(start));
      assertThat(sink.events()).isEqualTo(ids(1, 250));
      assertThat(store.readsByStreams()).isEqualTo(3);
    }

    @Test
    void a_cursor_that_does_not_open_starts_from_now_truncated() {
      publish(1, 3);
      time.at(1.5, () -> publish(4, 4));
      endAt(5);

      run("forged");

      assertThat(sink.sent).containsExactly("0 active truncated", "2 event 4");
    }

    @Test
    void a_position_that_is_not_a_string_starts_from_now_truncated() {
      endAt(1);

      run(cursors.seal(BINDING, JsonNodeFactory.instance.arrayNode().add("x")));

      assertThat(sink.sent).containsExactly("0 active truncated");
    }

    @Test
    void events_lost_since_the_cursor_are_reported_and_the_rest_sent() {
      String start = cursorNow();
      publish(1, 3);
      time.block(Duration.ofSeconds(10));
      store.trim(ORDER, time.instant());
      publish(4, 5);
      endAt(11);

      run(start);

      assertThat(sink.sent).containsExactly("10 active truncated", "10 event 4", "10 event 5");
      // The position before event 4 is not known, so this cursor is told of the gap again.
      assertThat(position(sink.params.getFirst().required("cursor").stringValue()))
          .isEqualTo(position(start));
    }

    @Test
    void a_log_trimmed_to_its_end_starts_there_truncated() {
      String start = cursorNow();
      publish(1, 3);
      time.block(Duration.ofSeconds(10));
      store.trim(ORDER, time.instant());
      endAt(11);

      run(start);

      assertThat(sink.sent).containsExactly("10 active truncated");
      assertThat(position(sink.lastCursor())).isEqualTo(store.head(ORDER));
    }

    @Test
    void events_that_are_too_old_are_left_out_and_reported() {
      String start = cursorNow();
      publish(1, 3);
      time.block(Duration.ofSeconds(10));
      publish(4, 5);
      endAt(11);

      run(start, time.instant());

      assertThat(sink.sent).containsExactly("10 active truncated", "10 event 4", "10 event 5");
    }

    @Test
    void a_store_that_fails_sends_nothing_and_leaves() {
      store.broken = true;

      assertThatThrownBy(() -> run(null)).hasMessage("SECRET");

      assertThat(sink.keptOpen).isFalse();
      assertThat(sink.sent).isEmpty();
    }
  }

  @Nested
  class Joining {

    @Test
    void at_the_start_of_a_batch_all_of_it_is_taken() {
      time.at(1.5, () -> publish(1, 3));
      time.at(2.5, () -> publish(4, 5));
      endAt(20);

      run(null);

      assertThat(sink.sent)
          .containsExactly(
              "0 active", "2 event 1", "2 event 2", "2 event 3", "3 event 4", "3 event 5");
      assertThat(store.readsByStreams()).isEqualTo(1);
    }

    @Test
    void at_an_event_of_a_batch_the_rest_is_taken() {
      // The tail starts at the head before event 1, and the cursor is older. The stream reads 0 to
      // 2
      // itself, and the tail's first batch has 1 to 4.
      String start = cursorNow();
      publish(0, 0);
      try (Listener first = watch.open(ORDER)) {
        time.advance(Duration.ofMillis(500));
        assertThat(first.latest()).isNotNull();
        publish(1, 2);
        time.at(0.7, () -> publish(3, 4));
        endAt(3);

        run(start);
      }

      assertThat(sink.sent)
          .containsExactly(
              "0 active", "0 event 0", "0 event 1", "0 event 2", "1 event 3", "1 event 4");
      assertThat(store.readsByStreams()).isEqualTo(1);
    }

    @Test
    void at_the_last_event_of_a_batch_nothing_is_left_to_do() {
      String start = cursorNow();
      publish(0, 0);
      try (Listener first = watch.open(ORDER)) {
        time.advance(Duration.ofMillis(500));
        assertThat(first.latest()).isNotNull();
        publish(1, 2);
        endAt(3);

        run(start);
      }

      assertThat(sink.sent).containsExactly("0 active", "0 event 0", "0 event 1", "0 event 2");
      assertThat(store.reads).extracting(Read::limit).containsExactlyInAnyOrder(100, 500);
    }

    @Test
    void a_slow_stream_that_missed_batches_reads_them_from_memory() {
      time.at(0.5, () -> publish(1, 1));
      time.at(1.5, () -> publish(2, 3));
      time.at(2.5, () -> publish(4, 5));
      time.at(6.5, () -> publish(6, 6));
      // The client takes 4 seconds to read the first event.
      sink.onMessage =
          message -> {
            if (message.equals("event 1")) {
              time.advance(Duration.ofSeconds(4));
            }
          };
      endAt(10);

      run(null);

      assertThat(sink.sent)
          .containsExactly(
              "0 active",
              "1 event 1",
              "5 event 2",
              "5 event 3",
              "5 event 4",
              "5 event 5",
              "7 event 6");
      // The one when it opened.
      assertThat(store.readsByStreams()).isEqualTo(1);
    }

    @Test
    void a_truncated_batch_sends_a_second_active_first() {
      time.at(
          1.5,
          () -> {
            publish(1, 3);
            store.trim(ORDER, time.instant().plusSeconds(1));
            publish(4, 5);
          });
      endAt(5);

      run(null);

      assertThat(sink.sent)
          .containsExactly("0 active", "2 active truncated", "2 event 4", "2 event 5");
      assertThat(store.readsByStreams()).isEqualTo(1);
    }

    @Test
    void a_truncated_batch_with_no_events_moves_the_stream_to_its_end() {
      time.at(
          1.5,
          () -> {
            publish(1, 3);
            store.trim(ORDER, time.instant().plusSeconds(1));
          });
      time.at(2.5, () -> publish(4, 4));
      endAt(5);

      run(null);

      assertThat(sink.sent).containsExactly("0 active", "2 active truncated", "3 event 4");
    }

    @Test
    void a_gap_found_by_the_streams_own_read_sends_a_second_active_too() {
      time.at(0.5, () -> publish(1, 1));
      sink.onMessage =
          message -> {
            if (message.equals("event 1")) {
              // The tail reads across the gap too, and this batch is not in its memory with event
              // 1.
              publish(2, 3);
              time.block(Duration.ofSeconds(1));
              store.trim(ORDER, time.instant());
              publish(4, 4);
              time.advance(Duration.ofSeconds(1));
              publish(5, 5);
              store.trim(ORDER, time.instant().plusSeconds(1));
              publish(6, 6);
              time.advance(Duration.ofSeconds(1));
            }
          };
      endAt(8);

      run(null);

      assertThat(sink.sent)
          .containsExactly("0 active", "1 event 1", "4 active truncated", "4 event 6");
    }

    @Test
    void an_event_published_before_the_tails_first_check_is_not_late() {
      // After the stream has read the log to its end, and before the tail learns the head.
      sink.onMessage =
          message -> {
            if (message.equals("active")) {
              publish(1, 1);
            }
          };
      endAt(5);

      run(null);

      assertThat(sink.sent).containsExactly("0 active", "0 event 1");
    }

    @Test
    void a_batch_that_comes_while_the_stream_reads_is_not_missed() {
      store.afterRead =
          read -> {
            store.afterRead = _ -> {};
            publish(1, 1);
            time.advance(Duration.ofSeconds(2));
          };
      endAt(5);

      run(null);

      assertThat(sink.sent).containsExactly("2 active", "2 event 1");
    }

    @Test
    void a_read_that_finds_nothing_before_the_end_is_tried_again_after_a_second() {
      String start = cursorNow();
      publish(1, 1);
      store.instead = new EventRead(List.of(), position(start), false, false);
      endAt(5);

      run(start);

      assertThat(sink.sent).containsExactly("0 active", "1 event 1");
      assertThat(store.readsByStreams()).isEqualTo(2);
    }
  }

  /** What the tail still holds, for as long as another stream keeps it. */
  @Nested
  class From_memory {

    private Listener other;

    /** Lets the tail start, and read what the test then publishes. */
    @BeforeEach
    void open_another() {
      other = watch.open(ORDER);
      time.advance(Duration.ofMillis(500));
    }

    @AfterEach
    void close_the_other() {
      other.close();
    }

    private void tailReads() {
      time.advance(Duration.ofSeconds(1));
    }

    private StreamEnd runFor(double seconds, String cursor, Instant notBefore) {
      time.at(time.elapsed().toMillis() / 1000.0 + seconds, () -> stream.end());
      return run(cursor, notBefore);
    }

    @Test
    void a_stream_that_comes_back_reads_no_store() {
      publish(1, 3);
      tailReads();
      String afterThree = cursorNow();
      publish(4, 5);
      tailReads();
      publish(6, 6);
      tailReads();

      runFor(0.1, afterThree, null);

      assertThat(sink.sent).containsExactly("3 active", "3 event 4", "3 event 5", "3 event 6");
      assertThat(position(sink.params.getFirst().required("cursor").stringValue()))
          .isEqualTo(position(afterThree));
      assertThat(store.readsByStreams()).isZero();
    }

    @Test
    void nor_does_one_that_has_missed_nothing() {
      publish(1, 3);
      tailReads();
      time.at(1.7, () -> publish(4, 4));

      runFor(2, cursorNow(), null);

      assertThat(sink.sent).containsExactly("1 active", "2 event 4");
      assertThat(store.readsByStreams()).isZero();
    }

    @Test
    void a_position_from_before_the_memory_is_read_from_the_store() {
      publish(1, 3);
      String afterThree = cursorNow();
      publish(4, 4);
      store.trim(ORDER, time.instant().plusSeconds(1));
      publish(5, 5);
      tailReads();

      runFor(0.1, afterThree, null);

      assertThat(sink.sent).containsExactly("1 active truncated", "1 event 5");
      assertThat(store.readsByStreams()).isEqualTo(1);
    }

    @Test
    void a_gap_that_the_tail_has_read_is_told_from_memory() {
      String start = cursorNow();
      publish(1, 3);
      store.trim(ORDER, time.instant().plusSeconds(1));
      publish(4, 4);
      tailReads();

      runFor(0.1, start, null);

      assertThat(sink.sent).containsExactly("1 active truncated", "1 event 4");
      assertThat(store.readsByStreams()).isZero();
    }

    /** The tail read events 1 to 3 ten seconds before 4, and the client wants the last five. */
    @Test
    void an_event_that_is_older_than_the_client_wants_is_left_to_the_store() {
      String start = cursorNow();
      publish(1, 3);
      time.advance(Duration.ofSeconds(10));
      publish(4, 4);
      tailReads();

      runFor(0.1, start, time.instant().minusSeconds(5));

      assertThat(sink.sent).containsExactly("11 active truncated", "11 event 4");
      assertThat(store.reads.getLast().notBefore()).isEqualTo(Simulation.START.plusMillis(6500));
    }

    /**
     * Nothing new has come for longer than the retention, so the tail still has what is deleted.
     */
    @Test
    void an_event_past_its_retention_is_left_to_the_store() {
      String start = cursorNow();
      publish(1, 3);
      tailReads();
      time.block(RETENTION);
      store.trim(ORDER, time.instant().minus(RETENTION));

      runFor(0.1, start, null);

      assertThat(sink.sent).containsExactly("3601 active truncated");
      assertThat(store.readsByStreams()).isEqualTo(1);
    }

    /** The client's {@code maxAgeMs} would allow it. */
    @Test
    void so_is_one_that_the_client_would_still_take() {
      String start = cursorNow();
      publish(1, 3);
      tailReads();
      time.block(RETENTION);
      store.trim(ORDER, time.instant().minus(RETENTION));

      runFor(0.1, start, time.instant().minus(RETENTION.multipliedBy(2)));

      assertThat(sink.sent).containsExactly("3601 active truncated");
      assertThat(store.readsByStreams()).isEqualTo(1);
    }

    /** Record 4 is no event, and the last one when the tail reads. */
    @Test
    void records_that_are_no_events_do_not_break_it() {
      store.noEvents = Set.of("4", "7");
      String head = store.store.head(ORDER);
      publish(1, 3);
      tailReads();
      String afterTwo = cursorAt(store.store.read(ORDER, head, null, 2).next());
      publish(4, 4);
      tailReads();
      publish(5, 6);
      tailReads();
      publish(7, 7);
      tailReads();

      runFor(0.1, afterTwo, null);

      assertThat(sink.sent).containsExactly("4 active", "4 event 3", "4 event 5", "4 event 6");
      assertThat(store.readsByStreams()).isZero();
    }

    @Test
    void nor_do_they_send_an_open_stream_to_the_store() {
      store.noEvents = Set.of("2");
      time.at(1.1, () -> publish(1, 1));
      time.at(2.1, () -> publish(2, 2));
      time.at(3.1, () -> publish(3, 3));

      runFor(5, cursorNow(), null);

      assertThat(sink.sent).containsExactly("0 active", "2 event 1", "4 event 3");
      assertThat(store.readsByStreams()).isZero();
    }

    @Test
    void it_ends_with_the_last_stream() {
      String start = cursorNow();
      publish(1, 3);
      tailReads();
      other.close();

      runFor(0.1, start, null);

      assertThat(sink.events()).isEqualTo(ids(1, 3));
      assertThat(store.readsByStreams()).isEqualTo(1);
    }
  }

  /** One read at a time is allowed, and another stream has it. */
  @Nested
  class Waiting_for_a_turn {

    private final List<Boolean> anotherMayRead = new ArrayList<>();
    private Turn others;
    private String start;

    @BeforeEach
    void let_another_read() {
      lifetime = Duration.ofSeconds(1000);
      catchUps = new CatchUps(1, time);
      others = catchUps.turn(() -> {});
      assertThat(others.request()).isTrue();
      start = cursorNow();
      publish(1, 3);
    }

    /** The stream has left, with no turn kept and no place in the queue. */
    @AfterEach
    void nothing_is_left() {
      others.close();
      assertThat(others.request()).isTrue();
    }

    @Test
    void the_stream_is_open_and_catches_up_when_its_turn_comes() {
      time.at(65, () -> others.close());
      endAt(70);

      run(start);

      assertThat(sink.sent)
          .containsExactly(
              "0 active", "30 heartbeat", "60 heartbeat", "65 event 1", "65 event 2", "65 event 3");
      assertThat(position(sink.params.get(1).required("cursor").stringValue()))
          .isEqualTo(position(start));
      assertThat(store.readsByStreams()).isEqualTo(1);
    }

    @Test
    void what_it_has_missed_is_told_once_it_has_read() {
      time.block(Duration.ofSeconds(1));
      store.trim(ORDER, time.instant());
      publish(4, 4);
      time.at(5, () -> others.close());
      endAt(10);

      run(start);

      assertThat(sink.sent).containsExactly("1 active", "5 active truncated", "5 event 4");
    }

    @Test
    void one_that_starts_from_now_waits_only_for_the_tail_to_start() {
      time.at(1.5, () -> publish(4, 4));
      endAt(5);

      run(null);

      assertThat(sink.sent).containsExactly("0 active", "2 event 4");
      assertThat(store.readsByStreams()).isZero();
    }

    @Test
    void one_whose_cursor_does_not_open_is_told_so_all_the_same() {
      endAt(1);

      run("forged");

      assertThat(sink.sent).containsExactly("0 active truncated");
    }

    /** The tail does not know the log's end, and events that are older are not for this client. */
    @Test
    void one_that_starts_from_now_waits_while_the_tail_fails() {
      try (Listener other = watch.open(ORDER)) {
        time.advance(Duration.ofMillis(500));
        store.broken = true;
        publish(4, 4);
        time.advance(Duration.ofSeconds(2));
        assertThat(other.failing()).isTrue();
        publish(5, 6);
        store.broken = false;
        time.at(2.6, () -> others.close());
        time.at(4.2, () -> publish(7, 7));
        endAt(8);

        run(null);
      }

      assertThat(sink.sent.getFirst()).isEqualTo("2 active");
      assertThat(sink.events()).containsExactly("7");
    }

    /** The check hangs, so the tail has not been at the log's end for long. */
    @Test
    void one_that_starts_from_now_waits_while_the_check_hangs() {
      List<StreamEnd> ends = new ArrayList<>();
      try (Listener other = watch.open(ORDER)) {
        time.advance(Duration.ofMillis(500));
        assertThat(other.latest()).isNotNull();
        store.beforeHead =
            () -> {
              store.beforeHead = () -> {};
              time.block(Duration.ofSeconds(10));
              publish(4, 6);
              time.at(12, () -> others.close());
              endAt(14);
              ends.add(run(null));
            };
        time.advance(Duration.ofSeconds(1));
      }

      assertThat(ends).containsExactly(StreamEnd.SHUTDOWN);
      assertThat(sink.sent).containsExactly("12 active");
    }

    /** The tail reads at every check, but does not get as far as the event that is there. */
    @Test
    void one_that_starts_from_now_waits_while_the_tail_does_not_reach_the_end() {
      try (Listener other = watch.open(ORDER)) {
        time.advance(Duration.ofMillis(500));
        assertThat(other.latest()).isNotNull();
        store.tailStalls = true;
        publish(4, 4);
        time.advance(Duration.ofSeconds(3));
        time.at(4.5, () -> others.close());
        endAt(6);

        run(null);
      }

      assertThat(sink.sent).containsExactly("4 active");
    }

    /** Nothing has been read for long, and the checks say that there is nothing. */
    @Test
    void one_that_starts_from_now_does_not_wait_when_the_log_is_quiet() {
      try (Listener other = watch.open(ORDER)) {
        time.advance(Duration.ofSeconds(100));
        assertThat(other.latest()).isNotNull();
        time.at(100.5, () -> publish(4, 4));
        endAt(103);

        run(null);
      }

      assertThat(sink.sent).containsExactly("100 active", "101 event 4");
      assertThat(store.readsByStreams()).isZero();
    }

    /**
     * The first check after the trouble finds nothing new, which wakes nobody who is up to date.
     */
    @Test
    void one_that_starts_from_now_goes_on_as_soon_as_the_tail_is_at_the_end_again() {
      try (Listener other = watch.open(ORDER)) {
        time.advance(Duration.ofMillis(500));
        store.broken = true;
        time.advance(Duration.ofSeconds(2));
        assertThat(other.failing()).isTrue();
        store.broken = false;
        endAt(8);

        run(null);
      }

      assertThat(sink.sent).containsExactly("4 active");
    }

    @Test
    void one_that_starts_from_now_fails_if_the_store_does() {
      store.broken = true;
      time.at(1, () -> others.close());

      assertThatThrownBy(() -> run(null)).hasMessage("SECRET");

      assertThat(sink.sent).isEmpty();
    }

    @Test
    void one_that_starts_from_now_and_is_told_to_end_before_it_knows_where_fails() {
      stream = stream(store, sink, null, null, time);
      stream.end();

      try (EventStream opening = stream;
          Listener listener = watch.open(ORDER)) {
        assertThatThrownBy(() -> opening.open(listener))
            .isInstanceOf(JsonRpcException.InternalError.class);
      }

      assertThat(sink.sent).isEmpty();
    }

    /** The cursor is past where the tail has come, which then reads as far. */
    @Test
    void what_the_tail_reads_meanwhile_needs_no_turn() {
      try (Listener other = watch.open(ORDER)) {
        time.advance(Duration.ofMillis(500));
        assertThat(other.latest()).isNotNull();
        publish(4, 5);
        String afterFive = cursorNow();
        publish(6, 6);
        endAt(5);

        run(afterFive);
      }

      assertThat(sink.sent).containsExactly("0 active", "1 event 6");
      assertThat(store.readsByStreams()).isZero();
    }

    @Test
    void it_is_checked_and_ends_like_any_other() {
      access =
          () -> {
            throw new JsonRpcException.ProtocolError(
                ErrorCodes.EVENT_FORBIDDEN, ErrorCodes.EVENT_FORBIDDEN_MESSAGE);
          };

      assertThat(run(start)).isEqualTo(StreamEnd.REVOKED);

      assertThat(sink.sent).containsExactly("0 active", "30 terminated -32024");
    }

    @Test
    void it_ends_with_its_lifetime() {
      lifetime = Duration.ofSeconds(20);

      assertThat(run(start)).isEqualTo(StreamEnd.LIFETIME);

      assertThat(time.elapsed()).isEqualTo(Duration.ofSeconds(20));
    }

    @Test
    void it_ends_when_it_is_told_to() {
      endAt(3);

      assertThat(run(start)).isEqualTo(StreamEnd.SHUTDOWN);

      assertThat(time.elapsed()).isEqualTo(Duration.ofSeconds(3));
    }

    @Test
    void it_leaves_at_once_when_the_client_goes() {
      time.at(
          3,
          () -> {
            sink.cancelled = true;
            Thread.currentThread().interrupt();
          });

      assertThat(run(start)).isEqualTo(StreamEnd.CLIENT);

      assertThat(time.elapsed()).isEqualTo(Duration.ofSeconds(3));
    }

    @Test
    void a_read_that_fails_gives_the_turn_back() {
      others.close();
      store.beforeRead =
          read -> {
            if (read.limit() == 100) {
              throw new IllegalStateException("SECRET");
            }
          };

      assertThatThrownBy(() -> run(start)).hasMessage("SECRET");
    }

    /**
     * The other read ends, and a third stream asks, while this one does something that may block.
     */
    private boolean anotherMayRead() {
      others.close();
      Turn third = catchUps.turn(() -> {});
      boolean may = third.request();
      third.close();
      return may;
    }

    private void anotherMayReadDuring(String message) {
      sink.onMessage =
          sent -> {
            if (sent.equals(message)) {
              anotherMayRead.add(anotherMayRead());
            }
          };
    }

    @Test
    void it_is_given_none_while_the_client_does_not_read_its_active() {
      anotherMayReadDuring("active");
      endAt(1);

      run(start);

      assertThat(anotherMayRead).containsExactly(true);
      assertThat(sink.sent).containsExactly("0 active", "0 event 1", "0 event 2", "0 event 3");
    }

    @Test
    void nor_while_the_client_does_not_read_a_heartbeat() {
      anotherMayReadDuring("heartbeat");
      endAt(31);

      run(start);

      assertThat(anotherMayRead).containsExactly(true);
      assertThat(sink.events()).isEqualTo(ids(1, 3));
    }

    @Test
    void nor_while_its_access_is_checked() {
      access = () -> anotherMayRead.add(anotherMayRead());
      endAt(31);

      run(start);

      assertThat(anotherMayRead).containsExactly(true);
      assertThat(sink.events()).isEqualTo(ids(1, 3));
    }

    /** Its turn comes just when a heartbeat and an access check are due. */
    @Test
    void with_a_turn_it_reads_before_it_does_anything_else() {
      List<Long> readsBefore = new ArrayList<>();
      access = () -> readsBefore.add(store.readsByStreams());
      sink.onMessage =
          message -> {
            if (message.equals("heartbeat")) {
              readsBefore.add(store.readsByStreams());
              anotherMayRead.add(anotherMayRead());
            }
          };
      time.at(30, () -> others.close());
      endAt(31);

      run(start);

      assertThat(readsBefore).containsExactly(1L, 1L);
      assertThat(anotherMayRead).containsExactly(true);
    }

    @Test
    void one_whose_access_cannot_be_checked_is_given_none() {
      access =
          () -> {
            throw new JsonRpcException.InternalError("SECRET");
          };
      time.at(30.5, () -> anotherMayRead.add(anotherMayRead()));
      endAt(30.8);

      run(start);

      assertThat(anotherMayRead).containsExactly(true);
      assertThat(store.readsByStreams()).isZero();
    }

    @Test
    void one_that_waits_after_a_failure_is_given_none() {
      List<Read> failed = new ArrayList<>();
      store.beforeRead =
          read -> {
            if (read.limit() == 100 && failed.isEmpty()) {
              failed.add(read);
              throw new IllegalStateException("SECRET");
            }
          };
      time.at(1, () -> others.close());
      time.at(1.1, () -> anotherMayRead.add(anotherMayRead()));
      endAt(5);

      run(start);

      assertThat(failed).hasSize(1);
      assertThat(anotherMayRead).containsExactly(true);
      assertThat(sink.events()).isEqualTo(ids(1, 3));
    }

    @Test
    void one_that_ends_when_its_turn_comes_does_not_read() {
      time.at(
          3,
          () -> {
            others.close();
            stream.end();
          });

      assertThat(run(start)).isEqualTo(StreamEnd.SHUTDOWN);

      assertThat(store.readsByStreams()).isZero();
    }
  }

  @Nested
  class Cursors {

    @Test
    void an_events_cursor_is_the_position_after_it() {
      String start = cursorNow();
      publish(1, 3);
      endAt(1);
      run(start);

      String afterTwo = sink.params.get(2).required("cursor").stringValue();
      EventRead rest = store.read(ORDER, position(afterTwo), null, 10);

      assertThat(rest.events()).extracting(StoredEvent::eventId).containsExactly("3");
    }

    @Test
    void a_filtered_out_event_moves_the_heartbeats_cursor() {
      wanted = _ -> false;
      time.at(5.5, () -> publish(1, 3));
      endAt(40);

      run(null);

      assertThat(sink.sent).containsExactly("0 active", "30 heartbeat");
      assertThat(position(sink.lastCursor())).isEqualTo(store.head(ORDER));
      assertThat(pushed).isEmpty();
    }
  }

  @Nested
  class Heartbeats {

    @Test
    void one_goes_out_after_each_interval_of_silence() {
      endAt(95);

      run(null);

      assertThat(sink.sent)
          .containsExactly("0 active", "30 heartbeat", "60 heartbeat", "90 heartbeat");
    }

    @Test
    void none_goes_out_while_events_flow() {
      for (int i = 1; i <= 50; i++) {
        int id = i;
        time.at(i - 0.5, () -> publish(id, id));
      }
      endAt(85);

      run(null);

      assertThat(sink.events()).isEqualTo(ids(1, 50));
      assertThat(sink.sent).last().isEqualTo("80 heartbeat");
      assertThat(sink.sent).filteredOn(message -> message.endsWith("heartbeat")).hasSize(1);
    }

    @Test
    void they_go_out_in_the_middle_of_a_long_catch_up() {
      String start = cursorNow();
      publish(1, 250);
      // Each event takes the predicate a second, and only the last one matches.
      wanted =
          id -> {
            time.block(Duration.ofSeconds(1));
            return id.equals("250");
          };
      lifetime = Duration.ofHours(1);
      endAt(251);

      run(start);

      assertThat(sink.sent)
          .containsExactly(
              "0 active",
              "30 heartbeat",
              "60 heartbeat",
              "90 heartbeat",
              "120 heartbeat",
              "150 heartbeat",
              "180 heartbeat",
              "210 heartbeat",
              "240 heartbeat",
              "250 event 250");
      String atThirty = sink.params.get(1).required("cursor").stringValue();
      assertThat(store.read(ORDER, position(atThirty), null, 1).events())
          .extracting(StoredEvent::eventId)
          .containsExactly("31");
    }
  }

  @Nested
  class Access {

    private final JsonRpcException forbidden =
        new JsonRpcException.ProtocolError(
            ErrorCodes.EVENT_FORBIDDEN, ErrorCodes.EVENT_FORBIDDEN_MESSAGE);

    @Test
    void it_is_checked_every_heartbeat_by_the_clock() {
      List<Long> checks = new ArrayList<>();
      access = () -> checks.add(time.elapsed().toSeconds());
      for (int i = 1; i <= 70; i++) {
        int id = i;
        time.at(i - 0.5, () -> publish(id, id));
      }
      endAt(75);

      run(null);

      assertThat(checks).containsExactly(30L, 60L);
      assertThat(sink.events()).isEqualTo(ids(1, 70));
    }

    @Test
    void revoked_access_ends_a_busy_stream() {
      String start = cursorNow();
      publish(1, 100);
      // The stream never waits: it always has the next event at hand.
      wanted =
          _ -> {
            time.block(Duration.ofSeconds(1));
            return true;
          };
      access =
          () -> {
            throw forbidden;
          };

      StreamEnd end = run(start);

      assertThat(end).isEqualTo(StreamEnd.REVOKED);
      assertThat(sink.events()).isEqualTo(ids(1, 30));
      assertThat(sink.sent).last().isEqualTo("30 terminated -32024");
      assertThat(sink.params.getLast().required("error"))
          .hasToString("{\"code\":-32024,\"message\":\"Forbidden\"}");
    }

    @Test
    void a_check_that_fails_pauses_the_stream_until_one_passes() {
      access =
          () -> {
            if (time.elapsed().toSeconds() < 34) {
              throw new JsonRpcException.InternalError("Internal error");
            }
          };
      time.at(29.5, () -> publish(1, 1));
      time.at(30.5, () -> publish(2, 3));
      time.at(50.5, () -> publish(4, 4));
      endAt(55);

      StreamEnd end = run(null);

      // Checked at 30, 31, 33 and 37. The event found at 30 is held back with the others.
      assertThat(end).isEqualTo(StreamEnd.SHUTDOWN);
      assertThat(sink.sent)
          .containsExactly(
              "0 active",
              "30 error -32603",
              "37 event 1",
              "37 event 2",
              "37 event 3",
              "51 event 4");
    }

    @Test
    void heartbeats_go_on_while_the_check_fails() {
      access =
          () -> {
            throw new JsonRpcException.InternalError("Internal error");
          };
      endAt(95);

      run(null);

      assertThat(sink.sent)
          .containsExactly("0 active", "30 error -32603", "60 heartbeat", "90 heartbeat");
    }

    @Test
    void access_lost_after_a_check_that_failed_ends_the_stream() {
      access =
          () -> {
            throw time.elapsed().toSeconds() < 31
                ? new JsonRpcException.InternalError("Internal error")
                : forbidden;
          };

      assertThat(run(null)).isEqualTo(StreamEnd.REVOKED);

      assertThat(sink.sent).last().isEqualTo("31 terminated -32024");
    }
  }

  @Nested
  class Failing {

    @Test
    void a_throwing_predicate_is_told_once_and_the_event_is_tried_again() {
      List<Long> tries = new ArrayList<>();
      wanted =
          id -> {
            if (id.equals("2")) {
              tries.add(time.elapsed().toSeconds());
              if (tries.size() < 4) {
                throw new IllegalStateException("SECRET");
              }
            }
            return true;
          };
      time.at(0.5, () -> publish(1, 3));
      endAt(20);

      run(null);

      assertThat(tries).containsExactly(1L, 2L, 4L, 8L);
      assertThat(sink.sent)
          .containsExactly("0 active", "1 event 1", "1 error -32603", "8 event 2", "8 event 3");
      assertThat(sink.params.toString()).doesNotContain("SECRET");
    }

    @Test
    void the_next_run_of_failures_is_told_again_and_starts_with_the_shortest_delay() {
      List<String> failed = new ArrayList<>();
      wanted =
          id -> {
            if (failed.contains(id)) {
              return true;
            }
            failed.add(id);
            throw new IllegalStateException("SECRET");
          };
      time.at(0.5, () -> publish(1, 2));
      endAt(20);

      run(null);

      assertThat(sink.sent)
          .containsExactly(
              "0 active", "1 error -32603", "2 event 1", "2 error -32603", "3 event 2");
    }

    @Test
    void an_outage_is_told_once_and_nothing_is_lost() {
      time.at(3.5, () -> store.broken = true);
      time.at(4.2, () -> publish(1, 2));
      time.at(6.5, () -> store.broken = false);
      time.at(20.5, () -> publish(3, 3));
      time.at(22.5, () -> store.broken = true);
      endAt(25);

      run(null);

      assertThat(sink.sent)
          .containsExactly(
              "0 active",
              "4 error -32603",
              "7 event 1",
              "7 event 2",
              "21 event 3",
              "23 error -32603");
    }

    @Test
    void a_read_of_its_own_that_fails_is_tried_again_and_told_and_logged_once() {
      String start = cursorNow();
      publish(1, 150);
      sink.onMessage =
          message -> {
            if (message.equals("event 100")) {
              store.broken = true;
            }
          };
      time.at(5.5, () -> store.broken = false);
      endAt(20);

      run(start);

      assertThat(sink.events()).isEqualTo(ids(1, 150));
      assertThat(sink.sent).filteredOn(message -> message.contains("error")).hasSize(1);
      assertThat(sink.sent).last().isEqualTo("7 event 150");
      assertThat(logged(Level.WARN))
          .filteredOn(message -> message.contains("a stream could not read the store"))
          .containsExactly(
              "Event 'order_shipped': a stream could not read the store"
                  + " (java.lang.IllegalStateException); it tries again until it succeeds");
      assertThat(logged(Level.WARN)).noneMatch(message -> message.contains("SECRET"));
    }
  }

  @Nested
  class Ending {

    @Test
    void at_the_end_of_its_lifetime() {
      assertThat(run(null)).isEqualTo(StreamEnd.LIFETIME);

      assertThat(time.elapsed()).isEqualTo(LIFETIME);
      assertThat(sink.sent).last().isEqualTo("90 heartbeat");
    }

    @Test
    void at_the_end_of_its_lifetime_while_events_keep_flowing() {
      String start = cursorNow();
      publish(1, 200);
      wanted =
          _ -> {
            time.block(Duration.ofSeconds(1));
            return true;
          };

      assertThat(run(start)).isEqualTo(StreamEnd.LIFETIME);

      assertThat(sink.events()).isEqualTo(ids(1, 100));
    }

    @Test
    void when_it_is_told_to() {
      endAt(3);

      assertThat(run(null)).isEqualTo(StreamEnd.SHUTDOWN);

      assertThat(time.elapsed()).isEqualTo(Duration.ofSeconds(3));
    }

    @Test
    void right_after_active_when_it_was_told_to_before() {
      String start = cursorNow();
      publish(1, 3);
      stream = stream(store, sink, start, null, time);
      stream.end();

      try (Listener listener = watch.open(ORDER)) {
        stream.open(listener);
        assertThat(stream.follow()).isEqualTo(StreamEnd.SHUTDOWN);
      }

      assertThat(sink.sent).containsExactly("0 active");
    }

    @Test
    void when_a_write_finds_the_client_gone() {
      String start = cursorNow();
      publish(1, 100);
      sink.onMessage = message -> sink.cancelled = message.equals("event 5");

      assertThat(run(start)).isEqualTo(StreamEnd.CLIENT);

      assertThat(sink.events()).isEqualTo(ids(1, 5));
    }

    @Test
    void when_the_transport_interrupts_the_wait_of_a_client_that_has_gone() {
      time.at(
          3,
          () -> {
            sink.cancelled = true;
            Thread.currentThread().interrupt();
          });

      assertThat(run(null)).isEqualTo(StreamEnd.CLIENT);

      assertThat(time.elapsed()).isEqualTo(Duration.ofSeconds(3));
      assertThat(Thread.interrupted()).isTrue();
    }

    @Test
    void quietly_when_the_client_goes_during_a_read() {
      String start = cursorNow();
      publish(1, 150);
      store.beforeRead =
          read -> {
            if (!position(start).equals(read.after())) {
              sink.cancelled = true;
              throw new IllegalStateException("interrupted");
            }
          };

      assertThat(run(start)).isEqualTo(StreamEnd.CLIENT);

      assertThat(sink.sent).noneMatch(message -> message.contains("error"));
      assertThat(logged(Level.WARN)).isEmpty();
    }

    @Test
    void with_an_internal_error_when_an_interrupt_is_not_the_clients() {
      time.at(3, () -> Thread.currentThread().interrupt());

      assertThatThrownBy(() -> run(null))
          .isInstanceOf(JsonRpcException.InternalError.class)
          .hasMessage("Internal error");

      assertThat(Thread.interrupted()).isTrue();
    }
  }

  /** Counts the events of a stream that runs on a thread of its own. */
  private static final class CountingSink implements ResponseSink {

    private final List<String> events = new CopyOnWriteArrayList<>();
    private final Semaphore arrived = new Semaphore(0);
    private final CountDownLatch active = new CountDownLatch(1);

    @Override
    public void notify(JsonRpcNotification n) {
      active.countDown();
      if (n.params().has("eventId")) {
        events.add(n.params().required("eventId").stringValue());
        arrived.release();
      }
    }

    @Override
    public void respond(JsonRpcResponse r) {
      throw new UnsupportedOperationException("the engine sends the result");
    }
  }

  /** Blocks its first message until it may go on. */
  private record BlockedSink(CountingSink to, CountDownLatch blocked, CountDownLatch readAgain)
      implements ResponseSink {

    @Override
    public void notify(JsonRpcNotification n) {
      blocked.countDown();
      awaitUninterruptibly(readAgain);
      to.notify(n);
    }

    @Override
    public void respond(JsonRpcResponse r) {
      to.respond(r);
    }

    @Override
    public boolean cancelRequested() {
      return to.cancelRequested();
    }
  }

  private static void awaitUninterruptibly(CountDownLatch latch) {
    try {
      latch.await();
    } catch (InterruptedException _) {
      Thread.currentThread().interrupt();
    }
  }

  /** Tells of an append before it, after it, twice, or not at all, as it happens. */
  private static final class HintingStore implements EventStore {

    private final EventStore store;
    private final Random random = new Random(7);
    private final Set<Runnable> hints = ConcurrentHashMap.newKeySet();

    HintingStore(EventStore store) {
      this.store = store;
    }

    @Override
    public void append(List<NewEvent> events) {
      int when = random.nextInt(4);
      if (when == 0) {
        hint();
      }
      store.append(events);
      for (int i = 0; i < when - 1; i++) {
        hint();
      }
    }

    private void hint() {
      hints.forEach(Runnable::run);
    }

    @Override
    public EventSubscription subscribe(String name, Runnable onAppend) {
      Runnable hint = onAppend::run;
      hints.add(hint);
      return () -> hints.remove(hint);
    }

    @Override
    public String head(String name) {
      return store.head(name);
    }

    @Override
    public EventRead read(String name, String after, Instant notBefore, int limit) {
      return store.read(name, after, notBefore, limit);
    }

    @Override
    public void trim(String name, Instant appendedBefore) {
      store.trim(name, appendedBefore);
    }
  }

  /** Lets all clients read, or none. */
  private static final class Readers {

    private final Semaphore stopped = new Semaphore(0);
    private volatile CountDownLatch goOn = new CountDownLatch(0);

    void stop() {
      goOn = new CountDownLatch(1);
    }

    void goOn() {
      goOn.countDown();
    }

    void read() {
      CountDownLatch until = goOn;
      if (until.getCount() > 0) {
        stopped.release();
        awaitUninterruptibly(until);
      }
    }
  }

  /** A client that goes after a number of events that is random, and takes some of them slowly. */
  private static final class Returning implements ResponseSink {

    private final List<String> noted = new ArrayList<>();
    private final Random random;
    private final Readers readers;
    private String cursor;
    private int left;

    Returning(int seed, String cursor, Readers readers) {
      this.readers = readers;
      this.random = new Random(seed);
      this.cursor = cursor;
    }

    void begin() {
      left = 1 + random.nextInt(150);
    }

    boolean finished() {
      return !noted.isEmpty() && noted.getLast().equals("" + On_real_threads.EVENTS);
    }

    @Override
    public void notify(JsonRpcNotification n) {
      readers.read();
      if (n.params().path("truncated").booleanValue(false)) {
        noted.add(SlowSink.GAP);
      }
      if (n.params().has("eventId")) {
        noted.add(n.params().required("eventId").stringValue());
        left--;
        if (random.nextInt(50) == 0) {
          Thread.yield();
        }
      }
      cursor = n.params().path("cursor").stringValue(cursor);
    }

    @Override
    public void respond(JsonRpcResponse r) {
      throw new UnsupportedOperationException("the engine sends the result");
    }

    @Override
    public boolean cancelRequested() {
      return left <= 0 || finished();
    }
  }

  /** Takes an event only when it may, and notes the events and the gaps. */
  private static final class SlowSink implements ResponseSink {

    private static final String GAP = "gap";

    private final List<String> noted = new CopyOnWriteArrayList<>();
    private final Semaphore allowed = new Semaphore(0);
    private final CountDownLatch done = new CountDownLatch(1);
    private final String last;

    SlowSink(int last) {
      this.last = "" + last;
    }

    @Override
    public void notify(JsonRpcNotification n) {
      if (n.params().path("truncated").booleanValue(false)) {
        noted.add(GAP);
      }
      if (n.params().has("eventId")) {
        allowed.acquireUninterruptibly();
        String id = n.params().required("eventId").stringValue();
        noted.add(id);
        if (id.equals(last)) {
          done.countDown();
        }
      }
    }

    @Override
    public void respond(JsonRpcResponse r) {
      throw new UnsupportedOperationException("the engine sends the result");
    }

    /** Requires that each event is the next one, or a later one right after a gap was told. */
    private static void assertGapsTold(List<String> noted) {
      int before = 0;
      boolean gap = false;
      for (String next : noted) {
        if (next.equals(GAP)) {
          gap = true;
        } else {
          int id = Integer.parseInt(next);
          if (gap) {
            assertThat(id).isGreaterThan(before);
          } else {
            assertThat(id).isEqualTo(before + 1);
          }
          before = id;
          gap = false;
        }
      }
    }
  }

  @Nested
  @Timeout(30)
  class On_real_threads {

    private static final int STREAMS = 10;
    private static final int EVENTS = 2000;

    @RepeatedTest(20)
    void no_event_is_lost_or_repeated_while_publishing_races_with_opening() throws Exception {
      Clock clock = Clock.systemUTC();
      WatchedStore shared = new WatchedStore(new InMemoryEventStore(clock, 100_000));
      EventWatch realWatch = new EventWatch(shared, Duration.ofMillis(1), BUFFER, clock);
      String start = cursorAt(shared.head(ORDER));
      lifetime = Duration.ofMinutes(5);
      List<EventStream> streams = new ArrayList<>();
      List<CountingSink> sinks = new ArrayList<>();
      List<Future<StreamEnd>> ends = new ArrayList<>();
      try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
        for (int published = 0; published < EVENTS; published += 10) {
          if (published % 100 == 0 && streams.size() < STREAMS) {
            CountingSink counting = new CountingSink();
            EventStream opened = stream(shared, counting, start, null, EventTime.of(clock));
            sinks.add(counting);
            streams.add(opened);
            ends.add(threads.submit(() -> follow(realWatch, opened)));
          }
          shared.append(
              IntStream.rangeClosed(published + 1, published + 10)
                  .mapToObj(EventStreamTest::order)
                  .toList());
          if (published % 50 == 0) {
            // Lets the streams catch up, so that they take shared batches too.
            for (CountingSink counting : sinks) {
              await(counting, published + 10);
            }
          }
        }
        for (CountingSink counting : sinks) {
          await(counting, EVENTS);
        }
        endAll(streams, ends);
      }

      assertThat(sinks)
          .hasSize(STREAMS)
          .allSatisfy(each -> assertThat(each.events).isEqualTo(ids(1, EVENTS)));
      // Reading alone, ten streams would need a read each for nearly every publication.
      assertThat(shared.readsByStreams()).isLessThan(STREAMS * EVENTS / 10 / 2);
    }

    /** Two streams may read at the same time, and two clients do not read what they are sent. */
    @Test
    void clients_that_stop_reading_do_not_keep_others_from_catching_up() throws Exception {
      Clock clock = Clock.systemUTC();
      EventTime realTime = EventTime.of(clock);
      EventWatch realWatch = new EventWatch(store, Duration.ofMillis(1), BUFFER, clock);
      catchUps = new CatchUps(2, realTime);
      lifetime = Duration.ofMinutes(5);
      String start = cursorNow();
      publish(1, 3);
      List<Turn> reading = List.of(catchUps.turn(() -> {}), catchUps.turn(() -> {}));
      assertThat(reading).allMatch(Turn::request);
      CountDownLatch blocked = new CountDownLatch(2);
      CountDownLatch readAgain = new CountDownLatch(1);
      List<CountingSink> sinks =
          List.of(new CountingSink(), new CountingSink(), new CountingSink());
      List<EventStream> streams = new ArrayList<>();
      List<Future<StreamEnd>> ends = new ArrayList<>();
      try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
        for (CountingSink each : sinks) {
          ResponseSink to = streams.size() < 2 ? new BlockedSink(each, blocked, readAgain) : each;
          EventStream opened = stream(store, to, start, null, realTime);
          streams.add(opened);
          ends.add(threads.submit(() -> follow(realWatch, opened)));
        }
        try {
          assertThat(blocked.await(10, TimeUnit.SECONDS)).isTrue();
          reading.forEach(Turn::close);

          await(sinks.getLast(), 3);
        } finally {
          readAgain.countDown();
        }
        for (CountingSink each : sinks) {
          await(each, 3);
        }
        endAll(streams, ends);
      }

      assertThat(sinks).allSatisfy(each -> assertThat(each.events).isEqualTo(ids(1, 3)));
    }

    /**
     * Clients that come, take a few events and go, and later go on from their last cursor, while
     * events are published and trimmed at random. Two may read the store at the same time. Now and
     * then all clients stop reading: then nobody may have a turn to read the store.
     */
    @RepeatedTest(10)
    void clients_that_come_and_go_get_every_event_once_or_are_told() throws Exception {
      Clock clock = Clock.systemUTC();
      WatchedStore shared = new WatchedStore(new InMemoryEventStore(clock, 100_000));
      EventWatch realWatch = new EventWatch(shared, Duration.ofMillis(1), BUFFER, clock);
      EventTime realTime = EventTime.of(clock);
      catchUps = new CatchUps(2, realTime);
      lifetime = Duration.ofMinutes(5);
      String start = cursorAt(shared.head(ORDER));
      Readers readers = new Readers();
      List<Returning> clients =
          IntStream.range(0, 12).mapToObj(seed -> new Returning(seed, start, readers)).toList();
      try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
        List<Future<?>> done = new ArrayList<>();
        for (Returning client : clients) {
          done.add(threads.submit(() -> comeAndGo(realWatch, shared, client, realTime)));
        }
        Random random = new Random(42);
        int published = 0;
        int stops = 0;
        while (published < EVENTS) {
          if (published > (stops + 1) * EVENTS / 6) {
            stops++;
            readers.stop();
            // One more event, so that every client is sent something.
            published++;
            shared.append(List.of(order(published)));
            try {
              assertThat(readers.stopped.tryAcquire(clients.size(), 10, TimeUnit.SECONDS)).isTrue();
              assertAllTurnsAreFree(2);
            } finally {
              readers.goOn();
            }
          }
          int more = Math.min(EVENTS, published + 1 + random.nextInt(8));
          shared.append(
              IntStream.rangeClosed(published + 1, more).mapToObj(EventStreamTest::order).toList());
          published = more;
          if (published < EVENTS && random.nextInt(20) == 0) {
            shared.trim(ORDER, clock.instant().minusMillis(random.nextInt(3)));
          }
          // Gives the streams a chance to keep up, so that some of what they do is.
          Thread.yield();
        }
        for (Future<?> each : done) {
          each.get(30, TimeUnit.SECONDS);
        }
      }

      assertThat(clients).allSatisfy(client -> SlowSink.assertGapsTold(client.noted));
      assertAllTurnsAreFree(2);
    }

    /** Lets a client come and go until it has the last event. */
    private void comeAndGo(EventWatch on, EventStore from, Returning client, EventTime realTime) {
      while (!client.finished()) {
        client.begin();
        try (EventStream opened = stream(from, client, client.cursor, null, realTime);
            Listener listener = on.open(ORDER)) {
          opened.open(listener);
          opened.follow();
        }
      }
    }

    /** The store drops nothing, so whatever the hints do, there is no gap to tell of. */
    @RepeatedTest(10)
    void hints_at_any_time_make_no_gap() throws Exception {
      Clock clock = Clock.systemUTC();
      HintingStore shared = new HintingStore(new InMemoryEventStore(clock, 100_000));
      EventWatch realWatch = new EventWatch(shared, Duration.ofMillis(5), BUFFER, clock);
      EventTime realTime = EventTime.of(clock);
      catchUps = new CatchUps(2, realTime);
      lifetime = Duration.ofMinutes(5);
      String start = cursorAt(shared.head(ORDER));
      Readers readers = new Readers();
      List<Returning> clients =
          IntStream.range(0, 12).mapToObj(seed -> new Returning(seed, start, readers)).toList();
      try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
        List<Future<?>> done = new ArrayList<>();
        for (Returning client : clients) {
          done.add(threads.submit(() -> comeAndGo(realWatch, shared, client, realTime)));
        }
        Random random = new Random(42);
        int published = 0;
        while (published < EVENTS) {
          int more = Math.min(EVENTS, published + 1 + random.nextInt(8));
          shared.append(
              IntStream.rangeClosed(published + 1, more).mapToObj(EventStreamTest::order).toList());
          published = more;
          Thread.yield();
        }
        for (Future<?> each : done) {
          each.get(30, TimeUnit.SECONDS);
        }
      }

      assertThat(clients).allSatisfy(client -> assertThat(client.noted).isEqualTo(ids(1, EVENTS)));
    }

    private void assertAllTurnsAreFree(int most) {
      List<Turn> turns = Stream.generate(() -> catchUps.turn(() -> {})).limit(most).toList();
      assertThat(turns).allMatch(Turn::request);
      turns.forEach(Turn::close);
    }

    /** Five streams that take one event of ten, of a log that keeps the last fifty. */
    @RepeatedTest(5)
    void a_stream_that_the_log_outruns_is_told_of_every_gap_and_reaches_the_end() throws Exception {
      Clock clock = Clock.systemUTC();
      EventStore small = new InMemoryEventStore(clock, 50);
      EventWatch realWatch = new EventWatch(small, Duration.ofMillis(1), BUFFER, clock);
      String start = cursorAt(small.head(ORDER));
      lifetime = Duration.ofMinutes(5);
      List<SlowSink> slow = Stream.generate(() -> new SlowSink(EVENTS)).limit(5).toList();
      List<EventStream> streams =
          slow.stream().map(each -> stream(small, each, start, null, EventTime.of(clock))).toList();
      try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
        List<Future<StreamEnd>> ends =
            streams.stream().map(each -> threads.submit(() -> follow(realWatch, each))).toList();
        for (int id = 1; id <= EVENTS; id++) {
          small.append(List.of(order(id)));
          if (id % 10 == 0) {
            slow.forEach(each -> each.allowed.release());
          }
        }
        slow.forEach(each -> each.allowed.release(EVENTS));
        for (SlowSink each : slow) {
          assertThat(each.done.await(10, TimeUnit.SECONDS)).isTrue();
        }
        endAll(streams, ends);
      }

      assertThat(slow)
          .allSatisfy(each -> {
            assertThat(each.noted).contains(SlowSink.GAP);
            SlowSink.assertGapsTold(each.noted);
            assertThat(each.noted.getLast()).isEqualTo("" + EVENTS);
          });
    }

    @Test
    void one_read_serves_an_event_to_all_streams_that_have_caught_up() throws Exception {
      int streamCount = 200;
      int events = 50;
      Clock clock = Clock.systemUTC();
      WatchedStore shared = new WatchedStore(new InMemoryEventStore(clock, 100_000));
      EventWatch realWatch = new EventWatch(shared, Duration.ofMillis(1), BUFFER, clock);
      lifetime = Duration.ofMinutes(5);
      List<CountingSink> sinks = Stream.generate(CountingSink::new).limit(streamCount).toList();
      List<EventStream> streams =
          sinks.stream()
              .map(each -> stream(shared, each, null, null, EventTime.of(clock)))
              .toList();
      try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
          Listener tail = realWatch.open(ORDER)) {
        List<Future<StreamEnd>> ends =
            streams.stream().map(each -> threads.submit(() -> follow(realWatch, each))).toList();
        for (CountingSink each : sinks) {
          assertThat(each.active.await(10, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(tail.await(Duration.ofSeconds(10))).as("the tail knows the head").isTrue();
        shared.reads.clear();

        for (int id = 1; id <= events; id++) {
          shared.append(List.of(order(id)));
          for (CountingSink each : sinks) {
            await(each, id);
          }
        }

        endAll(streams, ends);
      }

      assertThat(shared.reads).hasSize(events).allMatch(read -> read.limit() == 500);
    }

    private static StreamEnd follow(EventWatch watch, EventStream stream) {
      try (stream;
          Listener listener = watch.open(ORDER)) {
        stream.open(listener);
        return stream.follow();
      }
    }

    private static void endAll(List<EventStream> streams, List<Future<StreamEnd>> ends)
        throws Exception {
      streams.forEach(EventStream::end);
      for (Future<StreamEnd> end : ends) {
        assertThat(end.get(10, TimeUnit.SECONDS)).isEqualTo(StreamEnd.SHUTDOWN);
      }
    }

    /** Waits until this many events have arrived. */
    private void await(CountingSink counting, int events) throws InterruptedException {
      int missing = events - counting.events.size();
      while (missing > 0) {
        assertThat(counting.arrived.tryAcquire(10, TimeUnit.SECONDS)).isTrue();
        missing = events - counting.events.size();
      }
    }
  }
}
