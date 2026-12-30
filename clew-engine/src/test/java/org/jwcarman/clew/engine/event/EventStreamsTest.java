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
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.jwcarman.clew.engine.Received.asReceived;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.tck.TestObservationRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.ClewClaims;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.event.ClewEventAccess;
import org.jwcarman.clew.api.event.ClewEventContext;
import org.jwcarman.clew.api.event.ClewEventPage;
import org.jwcarman.clew.api.event.ClewEventReadContext;
import org.jwcarman.clew.api.event.ClewEventSource;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.ResponseSink;
import org.jwcarman.clew.engine.access.HandlerGate;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.encryption.EncryptionKeys;
import org.jwcarman.clew.engine.encryption.Sealer;
import org.jwcarman.clew.engine.handler.ExceptionTranslators;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcRequest;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResult;
import org.jwcarman.clew.engine.observe.ClewObservations;
import org.jwcarman.clew.engine.observe.ClewRequestObservationContext;
import org.jwcarman.clew.engine.tool.ToolSchemaGenerator;
import org.jwcarman.clew.model.server.ProtocolVersion;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

/** The {@code events/stream} method, over an in-memory store and in a {@link Simulation}. */
@Timeout(60)
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EventStreamsTest {

  private static final long BUFFER = 4_000_000;

  record Order(String id) {}

  record ById(Optional<String> id) {}

  record Feed(String id) {}

  /** A source with nothing in it. */
  private static final class NoFeed implements ClewEventSource<Feed, Void, Long> {
    @Override
    public Long head(Void subscription, ClewEventContext ctx) {
      return 0L;
    }

    @Override
    public ClewEventPage<Feed, Long> read(Long after, Void subscription, ClewEventReadContext ctx) {
      return ClewEventPage.of(List.of(), after);
    }
  }

  /** Decides as it is told; a class, since an event's gate is found by the bean's method. */
  private record Access(Supplier<Boolean> decision) implements ClewEventAccess<Order, ById> {
    @Override
    public boolean allows(ById subscription, ClewEventContext ctx) {
      return decision.get();
    }
  }

  /** Permits everyone until it is told not to, and notes who runs. */
  private static final class SwitchedGate implements HandlerGate {

    private Supplier<Boolean> decision = () -> true;
    private final List<ClewIdentity> ran = new ArrayList<>();

    @Override
    public boolean permits(ClewIdentity caller) {
      return decision.get();
    }

    @Override
    public Object invoke(ClewIdentity caller, boolean taskRun, Supplier<Object> proceed) {
      ran.add(caller);
      return proceed.get();
    }
  }

  /** Notes what is sent, and lets a test act on it. */
  private static final class Client implements ResponseSink {

    private final List<JsonRpcNotification> sent = new CopyOnWriteArrayList<>();
    private final List<JsonRpcResponse> responses = new ArrayList<>();
    private Consumer<String> onMessage = _ -> {};
    private volatile boolean cancelled;

    Client() {}

    Client(Consumer<String> onMessage) {
      this.onMessage = onMessage;
    }

    @Override
    public void notify(JsonRpcNotification n) {
      sent.add(n);
      onMessage.accept(kind(n));
    }

    @Override
    public void respond(JsonRpcResponse r) {
      responses.add(r);
    }

    @Override
    public boolean cancelRequested() {
      return cancelled;
    }

    private static String kind(JsonRpcNotification n) {
      return n.method().substring("notifications/events/".length());
    }

    private List<String> kinds() {
      return sent.stream().map(Client::kind).toList();
    }

    private List<String> events() {
      return sent.stream()
          .filter(n -> n.params().has("eventId"))
          .map(n -> n.params().required("eventId").stringValue())
          .toList();
    }

    private JsonNode last() {
      return sent.getLast().params();
    }
  }

  /** What the streams told their listener. */
  private static final class Counting implements StreamListener {

    private final List<String> heard = new CopyOnWriteArrayList<>();
    private final List<Duration> lasted = new CopyOnWriteArrayList<>();

    @Override
    public void opened(String event) {
      heard.add("opened " + event);
    }

    @Override
    public void pushed(String event) {
      heard.add("pushed " + event);
    }

    @Override
    public void ended(String event, StreamEnd end, Duration duration) {
      heard.add("ended " + event + " " + end);
      lasted.add(duration);
    }
  }

  /** Calls back when an observation stops. */
  private record StopHandler(Consumer<Observation.Context> onStop)
      implements ObservationHandler<Observation.Context> {

    @Override
    public void onStop(Observation.Context context) {
      onStop.accept(context);
    }

    @Override
    public boolean supportsContext(Observation.Context context) {
      return true;
    }
  }

  private static final String ORDER = "order_shipped";
  private static final String FEED = "feed_read";
  private static final ClewIdentity ALICE = new ClewIdentity(null, "alice", ClewClaims.NONE);
  private static final ClewIdentity BOB = new ClewIdentity(null, "bob", ClewClaims.NONE);
  private static final JsonNode ID = JsonNodeFactory.instance.numberNode(7);
  private static final Duration HEARTBEAT = Duration.ofSeconds(30);
  private static final StreamLimits LIMITS =
      new StreamLimits(HEARTBEAT, Duration.ofSeconds(100), 10, 10, 4);

  private final JsonMapper wire = JsonRpcCodec.wireMapper();
  private final JsonMapper binding = JsonMapper.builder().build();
  private final Simulation time = new Simulation();
  private final EventTime simulated = time;
  private final EventStore store = new InMemoryEventStore(time, 100_000);
  private final EventCursors cursors =
      new EventCursors(new Sealer(EncryptionKeys.ephemeral()), wire);
  private final HandlerFailures failures =
      new HandlerFailures(new ExceptionTranslators(List.of()), wire, binding);
  private final SwitchedGate gate = new SwitchedGate();
  private final Counting counting = new Counting();
  private final MethodRegistry methods = new MethodRegistry();

  private Supplier<Boolean> access = () -> true;
  private ClewObservations observations = ClewObservations.NOOP;
  private Instant credentialExpiry;
  private EventStreams streams;

  private void serve(StreamLimits limits) {
    EventWatch watch = new EventWatch(store, Duration.ofSeconds(1), BUFFER, simulated);
    serve(new EventStreams(watch, cursors, limits, binding, failures, counting));
  }

  private void serve(EventStreams served) {
    streams = served;
    EventDeclaration order =
        new EventDeclaration(
            Order.class,
            ORDER,
            null,
            "An order was shipped",
            ById.class,
            Duration.ofHours(1),
            Duration.ofSeconds(30),
            EventBeans.of(new Access(() -> access.get()), ById.class),
            null,
            null,
            null);
    EventDeclaration feed =
        new EventDeclaration(
            Feed.class,
            FEED,
            null,
            "A feed",
            Void.class,
            null,
            Duration.ofSeconds(30),
            null,
            null,
            EventBeans.of(new NoFeed(), Void.class),
            Long.class);
    EventCatalog catalog =
        EventCatalog.of(
            List.of(order, feed), new ToolSchemaGenerator(binding), (handler, bean) -> gate);
    EventSettings settings = new EventSettings(100, 1000, 10_000);
    HostedPoll hosted =
        new HostedPoll(store, cursors, settings, binding, time, failures, observations);
    SourcedPoll sourced = new SourcedPoll(cursors, settings, binding, time, failures, observations);
    new EventHandlers(catalog, hosted, sourced, binding, failures, observations, streams)
        .registerWith(methods);
  }

  private void publish(int from, int to) {
    store.append(
        IntStream.rangeClosed(from, to)
            .mapToObj(id -> new NewEvent(ORDER, "" + id, Instant.EPOCH, "{\"id\":\"" + id + "\"}"))
            .toList());
  }

  private JsonNode call(String method, ClewIdentity caller, String params, ResponseSink sink) {
    return methods
        .find(method)
        .orElseThrow()
        .handle(
            wire.readTree(params),
            new RequestContext(null, caller, null, null)
                .withRequestId(ID)
                .withCredentialExpiry(credentialExpiry),
            sink);
  }

  private static String params(String cursor, String more) {
    return "{\"name\":\"%s\",\"cursor\":%s%s}"
        .formatted(ORDER, cursor == null ? "null" : '"' + cursor + '"', more);
  }

  private JsonNode stream(ClewIdentity caller, Client client) {
    return call("events/stream", caller, params(null, ""), client);
  }

  private Client stream(String cursor, String more) {
    Client client = new Client();
    call("events/stream", ALICE, params(cursor, more), client);
    return client;
  }

  private JsonNode poll(String cursor) {
    return call("events/poll", ALICE, params(cursor, ""), new Client());
  }

  private String pollCursor() {
    return poll(null).required("cursor").stringValue();
  }

  private JsonRpcException refused(ClewIdentity caller) {
    Client client = new Client();
    JsonRpcException refusal =
        catchThrowableOfType(JsonRpcException.class, () -> stream(caller, client));
    assertThat(client.sent).isEmpty();
    return refusal;
  }

  private static void assertExhausted(JsonRpcException refusal, String limit, int max) {
    assertThat(refusal.code()).isEqualTo(-32025);
    assertThat(refusal).hasMessage("Resource exhausted");
    assertThat(refusal.data()).hasToString("{\"limit\":\"" + limit + "\",\"max\":" + max + "}");
  }

  /** Runs {@code action} while {@code caller} has a stream open. */
  private void whileOpen(ClewIdentity caller, Runnable action) {
    List<String> ran = new ArrayList<>();
    Client client =
        new Client(kind -> {
          if (kind.equals("active")) {
            ran.add(kind);
            action.run();
          }
        });
    stream(caller, client);
    assertThat(ran).hasSize(1);
  }

  @Nested
  class Limits {

    @Test
    void one_more_than_the_node_may_have_is_refused_until_a_place_is_free() {
      serve(new StreamLimits(HEARTBEAT, Duration.ofSeconds(100), 1, 10, 4));

      whileOpen(ALICE, () -> assertExhausted(refused(BOB), "streams", 1));
      Client later = new Client();
      stream(BOB, later);

      assertThat(later.kinds()).startsWith("active");
    }

    @Test
    void one_more_than_a_caller_may_have_is_refused_and_takes_no_place() {
      serve(new StreamLimits(HEARTBEAT, Duration.ofSeconds(100), 2, 1, 4));
      Client bob = new Client();

      whileOpen(
          ALICE,
          () -> {
            assertExhausted(refused(ALICE), "streamsPerCaller", 1);
            stream(BOB, bob);
          });
      Client later = new Client();
      stream(ALICE, later);

      assertThat(bob.kinds()).startsWith("active");
      assertThat(later.kinds()).startsWith("active");
    }

    @Test
    void a_caller_with_two_streams_gives_back_one_place_at_a_time() {
      serve(new StreamLimits(HEARTBEAT, Duration.ofSeconds(100), 10, 2, 4));

      whileOpen(
          ALICE,
          () -> {
            whileOpen(ALICE, () -> assertExhausted(refused(ALICE), "streamsPerCaller", 2));
            whileOpen(ALICE, () -> assertExhausted(refused(ALICE), "streamsPerCaller", 2));
          });
    }

    @Test
    void anonymous_callers_share_only_the_nodes_limit() {
      serve(new StreamLimits(HEARTBEAT, Duration.ofSeconds(100), 2, 1, 4));
      ClewIdentity anonymous = ClewIdentity.ANONYMOUS;

      whileOpen(
          anonymous,
          () -> whileOpen(anonymous, () -> assertExhausted(refused(anonymous), "streams", 2)));
    }

    @Test
    void a_stream_that_fails_to_open_gives_its_place_back() {
      List<String> asked = new ArrayList<>();
      EventStore failsOnce =
          new EventStore() {
            @Override
            public void append(List<NewEvent> events) {
              store.append(events);
            }

            @Override
            public String head(String name) {
              asked.add(name);
              if (asked.size() == 1) {
                throw new IllegalStateException("down");
              }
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
          };
      EventWatch watch = new EventWatch(failsOnce, Duration.ofSeconds(1), BUFFER, simulated);
      StreamLimits one = new StreamLimits(HEARTBEAT, Duration.ofSeconds(100), 1, 1, 4);
      serve(new EventStreams(watch, cursors, one, binding, failures, counting));
      Client client = new Client();

      assertThatThrownBy(() -> stream(ALICE, client)).hasMessage("down");
      assertThat(client.sent).isEmpty();
      assertThat(counting.heard).isEmpty();
      stream(ALICE, client);

      assertThat(client.kinds()).startsWith("active");
    }

    @Test
    void each_stream_lives_up_to_a_tenth_less_than_the_longest() {
      serve(LIMITS);

      for (int i = 0; i < 20; i++) {
        stream(ALICE, new Client());
      }

      assertThat(counting.lasted)
          .hasSize(20)
          .allSatisfy(lasted ->
              assertThat(lasted).isBetween(Duration.ofSeconds(90), Duration.ofSeconds(100)));
      assertThat(counting.lasted.stream().distinct().count()).isGreaterThan(1);
    }
  }

  /** After a restart every client comes back at once. */
  @Nested
  class Many_that_come_back {

    private static final int STREAMS = 60;

    /** Once it holds, keeps each read of a stream until it is let go, and counts them. */
    private final class SlowStore implements EventStore {

      private final Semaphore let = new Semaphore(0);
      private volatile boolean holds;
      private final AtomicInteger reading = new AtomicInteger();
      private final AtomicInteger mostReading = new AtomicInteger();
      private final Semaphore begun = new Semaphore(0);

      @Override
      public void append(List<NewEvent> events) {
        store.append(events);
      }

      @Override
      public String head(String name) {
        return store.head(name);
      }

      @Override
      public EventRead read(String name, String after, Instant notBefore, int limit) {
        if (limit == 100 && holds) {
          mostReading.accumulateAndGet(reading.incrementAndGet(), Math::max);
          begun.release();
          let.acquireUninterruptibly();
          reading.decrementAndGet();
        }
        return store.read(name, after, notBefore, limit);
      }

      @Override
      public void trim(String name, Instant appendedBefore) {
        store.trim(name, appendedBefore);
      }
    }

    @Test
    void never_read_the_store_more_at_once_than_they_may_and_do_not_hold_up_the_others()
        throws Exception {
      SlowStore slow = new SlowStore();
      StreamLimits limits = new StreamLimits(HEARTBEAT, Duration.ofMinutes(5), 1000, 1000, 3);
      serve(
          new EventStreams(
              new EventWatch(slow, Duration.ofMillis(1), BUFFER, EventTime.of(time)),
              cursors,
              limits,
              binding,
              failures,
              counting));
      publish(1, 1);
      String old = pollCursor();
      publish(2, 250);
      CountDownLatch active = new CountDownLatch(STREAMS - 3);
      Semaphore events = new Semaphore(0);
      List<Client> back =
          Stream.generate(() ->
                  new Client(kind -> {
                    if (kind.equals("active")) {
                      active.countDown();
                    } else if (kind.equals("event")) {
                      events.release();
                    }
                  }))
              .limit(STREAMS)
              .toList();
      Semaphore toCaughtUp = new Semaphore(0);
      Client caughtUp = new Client(_ -> toCaughtUp.release());
      try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
        List<Future<?>> open = new ArrayList<>();
        open.add(threads.submit(() -> stream(ALICE, caughtUp)));
        assertThat(toCaughtUp.tryAcquire(10, TimeUnit.SECONDS)).isTrue();
        slow.holds = true;
        for (Client client : back) {
          open.add(threads.submit(() -> call("events/stream", ALICE, params(old, ""), client)));
        }

        try {
          // Those that must wait are open already; the three that read are not.
          assertThat(slow.begun.tryAcquire(3, 10, TimeUnit.SECONDS)).isTrue();
          assertThat(active.await(10, TimeUnit.SECONDS)).isTrue();
          publish(251, 251);
          assertThat(toCaughtUp.tryAcquire(10, TimeUnit.SECONDS)).as("the one at the end").isTrue();
          assertThat(caughtUp.events()).containsExactly("251");
          assertThat(slow.reading).hasValue(3);

          slow.let.release(10 * STREAMS);
          assertThat(events.tryAcquire(250 * STREAMS, 20, TimeUnit.SECONDS)).isTrue();
        } finally {
          slow.let.release(1000 * STREAMS);
          streams.shutdown(Duration.ofSeconds(30));
        }
        for (Future<?> each : open) {
          each.get(10, TimeUnit.SECONDS);
        }
      }

      assertThat(slow.mostReading).hasValue(3);
      List<String> expected = IntStream.rangeClosed(2, 251).mapToObj(Integer::toString).toList();
      assertThat(back).allSatisfy(client -> assertThat(client.events()).isEqualTo(expected));
    }
  }

  @Nested
  class The_request {

    @Test
    void the_result_and_every_message_carry_the_requests_id() {
      serve(LIMITS);
      Client client = new Client();

      JsonNode result = stream(ALICE, client);

      assertThat(result)
          .hasToString(
              "{\"_meta\":{\"io.modelcontextprotocol/subscriptionId\":7},"
                  + "\"resultType\":\"complete\"}");
      assertThat(client.sent)
          .isNotEmpty()
          .allSatisfy(n ->
              assertThat(n.params().required("_meta"))
                  .hasToString("{\"io.modelcontextprotocol/subscriptionId\":7}"));
    }

    @ParameterizedTest
    @CsvSource({
      "null, 30000",
      "1, 5000",
      "15000, 15000",
      "30001, 30000",
      "99999999999999999999, 30000"
    })
    void a_heartbeat_is_granted_from_5_seconds_to_the_one_set(String suggested, long granted) {
      serve(LIMITS);

      Client client = stream(null, ",\"heartbeatMs\":" + suggested);

      assertThat(client.sent.getFirst().params().required("heartbeatMs").longValue())
          .isEqualTo(granted);
    }

    @ParameterizedTest
    @CsvSource({"null, 20000", "30000, 20000", "10000, 10000"})
    void the_heartbeat_set_is_what_a_client_gets_at_most(String suggested, long granted) {
      serve(new StreamLimits(Duration.ofSeconds(20), Duration.ofSeconds(100), 10, 10, 4));

      Client client = stream(null, ",\"heartbeatMs\":" + suggested);

      assertThat(client.sent.getFirst().params().required("heartbeatMs").longValue())
          .isEqualTo(granted);
    }

    @Test
    void a_stream_gets_only_what_its_arguments_ask_for() {
      serve(LIMITS);
      String start =
          call("events/poll", ALICE, params(null, ",\"arguments\":{\"id\":\"2\"}"), new Client())
              .required("cursor")
              .stringValue();
      publish(1, 3);

      assertThat(stream(start, ",\"arguments\":{\"id\":\"2\"}").events()).containsExactly("2");
    }

    @Test
    void a_poll_goes_on_from_a_streams_cursor() {
      serve(LIMITS);
      String start = pollCursor();
      publish(1, 5);
      Client client = stream(start, "");
      String afterThree = client.sent.get(3).params().required("cursor").stringValue();

      JsonNode polled = poll(afterThree);

      assertThat(client.events()).containsExactly("1", "2", "3", "4", "5");
      assertThat(polled.required("truncated").booleanValue()).isFalse();
      assertThat(polled.required("events").valueStream())
          .extracting(event -> event.required("eventId").stringValue())
          .containsExactly("4", "5");
    }

    @Test
    void a_stream_goes_on_from_a_polls_cursor() {
      serve(LIMITS);
      String start = pollCursor();
      publish(1, 2);
      String afterTwo = poll(start).required("cursor").stringValue();
      publish(3, 4);

      Client client = stream(afterTwo, "");

      assertThat(client.events()).containsExactly("3", "4");
      assertThat(client.sent.getFirst().params().required("truncated").booleanValue()).isFalse();
    }

    @Test
    void max_age_leaves_out_older_events_and_reports_them() {
      serve(LIMITS);
      String start = pollCursor();
      publish(1, 2);
      time.block(Duration.ofSeconds(10));
      publish(3, 4);

      Client client = stream(start, ",\"maxAgeMs\":5000");

      assertThat(client.events()).containsExactly("3", "4");
      assertThat(client.sent.getFirst().params().required("truncated").booleanValue()).isTrue();
    }

    @Test
    void max_age_is_ignored_with_a_null_cursor() {
      serve(LIMITS);
      publish(1, 2);
      time.block(Duration.ofSeconds(10));

      Client client = stream(null, ",\"maxAgeMs\":0");

      assertThat(client.events()).isEmpty();
      assertThat(client.sent.getFirst().params().required("truncated").booleanValue()).isFalse();
    }
  }

  @Nested
  class Refusals {

    private JsonRpcException refusal(String method, String params) {
      return catchThrowableOfType(
          JsonRpcException.class, () -> call(method, ALICE, params, new Client()));
    }

    private void assertRefusedAsAPollIs(String params) {
      JsonRpcException polled = refusal("events/poll", params);
      JsonRpcException streamed = refusal("events/stream", params);

      assertThat(streamed.code()).isEqualTo(polled.code());
      assertThat(streamed.getMessage())
          .isEqualTo(polled.getMessage().replace("events/poll", "events/stream"));
      assertThat(streamed.data()).isEqualTo(polled.data());
      assertThat(counting.heard).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "[]",
          "{}",
          "{\"name\":\"no_such_event\"}",
          "{\"name\":\"order_shipped\",\"arguments\":[]}",
          "{\"name\":\"order_shipped\",\"arguments\":{\"id\":5}}",
          "{\"name\":\"order_shipped\",\"cursor\":5}",
          "{\"name\":\"order_shipped\",\"maxAgeMs\":-1}"
        })
    void everything_a_poll_refuses_a_stream_refuses_the_same_way(String params) {
      serve(LIMITS);

      assertRefusedAsAPollIs(params);
    }

    @Test
    void a_hidden_event_is_not_found() {
      serve(LIMITS);
      gate.decision = () -> false;

      assertRefusedAsAPollIs(params(null, ""));
      assertThat(refusal("events/stream", params(null, "")).code()).isEqualTo(-32023);
    }

    @Test
    void an_access_bean_that_says_no_is_forbidden() {
      serve(LIMITS);
      access = () -> false;

      assertRefusedAsAPollIs(params(null, ""));
      assertThat(refusal("events/stream", params(null, "")).code()).isEqualTo(-32024);
    }

    @Test
    void an_access_bean_that_fails_is_an_internal_error() {
      serve(LIMITS);
      access =
          () -> {
            throw new IllegalStateException("SECRET");
          };

      assertRefusedAsAPollIs(params(null, ""));
    }

    @Test
    void a_sources_event_cannot_be_streamed() {
      serve(LIMITS);

      JsonRpcException refusal = refusal("events/stream", "{\"name\":\"feed_read\"}");

      assertThat(refusal.code()).isEqualTo(-32026);
      assertThat(refusal.data()).hasToString("{\"feature\":\"deliveryMode\",\"value\":\"push\"}");
      assertThat(call("events/poll", ALICE, "{\"name\":\"feed_read\"}", new Client()).isObject())
          .isTrue();
    }

    @Test
    void only_the_events_clew_stores_are_listed_with_push() {
      serve(LIMITS);

      JsonNode listed =
          asReceived(call("events/list", ALICE, "{}", new Client())).required("events");

      assertThat(listed.valueStream())
          .extracting(
              event -> event.required("name").stringValue() + " " + event.required("delivery"))
          .containsExactly("feed_read [\"poll\"]", "order_shipped [\"poll\",\"push\"]");
    }
  }

  @Nested
  class Access_while_open {

    private Client lasting() {
      return stream(null, "");
    }

    @Test
    void a_gate_that_no_longer_admits_the_caller_ends_the_stream() {
      serve(LIMITS);
      gate.decision = () -> time.elapsed().toSeconds() < 10;

      Client client = lasting();

      assertThat(client.kinds()).containsExactly("active", "terminated");
      assertThat(client.last().required("error"))
          .hasToString("{\"code\":-32024,\"message\":\"Forbidden\"}");
      assertThat(counting.heard).last().isEqualTo("ended order_shipped REVOKED");
    }

    @Test
    void an_access_bean_that_says_no_ends_the_stream() {
      serve(LIMITS);
      access = () -> time.elapsed().toSeconds() < 10;

      assertThat(lasting().kinds()).containsExactly("active", "terminated");
    }

    @Test
    void a_gate_that_fails_does_not() {
      serve(LIMITS);
      gate.decision =
          () -> {
            if (time.elapsed().toSeconds() == 30) {
              throw new IllegalStateException("SECRET");
            }
            return true;
          };

      Client client = lasting();

      assertThat(client.kinds()).startsWith("active", "error").doesNotContain("terminated");
      assertThat(client.sent.toString()).doesNotContain("SECRET");
      assertThat(counting.heard).last().isEqualTo("ended order_shipped LIFETIME");
    }

    @Test
    void the_stream_runs_under_the_gate_as_the_caller() {
      serve(LIMITS);

      lasting();

      assertThat(gate.ran).containsExactly(ALICE);
    }
  }

  /** A stream must not outlive the credential its caller was authenticated with. */
  @Nested
  class An_expiring_credential {

    private Client expiring(Duration afterStart) {
      serve(LIMITS);
      credentialExpiry = Simulation.START.plus(afterStart);
      Client client = new Client();
      assertThat(stream(ALICE, client).required("resultType").stringValue()).isEqualTo("complete");
      return client;
    }

    private void assertEndedAsExpiredAfter(Duration elapsed) {
      assertThat(counting.heard).last().isEqualTo("ended order_shipped EXPIRED");
      assertThat(time.elapsed()).isEqualTo(elapsed);
    }

    @Test
    void ends_the_stream_with_its_result_at_that_moment() {
      Client client = expiring(Duration.ofSeconds(40));

      assertThat(client.kinds()).containsExactly("active", "heartbeat");
      assertEndedAsExpiredAfter(Duration.ofSeconds(40));
    }

    @Test
    void does_not_let_a_stream_outlast_its_lifetime() {
      expiring(Duration.ofSeconds(200));

      assertThat(counting.heard).last().isEqualTo("ended order_shipped LIFETIME");
      assertThat(time.elapsed()).isBetween(Duration.ofSeconds(90), Duration.ofSeconds(100));
    }

    /** Too far for a count of nanoseconds. */
    @Test
    void may_be_ages_away() {
      expiring(Duration.ofDays(1_000_000));

      assertThat(counting.heard).last().isEqualTo("ended order_shipped LIFETIME");
    }

    /** A token is accepted for a little while after it expired, as clocks differ. */
    @Test
    void that_has_passed_opens_the_stream_and_ends_it_at_once() {
      serve(LIMITS);
      String start = pollCursor();
      publish(1, 2);
      credentialExpiry = Simulation.START.minusSeconds(30);

      Client client = stream(start, "");

      assertThat(client.kinds()).containsExactly("active");
      assertEndedAsExpiredAfter(Duration.ZERO);
      credentialExpiry = null;
      assertThat(stream(client.last().required("cursor").stringValue(), "").events())
          .containsExactly("1", "2");
    }

    @Test
    void ends_the_stream_by_the_time_of_day_when_the_clock_is_set_forward() {
      time.at(10, () -> time.setClockForward(Duration.ofMinutes(1)));

      expiring(Duration.ofSeconds(80));

      assertEndedAsExpiredAfter(Duration.ofSeconds(30));
    }
  }

  @Nested
  class The_listener {

    @Test
    void it_hears_of_the_opening_each_event_and_the_end() {
      serve(LIMITS);
      time.at(1.5, () -> publish(1, 2));

      stream(ALICE, new Client());

      assertThat(counting.heard)
          .containsExactly(
              "opened order_shipped",
              "pushed order_shipped",
              "pushed order_shipped",
              "ended order_shipped LIFETIME");
    }

    @Test
    void a_failure_that_leaves_is_an_error() {
      serve(LIMITS);
      Client client =
          new Client(kind -> {
            if (kind.equals("heartbeat")) {
              throw new IllegalStateException("cannot write");
            }
          });

      assertThatThrownBy(() -> stream(ALICE, client)).hasMessage("cannot write");

      assertThat(counting.heard).last().isEqualTo("ended order_shipped ERROR");
      assertThat(counting.lasted).containsExactly(Duration.ofSeconds(30));
    }

    @Test
    void what_is_thrown_for_a_client_that_has_gone_is_not() {
      serve(LIMITS);
      Client client = new Client();
      client.onMessage =
          kind -> {
            if (kind.equals("heartbeat")) {
              client.cancelled = true;
              throw new IllegalStateException("interrupted");
            }
          };

      assertThatThrownBy(() -> stream(ALICE, client)).hasMessage("interrupted");

      assertThat(counting.heard).last().isEqualTo("ended order_shipped CLIENT");
    }

    @Test
    void none_hears_nothing() {
      EventWatch watch = new EventWatch(store, Duration.ofSeconds(1), BUFFER, simulated);
      serve(new EventStreams(watch, cursors, LIMITS, binding, failures, StreamListener.NONE));
      time.at(1.5, () -> publish(1, 1));

      assertThat(stream(null, "").events()).containsExactly("1");
    }
  }

  @Nested
  class Shutdown {

    private void shutdown(Duration grace) {
      try {
        streams.shutdown(grace);
      } catch (InterruptedException e) {
        throw new IllegalStateException(e);
      }
    }

    @Test
    void shutdown_ends_every_stream_with_its_result() {
      serve(LIMITS);
      time.at(5, () -> shutdown(Duration.ZERO));
      Client outer = new Client();
      List<JsonNode> results = new ArrayList<>();
      outer.onMessage =
          kind -> {
            if (kind.equals("active")) {
              results.add(stream(BOB, new Client()));
            }
          };

      results.add(stream(ALICE, outer));

      assertThat(results)
          .hasSize(2)
          .allSatisfy(result ->
              assertThat(result.required("resultType").stringValue()).isEqualTo("complete"));
      assertThat(time.elapsed()).isEqualTo(Duration.ofSeconds(5));
      assertThat(counting.heard)
          .filteredOn(heard -> heard.startsWith("ended"))
          .hasSize(2)
          .containsOnly("ended order_shipped SHUTDOWN");
    }

    @Test
    void a_stream_after_shutdown_ends_at_once() {
      serve(LIMITS);
      shutdown(Duration.ZERO);

      Client client = stream(null, "");

      assertThat(client.kinds()).containsExactly("active");
      assertThat(time.elapsed()).isZero();
    }

    private void serveInRealTime() {
      Clock clock = Clock.systemUTC();
      EventWatch watch = new EventWatch(store, Duration.ofMillis(10), BUFFER, clock);
      serve(new EventStreams(watch, cursors, LIMITS, binding, failures, counting));
    }

    @Test
    void after_a_restart_streams_stay_open_again() {
      serve(LIMITS);
      shutdown(Duration.ZERO);

      streams.start();
      Client client = new Client();
      stream(ALICE, client);

      assertThat(client.kinds()).contains("heartbeat");
    }

    @Test
    void shutdown_waits_until_the_streams_have_ended() throws Exception {
      serveInRealTime();
      CountDownLatch active = new CountDownLatch(3);
      try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
        List<Future<JsonNode>> open = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
          open.add(threads.submit(() -> stream(ALICE, new Client(_ -> active.countDown()))));
        }
        assertThat(active.await(10, TimeUnit.SECONDS)).isTrue();

        shutdown(Duration.ofSeconds(30));

        assertThat(counting.heard)
            .filteredOn(heard -> heard.equals("ended order_shipped SHUTDOWN"))
            .hasSize(3);
        for (Future<JsonNode> stream : open) {
          assertThat(stream.get(10, TimeUnit.SECONDS).isObject()).isTrue();
        }
      }
    }

    /** A client that does not read until {@code reads} is counted down. */
    private static Client blocked(CountDownLatch writing, CountDownLatch reads) {
      return new Client(_ -> {
        writing.countDown();
        try {
          assertThat(reads.await(30, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
          throw new IllegalStateException(e);
        }
      });
    }

    @Test
    void shutdown_returns_only_when_a_stream_that_takes_long_has_ended() throws Exception {
      serveInRealTime();
      CountDownLatch writing = new CountDownLatch(1);
      CountDownLatch reads = new CountDownLatch(1);
      Client blocked = blocked(writing, reads);
      List<String> heardBefore = new CopyOnWriteArrayList<>();
      try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
        Future<JsonNode> open = threads.submit(() -> stream(ALICE, blocked));
        assertThat(writing.await(10, TimeUnit.SECONDS)).isTrue();
        Thread stopping =
            Thread.ofPlatform()
                .start(() -> {
                  shutdown(Duration.ofSeconds(30));
                  heardBefore.addAll(counting.heard);
                });
        try {
          while (stopping.getState() != Thread.State.TIMED_WAITING && stopping.isAlive()) {
            Thread.onSpinWait();
          }
          assertThat(stopping.isAlive()).as("still waits").isTrue();
        } finally {
          reads.countDown();
        }
        assertThat(stopping.join(Duration.ofSeconds(10))).isTrue();
        assertThat(open.get(10, TimeUnit.SECONDS).isObject()).isTrue();
      }

      assertThat(heardBefore).contains("ended order_shipped SHUTDOWN");
    }

    @Test
    void shutdown_does_not_wait_for_a_blocked_writer_past_its_grace() throws Exception {
      serveInRealTime();
      CountDownLatch writing = new CountDownLatch(1);
      CountDownLatch reads = new CountDownLatch(1);
      Client blocked = blocked(writing, reads);
      try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
        Future<JsonNode> open = threads.submit(() -> stream(ALICE, blocked));
        assertThat(writing.await(10, TimeUnit.SECONDS)).isTrue();

        long start = System.nanoTime();
        shutdown(Duration.ofMillis(50));

        assertThat(Duration.ofNanos(System.nanoTime() - start))
            .isBetween(Duration.ofMillis(50), Duration.ofSeconds(10));
        assertThat(open.isDone()).isFalse();
        reads.countDown();
        assertThat(open.get(10, TimeUnit.SECONDS).isObject()).isTrue();
      }
    }
  }

  @Nested
  class Through_the_engine {

    @Test
    void the_requests_observation_names_the_event_and_ends_when_the_stream_opens() {
      TestObservationRegistry registry = TestObservationRegistry.create();
      List<String> named = new ArrayList<>();
      List<Duration> stopped = new ArrayList<>();
      registry
          .observationConfig()
          .observationHandler(
              new StopHandler(context -> {
                named.add(((ClewRequestObservationContext) context).getTarget());
                stopped.add(time.elapsed());
              }));
      observations = new ClewObservations(registry);
      serve(LIMITS);
      ClewEngine engine = new ClewEngine(methods, null, observations);
      Client client = new Client();
      RequestMeta meta =
          new RequestMeta(ProtocolVersion.CURRENT, JsonNodeFactory.instance.objectNode(), null);

      engine.handle(
          new JsonRpcRequest(ID, "events/stream", wire.readTree(params(null, ""))),
          new RequestContext(meta, ALICE, null, null),
          client);

      assertThat(named).containsExactly(ORDER);
      assertThat(stopped).containsExactly(Duration.ZERO);
      assertThat(client.responses).hasSize(1).first().isInstanceOf(JsonRpcResult.class);
      assertThat(time.elapsed()).isGreaterThan(Duration.ofSeconds(89));
    }
  }
}
