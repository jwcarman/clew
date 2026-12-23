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
package org.jwcarman.clew.stdio;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxy;
import ch.qos.logback.core.AppenderBase;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import org.awaitility.core.ConditionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.ResponseSink;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.observe.ClewObservations;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class StdioTransportTest {

  private static final JsonMapper WIRE = JsonRpcCodec.wireMapper();
  private static final int MAX_BYTES = 4 * 1024 * 1024;

  /** How long a test watches for something that must not happen. */
  private static final Duration QUIET = Duration.ofMillis(300);

  private static final StdioSettings DEFAULTS =
      new StdioSettings(MAX_BYTES, Duration.ofSeconds(10));
  private static final StdioSettings SHORT_GRACE =
      new StdioSettings(MAX_BYTES, Duration.ofMillis(100));

  /** Longer than a test waits for a transport to end. */
  private static final Duration LONG_GRACE = Duration.ofMinutes(5);

  /** A result value that cannot be written: its one property fails to read. */
  public static class Unserializable {
    public String getValue() {
      throw new IllegalStateException("cannot read the value");
    }
  }

  /** An error a handler dies of, with a message no client may see. */
  static final class Broken extends LinkageError {
    private static final long serialVersionUID = 1L;

    /** The request's thread, for a test to wait for its end. */
    final transient Thread thread = Thread.currentThread();

    Broken() {
      super("a secret detail");
    }
  }

  /** Set on the reader's thread; a request thread must not inherit it. */
  private static final InheritableThreadLocal<String> INHERITED = new InheritableThreadLocal<>();

  private final ScriptedInput in = new ScriptedInput();
  private final CollectedOutput out = new CollectedOutput();
  private final MethodRegistry registry = new MethodRegistry();
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
  private final Logger clewLogger = (Logger) LoggerFactory.getLogger("org.jwcarman.clew");

  /** Opened by a blocking handler once it runs. */
  private final CountDownLatch entered = new CountDownLatch(1);

  /** Releases a blocking handler. */
  private final CountDownLatch release = new CountDownLatch(1);

  /** Opened by a blocking handler once it sees its cancel. */
  private final CountDownLatch cancelled = new CountDownLatch(1);

  private final AtomicBoolean sawCancelRequested = new AtomicBoolean();

  /** Holds concurrent progress handlers back until all of them run. */
  private CountDownLatch barrier = new CountDownLatch(0);

  @BeforeEach
  void captureLogs() {
    logs.start();
    clewLogger.addAppender(logs);
    clewLogger.setAdditive(false);
    clewLogger.setLevel(Level.DEBUG);
    registerMethods();
  }

  @AfterEach
  void restoreLogs() {
    INHERITED.remove();
    release.countDown();
    clewLogger.detachAppender(logs);
    clewLogger.setAdditive(true);
    clewLogger.setLevel(null);
  }

  private void registerMethods() {
    registry
        .register("test/echo", (params, ctx, sink) -> WIRE.createObjectNode().put("ok", true))
        .register(
            "test/context",
            (params, ctx, sink) ->
                WIRE.createObjectNode()
                    .put("anonymous", ctx.identity() == ClewIdentity.ANONYMOUS)
                    .put("carriesHeaders", ctx.carriesHeaders())
                    .put("thread", Thread.currentThread().getName())
                    .put("virtual", Thread.currentThread().isVirtual())
                    .put("inherited", INHERITED.get())
                    .put("loader", Thread.currentThread().getContextClassLoader().getName()))
        .register("test/progress", (params, ctx, sink) -> progress(params, sink))
        .register("test/block", (params, ctx, sink) -> block(sink))
        .register("test/stubborn", (params, ctx, sink) -> stubborn())
        .register(
            "test/newlines",
            (params, ctx, sink) -> WIRE.createObjectNode().put("text", "one\ntwo\r\nthree"))
        .register(
            "test/error",
            (params, ctx, sink) -> {
              throw new IllegalStateException("a handler that broke");
            });
  }

  private JsonNode progress(JsonNode params, ResponseSink sink) {
    int count = params.path("count").asInt();
    CountDownLatch together = new CountDownLatch(0);
    if (params.has("barrier")) {
      together = barrier;
      together.countDown();
    }
    awaitQuietly(together);
    for (int i = 1; i <= count; i++) {
      ObjectNode progress = WIRE.createObjectNode();
      progress.set("progressToken", params.path("_meta").path("progressToken"));
      progress.put("progress", i);
      progress.put("message", "step " + i + " of " + count);
      sink.notify(new JsonRpcNotification("notifications/progress", progress));
    }
    return WIRE.createObjectNode().put("steps", count);
  }

  private JsonNode block(ResponseSink sink) {
    entered.countDown();
    try {
      release.await();
    } catch (InterruptedException e) {
      sawCancelRequested.set(sink.cancelRequested());
      cancelled.countDown();
      throw new IllegalStateException(e);
    }
    return WIRE.createObjectNode().put("released", true);
  }

  private JsonNode stubborn() {
    entered.countDown();
    boolean done = false;
    while (!done) {
      try {
        release.await();
        done = true;
      } catch (InterruptedException _) {
        cancelled.countDown();
      }
    }
    return WIRE.createObjectNode().put("released", true);
  }

  private static void awaitQuietly(CountDownLatch latch) {
    try {
      assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private StdioTransport transport(StdioSettings settings) {
    return new StdioTransport(
        new ClewEngine(registry, null, ClewObservations.NOOP), WIRE, in, out, settings);
  }

  private StdioTransport transport() {
    return transport(DEFAULTS);
  }

  private static String request(Object id, String method) {
    return request(id, method, WIRE.createObjectNode());
  }

  private static String request(Object id, String method, ObjectNode params) {
    ObjectNode meta = params.putObject("_meta");
    meta.put("io.modelcontextprotocol/protocolVersion", ProtocolVersion.CURRENT);
    meta.putObject("io.modelcontextprotocol/clientCapabilities");
    meta.set("progressToken", WIRE.valueToTree(id));
    ObjectNode message = WIRE.createObjectNode().put("jsonrpc", "2.0");
    message.set("id", WIRE.valueToTree(id));
    message.put("method", method);
    message.set("params", params);
    return message.toString();
  }

  private static JsonNode parse(String line) {
    return WIRE.readTree(line);
  }

  private List<JsonNode> outputLines() {
    return out.lines().stream().map(StdioTransportTest::parse).toList();
  }

  private static void assertNoId(JsonNode response) {
    assertThat(response.path("id").isMissingNode()).isTrue();
  }

  private static Thread runInBackground(StdioTransport transport) {
    return Thread.ofPlatform().name("stdio-reader").start(transport::run);
  }

  private static void awaitEnd(Thread thread) throws InterruptedException {
    assertThat(thread.join(Duration.ofSeconds(10))).isTrue();
  }

  /**
   * Whether an event with this level and text was logged. Reads a copy taken under the appender's
   * lock, which {@code doAppend} holds while it adds: a thread can still be logging.
   */
  private boolean logged(Level level, String text) {
    List<ILoggingEvent> events;
    synchronized (logs) {
      events = List.copyOf(logs.list);
    }
    return events.stream()
        .anyMatch(e -> e.getLevel() == level && e.getFormattedMessage().contains(text));
  }

  @Nested
  class Messages {

    @Test
    void a_request_line_gets_one_response_line() {
      in.line(request(1, "test/echo")).end();

      transport().run();

      assertThat(outputLines())
          .singleElement()
          .satisfies(response -> {
            assertThat(response.path("jsonrpc").asString()).isEqualTo("2.0");
            assertThat(response.path("id").asInt()).isEqualTo(1);
            assertThat(response.path("result").path("ok").asBoolean()).isTrue();
          });
    }

    @Test
    void notifications_get_no_response() {
      ObjectNode withVersion = WIRE.createObjectNode();
      withVersion
          .putObject("_meta")
          .put("io.modelcontextprotocol/protocolVersion", ProtocolVersion.CURRENT);
      in.line("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}")
          .line(
              "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/cancelled\",\"params\":"
                  + withVersion
                  + "}")
          .line(request(2, "test/echo"))
          .end();

      transport().run();

      assertThat(outputLines()).singleElement().extracting(r -> r.path("id").asInt()).isEqualTo(2);
      assertThat(logged(Level.DEBUG, "Ignoring notification notifications/initialized")).isTrue();
      assertThat(logged(Level.DEBUG, "Ignoring notification notifications/cancelled")).isTrue();
    }

    @Test
    void progress_precedes_the_response_on_its_own_lines() {
      in.line(request("p", "test/progress", WIRE.createObjectNode().put("count", 3))).end();

      transport().run();

      List<JsonNode> lines = outputLines();
      assertThat(lines).hasSize(4);
      assertThat(lines.subList(0, 3))
          .allSatisfy(n -> {
            assertThat(n.path("method").asString()).isEqualTo("notifications/progress");
            assertThat(n.path("params").path("progressToken").asString()).isEqualTo("p");
          });
      assertThat(lines.get(3).path("result").path("steps").asInt()).isEqualTo(3);
    }

    @Test
    void concurrent_responses_never_interleave() {
      barrier = new CountDownLatch(20);
      for (int id = 0; id < 20; id++) {
        in.line(
            request(
                id, "test/progress", WIRE.createObjectNode().put("count", 5).put("barrier", true)));
      }
      in.end();

      transport().run();

      List<JsonNode> lines = outputLines();
      assertThat(lines).hasSize(120);
      Set<Integer> answered = new HashSet<>();
      int notifications = 0;
      for (JsonNode line : lines) {
        if (line.has("method")) {
          notifications++;
          assertThat(answered).doesNotContain(line.path("params").path("progressToken").asInt());
        } else {
          assertThat(answered.add(line.path("id").asInt())).isTrue();
          assertThat(line.path("result").path("steps").asInt()).isEqualTo(5);
        }
      }
      assertThat(notifications).isEqualTo(100);
      assertThat(answered).hasSize(20);
    }

    @Test
    void output_lines_contain_no_embedded_newlines() {
      in.line(request(1, "test/newlines")).end();

      transport().run();

      assertThat(out.lines()).singleElement().asString().doesNotContain("\r");
      assertThat(outputLines().getFirst().path("result").path("text").asString())
          .isEqualTo("one\ntwo\r\nthree");
      assertThat(out.partial()).isEmpty();
    }

    @Test
    void requests_run_on_named_virtual_threads() {
      in.line(request(1, "test/context")).end();

      transport().run();

      JsonNode result = outputLines().getFirst().path("result");
      assertThat(result.path("thread").asString()).matches("clew-request-\\d+");
      assertThat(result.path("virtual").asBoolean()).isTrue();
    }

    @Test
    void a_request_thread_does_not_inherit_inheritable_thread_locals() {
      INHERITED.set("from the reader");
      in.line(request(1, "test/context")).end();

      transport().run();

      assertThat(outputLines().getFirst().path("result").path("inherited").isNull()).isTrue();
    }

    /** In an executable jar the system class loader cannot see the application's classes. */
    @Test
    void a_request_thread_has_the_readers_context_class_loader() {
      Thread reader = Thread.currentThread();
      ClassLoader original = reader.getContextClassLoader();
      reader.setContextClassLoader(new ClassLoader("application", original) {});
      in.line(request(1, "test/context")).end();
      try {
        transport().run();
      } finally {
        reader.setContextClassLoader(original);
      }

      assertThat(outputLines().getFirst().path("result").path("loader").asString())
          .isEqualTo("application");
    }

    @Test
    void requests_are_anonymous_and_carry_no_headers() {
      in.line(request(1, "test/context")).end();

      transport().run();

      JsonNode result = outputLines().getFirst().path("result");
      assertThat(result.path("anonymous").asBoolean()).isTrue();
      assertThat(result.path("carriesHeaders").asBoolean()).isFalse();
    }

    @Test
    void crlf_line_endings_are_accepted() {
      in.send(request(1, "test/echo") + "\r\n").end();

      transport().run();

      assertThat(outputLines()).singleElement().extracting(r -> r.path("id").asInt()).isEqualTo(1);
    }

    @Test
    void a_last_line_without_a_newline_is_served() {
      in.send(request(1, "test/echo")).end();

      transport().run();

      assertThat(outputLines()).hasSize(1);
    }
  }

  @Nested
  class Bad_lines {

    @Test
    void a_non_json_line_gets_parse_error_without_an_id() {
      in.line("this is not json").line(request(2, "test/echo")).end();

      transport().run();

      List<JsonNode> lines = outputLines();
      assertThat(lines).hasSize(2);
      assertThat(lines.getFirst().path("error").path("code").asInt())
          .isEqualTo(ErrorCodes.PARSE_ERROR);
      assertNoId(lines.getFirst());
      assertThat(lines.get(1).path("id").asInt()).isEqualTo(2);
    }

    @Test
    void a_blank_line_is_ignored() {
      in.line("").line("   \t ").send("\r\n").line(request(1, "test/echo")).end();

      transport().run();

      assertThat(outputLines()).singleElement().extracting(r -> r.path("id").asInt()).isEqualTo(1);
    }

    @Test
    void an_oversized_line_is_rejected_and_the_next_is_served() {
      byte[] big = new byte[5 * 1024 * 1024];
      Arrays.fill(big, (byte) 'x');
      in.send(big).send("\n").line(request(2, "test/echo")).end();

      transport().run();

      List<JsonNode> lines = outputLines();
      assertThat(lines).hasSize(2);
      assertThat(lines.getFirst().path("error").path("code").asInt())
          .isEqualTo(ErrorCodes.INVALID_REQUEST);
      assertNoId(lines.getFirst());
      assertThat(lines.get(1).path("id").asInt()).isEqualTo(2);
    }

    @Test
    void an_invalid_request_without_a_readable_id_gets_invalid_request_without_an_id() {
      in.line("{\"jsonrpc\":\"1.0\",\"method\":\"test/echo\"}")
          .line("{\"jsonrpc\":\"1.0\",\"id\":1.5,\"method\":\"test/echo\"}")
          .line("{\"jsonrpc\":\"1.0\",\"id\":null,\"method\":\"test/echo\"}")
          .line("[1,2]")
          .end();

      transport().run();

      assertThat(outputLines())
          .hasSize(4)
          .allSatisfy(r -> {
            assertThat(r.path("error").path("code").asInt()).isEqualTo(ErrorCodes.INVALID_REQUEST);
            assertNoId(r);
          });
    }

    @Test
    void an_invalid_request_with_a_readable_id_echoes_it() {
      in.line("{\"jsonrpc\":\"1.0\",\"id\":3,\"method\":\"test/echo\"}")
          .line("{\"jsonrpc\":\"2.0\",\"id\":\"four\",\"method\":5}")
          .end();

      transport().run();

      List<JsonNode> lines = outputLines();
      assertThat(lines)
          .extracting(r -> r.path("error").path("code").asInt())
          .containsOnly(ErrorCodes.INVALID_REQUEST);
      assertThat(lines.getFirst().path("id").isInt()).isTrue();
      assertThat(lines.getFirst().path("id").asInt()).isEqualTo(3);
      assertThat(lines.get(1).path("id").asString()).isEqualTo("four");
    }

    @Test
    void a_request_without_meta_gets_invalid_params_with_its_id() {
      in.line("{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"test/echo\"}").end();

      transport().run();

      JsonNode response = outputLines().getFirst();
      assertThat(response.path("id").asInt()).isEqualTo(7);
      assertThat(response.path("error").path("code").asInt()).isEqualTo(ErrorCodes.INVALID_PARAMS);
    }

    @Test
    void a_request_without_client_capabilities_gets_invalid_params_with_its_id() {
      String line =
          ("{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"test/echo\",\"params\":{\"_meta\":"
                  + "{\"io.modelcontextprotocol/protocolVersion\":\"%s\"}}}")
              .formatted(ProtocolVersion.CURRENT);
      in.line(line).end();

      transport().run();

      JsonNode response = outputLines().getFirst();
      assertThat(response.path("id").asInt()).isEqualTo(7);
      assertThat(response.path("error").path("code").asInt()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(response.path("error").path("message").asString())
          .isEqualTo("Missing client capabilities");
    }

    @Test
    void a_request_with_an_unsupported_protocol_version_is_refused_with_the_supported_ones() {
      ObjectNode params = WIRE.createObjectNode();
      ObjectNode meta = params.putObject("_meta");
      meta.put("io.modelcontextprotocol/protocolVersion", "1999-01-01");
      meta.putObject("io.modelcontextprotocol/clientCapabilities");
      ObjectNode message = WIRE.createObjectNode().put("jsonrpc", "2.0").put("id", 8);
      message.put("method", "test/echo");
      message.set("params", params);
      in.line(message.toString()).end();

      transport().run();

      JsonNode response = outputLines().getFirst();
      assertThat(response.path("id").asInt()).isEqualTo(8);
      assertThat(response.path("error").path("code").asInt())
          .isEqualTo(ErrorCodes.UNSUPPORTED_PROTOCOL_VERSION);
      assertThat(response.path("error").path("data").path("supported").path(0).asString())
          .isEqualTo(ProtocolVersion.CURRENT);
    }

    @Test
    void a_client_response_is_dropped() {
      in.line("{\"jsonrpc\":\"2.0\",\"id\":5,\"result\":{}}")
          .line("{\"jsonrpc\":\"2.0\",\"id\":6,\"error\":{\"code\":-1,\"message\":\"no\"}}")
          .line(request(2, "test/echo"))
          .end();

      transport().run();

      assertThat(outputLines()).singleElement().extracting(r -> r.path("id").asInt()).isEqualTo(2);
      assertThat(logged(Level.DEBUG, "Dropped a JSON-RPC response")).isTrue();
    }

    @Test
    void errors_for_lines_carry_the_server_info() {
      JsonNode serverInfo = WIRE.createObjectNode().put("name", "stdio-test");
      in.line("not json").end();

      new StdioTransport(
              new ClewEngine(registry, serverInfo, ClewObservations.NOOP), WIRE, in, out, DEFAULTS)
          .run();

      assertThat(
              outputLines()
                  .getFirst()
                  .at("/error/data/_meta/io.modelcontextprotocol~1serverInfo/name")
                  .asString())
          .isEqualTo("stdio-test");
    }
  }

  @Nested
  class Failures {

    @Test
    void a_handler_exception_that_leaves_the_engine_gets_one_internal_error_with_its_id() {
      in.line(request(1, "test/error")).end();

      transport().run();

      assertThat(outputLines())
          .singleElement()
          .satisfies(response -> {
            assertThat(response.path("id").asInt()).isEqualTo(1);
            assertThat(response.path("error").path("code").asInt())
                .isEqualTo(ErrorCodes.INTERNAL_ERROR);
          });
      assertThat(logged(Level.ERROR, "Request thread for test/error failed")).isTrue();
    }

    @Test
    void a_result_that_fails_to_serialize_gets_an_internal_error() {
      registry.register(
          "test/unserializable",
          (params, ctx, sink) -> WIRE.createObjectNode().putPOJO("value", new Unserializable()));
      in.line(request(1, "test/unserializable")).end();

      transport().run();

      assertThat(outputLines())
          .singleElement()
          .satisfies(response -> {
            assertThat(response.path("id").asInt()).isEqualTo(1);
            assertThat(response.path("error").path("code").asInt())
                .isEqualTo(ErrorCodes.INTERNAL_ERROR);
          });
    }

    @Test
    void a_request_whose_observation_fails_to_start_gets_an_internal_error() {
      ObservationRegistry observations = ObservationRegistry.create();
      observations
          .observationConfig()
          .observationHandler(
              new ObservationHandler<>() {
                @Override
                public void onStart(Observation.Context context) {
                  throw new IllegalStateException("the tracer is down");
                }

                @Override
                public boolean supportsContext(Observation.Context context) {
                  return true;
                }
              });
      in.line(request(1, "test/echo")).end();

      new StdioTransport(
              new ClewEngine(registry, null, new ClewObservations(observations)),
              WIRE,
              in,
              out,
              DEFAULTS)
          .run();

      assertThat(outputLines())
          .singleElement()
          .satisfies(response -> {
            assertThat(response.path("id").asInt()).isEqualTo(1);
            assertThat(response.path("error").path("code").asInt())
                .isEqualTo(ErrorCodes.INTERNAL_ERROR);
          });
      assertThat(logged(Level.ERROR, "test/echo")).isTrue();
    }

    @Test
    void a_failure_to_close_the_input_is_only_logged() {
      InputStream unclosable =
          new InputStream() {
            @Override
            public int read() {
              return -1;
            }

            @Override
            public void close() throws IOException {
              throw new IOException("cannot close");
            }
          };
      StdioTransport transport =
          new StdioTransport(
              new ClewEngine(registry, null, ClewObservations.NOOP),
              WIRE,
              unclosable,
              out,
              DEFAULTS);

      transport.close();

      assertThat(logged(Level.DEBUG, "Closing the input failed")).isTrue();
    }

    @Test
    void a_failing_input_ends_the_transport() {
      InputStream broken =
          new InputStream() {
            @Override
            public int read() throws IOException {
              throw new IOException("stdin is broken");
            }
          };

      new StdioTransport(
              new ClewEngine(registry, null, ClewObservations.NOOP), WIRE, broken, out, DEFAULTS)
          .run();

      assertThat(out.lines()).isEmpty();
      assertThat(logged(Level.WARN, "Reading the input failed")).isTrue();
    }

    @Test
    void a_failing_output_drops_everything_after_it() {
      OutputStream broken =
          new OutputStream() {
            @Override
            public void write(int b) throws IOException {
              throw new IOException("stdout is gone");
            }
          };
      in.line(request(1, "test/echo")).line("not json").end();

      new StdioTransport(
              new ClewEngine(registry, null, ClewObservations.NOOP), WIRE, in, broken, DEFAULTS)
          .run();

      assertThat(logs.list.stream().filter(e -> e.getLevel() == Level.WARN)).hasSize(1);
      assertThat(logged(Level.WARN, "Writing to the protocol stream failed")).isTrue();
    }
  }

  @Nested
  class Shutdown {

    @Test
    void eof_lets_in_flight_requests_answer() throws InterruptedException {
      Thread reader = runInBackground(transport());
      in.line(request(1, "test/block")).end();
      awaitQuietly(entered);
      awaitQuietly(in.ended);

      assertThat(reader.isAlive()).isTrue();
      release.countDown();
      awaitEnd(reader);

      assertThat(outputLines())
          .singleElement()
          .extracting(r -> r.path("result").path("released").asBoolean())
          .isEqualTo(true);
    }

    @Test
    void eof_cancels_what_outlives_the_grace() {
      in.line(request(1, "test/block")).end();

      transport(SHORT_GRACE).run();

      awaitQuietly(cancelled);
      assertThat(sawCancelRequested).isTrue();
      assertThat(out.lines()).isEmpty();
    }

    @Test
    void a_request_that_ignores_interrupts_is_abandoned() {
      in.line(request(1, "test/stubborn")).end();
      long start = System.nanoTime();

      transport(SHORT_GRACE).run();

      assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
      awaitQuietly(cancelled);
      release.countDown();
      assertThat(out.lines()).isEmpty();
    }

    @Test
    void close_stops_reading_and_cancels_in_flight_requests() throws InterruptedException {
      StdioTransport transport = transport();
      Thread reader = runInBackground(transport);
      in.line(request(1, "test/block"));
      awaitQuietly(entered);

      transport.close();
      transport.close();

      awaitEnd(reader);
      awaitQuietly(cancelled);
      assertThat(sawCancelRequested).isTrue();
      assertThat(out.lines()).isEmpty();
    }

    @Test
    void a_client_that_stops_reading_blocks_neither_eof_nor_close() throws InterruptedException {
      CountDownLatch writing = new CountDownLatch(1);
      CountDownLatch unblock = new CountDownLatch(1);
      OutputStream full =
          new OutputStream() {
            @Override
            public void write(int b) {
              write(new byte[] {(byte) b}, 0, 1);
            }

            @Override
            public void write(byte[] b, int off, int len) {
              // A full pipe: the write blocks and, like FileOutputStream, ignores interrupts.
              writing.countDown();
              boolean interrupted = false;
              while (unblock.getCount() > 0) {
                try {
                  unblock.await();
                } catch (InterruptedException _) {
                  interrupted = true;
                }
              }
              if (interrupted) {
                Thread.currentThread().interrupt();
              }
            }
          };
      StdioTransport transport =
          new StdioTransport(
              new ClewEngine(registry, null, ClewObservations.NOOP), WIRE, in, full, SHORT_GRACE);
      try {
        Thread reader = runInBackground(transport);
        in.line(request(1, "test/echo")).line(request(2, "test/echo")).end();
        awaitQuietly(writing);

        awaitEnd(reader);
        Thread closer = Thread.ofPlatform().start(transport::close);
        awaitEnd(closer);
      } finally {
        unblock.countDown();
      }
    }

    @Test
    void interrupting_the_reader_while_it_waits_cancels_at_once() throws InterruptedException {
      Thread reader = runInBackground(transport(new StdioSettings(MAX_BYTES, Duration.ofHours(1))));
      in.line(request(1, "test/block")).end();
      awaitQuietly(entered);
      awaitQuietly(in.ended);

      reader.interrupt();

      awaitEnd(reader);
      awaitQuietly(cancelled);
      assertThat(out.lines()).isEmpty();
    }
  }

  /** Requests that their handlers keep open, which a client may cancel. */
  @Nested
  class Kept_open_requests {

    /** Lets a {@code test/late} handler ask to be kept open. */
    private final CountDownLatch open = new CountDownLatch(1);

    /** The probe names of the handlers that saw their cancel. */
    private final Set<String> cancelledProbes = ConcurrentHashMap.newKeySet();

    @BeforeEach
    void register_streams() {
      registry
          .register("test/stream", (params, ctx, sink) -> stream(params, sink))
          .register(
              "test/late",
              (params, ctx, sink) -> {
                entered.countDown();
                awaitQuietly(open);
                return stream(params, sink);
              });
    }

    /** Is kept open, says so, and waits for its cancel or {@code release}. */
    private JsonNode stream(JsonNode params, ResponseSink sink) {
      sink.keepOpen();
      sink.notify(new JsonRpcNotification("test/active", params));
      try {
        release.await();
      } catch (InterruptedException _) {
        if (sink.cancelRequested()) {
          cancelledProbes.add(params.path("probe").asString());
        }
        Thread.currentThread().interrupt();
      }
      return WIRE.createObjectNode().put("released", true);
    }

    private static String probe(Object id, String method, String name) {
      return request(id, method, WIRE.createObjectNode().put("probe", name));
    }

    private static String cancel(Object requestId) {
      ObjectNode message = WIRE.createObjectNode().put("jsonrpc", "2.0");
      message.put("method", "notifications/cancelled");
      message.putObject("params").set("requestId", WIRE.valueToTree(requestId));
      return message.toString();
    }

    private void awaitActive(int count) {
      await()
          .until(() ->
              outputLines().stream()
                      .filter(line -> line.path("method").asString("").equals("test/active"))
                      .count()
                  == count);
    }

    private Set<String> answeredIds() {
      return outputLines().stream()
          .filter(line -> line.has("result") || line.has("error"))
          .map(line -> line.path("id").toString())
          .collect(Collectors.toSet());
    }

    @Test
    void a_cancel_ends_only_the_stream_it_names() throws InterruptedException {
      Thread reader = runInBackground(transport());
      in.line(probe(1, "test/stream", "a")).line(probe(2, "test/stream", "b"));
      awaitActive(2);

      in.line(cancel(1));

      await().until(() -> cancelledProbes.equals(Set.of("a")));
      in.line(request(3, "test/echo"));
      await().until(() -> answeredIds().contains("3"));
      release.countDown();
      await().until(() -> answeredIds().contains("2"));
      in.end();
      awaitEnd(reader);
      assertThat(cancelledProbes).containsExactly("a");
      assertThat(answeredIds()).containsExactlyInAnyOrder("2", "3");
    }

    @Test
    void a_cancel_that_comes_before_the_stream_is_open_ends_it() throws InterruptedException {
      Thread reader = runInBackground(transport());
      in.line(probe(1, "test/late", "a")).line(cancel(1)).line(request(2, "test/echo"));
      awaitQuietly(entered);
      await().until(() -> answeredIds().contains("2"));

      open.countDown();

      await().until(() -> cancelledProbes.contains("a"));
      in.end();
      awaitEnd(reader);
      assertThat(answeredIds()).containsExactly("2");
    }

    @Test
    void a_cancel_of_any_other_request_is_ignored() throws InterruptedException {
      Thread reader = runInBackground(transport());
      in.line(request(1, "test/block")).line(cancel(1)).line(request(2, "test/echo"));
      await().until(() -> answeredIds().contains("2"));

      release.countDown();
      await().until(() -> answeredIds().contains("1"));
      in.end();
      awaitEnd(reader);

      assertThat(cancelled.getCount()).isEqualTo(1);
    }

    @Test
    void the_number_1_is_not_the_text_1() throws InterruptedException {
      Thread reader = runInBackground(transport());
      in.line(probe(1, "test/stream", "number")).line(probe("1", "test/stream", "text"));
      awaitActive(2);

      in.line(cancel("1"));

      await().until(() -> cancelledProbes.contains("text"));
      in.line(request(3, "test/echo"));
      await().until(() -> answeredIds().contains("3"));
      release.countDown();
      await().until(() -> answeredIds().contains("1"));
      in.end();
      awaitEnd(reader);
      assertThat(cancelledProbes).containsExactly("text");
    }

    @Test
    void a_cancel_that_names_no_running_request_is_ignored() throws InterruptedException {
      Thread reader = runInBackground(transport());
      in.line(probe(1, "test/stream", "a"));
      awaitActive(1);

      in.line(cancel(9))
          .line("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/cancelled\"}")
          .line(request(2, "test/echo"));

      await().until(() -> answeredIds().contains("2"));
      release.countDown();
      await().until(() -> answeredIds().contains("1"));
      in.end();
      awaitEnd(reader);
      assertThat(cancelledProbes).isEmpty();
      assertThat(answeredIds()).containsExactlyInAnyOrder("1", "2");
    }

    @Test
    void the_end_of_input_does_not_wait_for_streams() throws InterruptedException {
      Thread reader = runInBackground(transport(new StdioSettings(MAX_BYTES, LONG_GRACE)));
      in.line(probe(1, "test/stream", "a"));
      awaitActive(1);

      in.end();

      awaitEnd(reader);
      assertThat(cancelledProbes).containsExactly("a");
      assertThat(answeredIds()).isEmpty();
    }

    @Test
    void a_stream_that_opens_after_the_end_of_input_ends_at_once() throws InterruptedException {
      Thread reader = runInBackground(transport(new StdioSettings(MAX_BYTES, LONG_GRACE)));
      in.line(probe(1, "test/late", "a")).end();
      awaitQuietly(entered);
      awaitQuietly(in.ended);

      open.countDown();

      awaitEnd(reader);
      assertThat(cancelledProbes).containsExactly("a");
    }

    @Test
    void the_end_of_input_still_waits_for_other_requests() throws InterruptedException {
      Thread reader = runInBackground(transport(new StdioSettings(MAX_BYTES, LONG_GRACE)));
      in.line(probe(1, "test/stream", "a")).line(request(2, "test/block"));
      awaitActive(1);
      awaitQuietly(entered);

      in.end();
      await().until(() -> cancelledProbes.contains("a"));
      release.countDown();

      awaitEnd(reader);
      assertThat(cancelled.getCount()).isEqualTo(1);
      assertThat(answeredIds()).containsExactly("2");
    }
  }

  /**
   * A standard input whose read ignores {@link #close()}, as a blocked read of the real one does:
   * it serves its bytes, then blocks until {@code unblock} opens and answers the end.
   */
  private final class StuckInput extends InputStream {
    private final byte[] data;
    private final CountDownLatch unblock = new CountDownLatch(1);

    /** Counted down once the read is past the data and blocked. */
    private final CountDownLatch blocked = new CountDownLatch(1);

    private final AtomicBoolean failOnUnblock = new AtomicBoolean();
    private int position;

    StuckInput(String... lines) {
      this.data = (String.join("\n", lines) + "\n").getBytes(StandardCharsets.UTF_8);
    }

    /** Ends the blocked read with a failure, not the end of the input. */
    StuckInput failingOnceUnblocked() {
      failOnUnblock.set(true);
      return this;
    }

    @Override
    public int read() throws IOException {
      byte[] one = new byte[1];
      return read(one, 0, 1) < 0 ? -1 : one[0] & 0xFF;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
      if (position < data.length) {
        int count = Math.min(length, data.length - position);
        System.arraycopy(data, position, buffer, offset, count);
        position += count;
        return count;
      }
      blocked.countDown();
      try {
        unblock.await();
      } catch (InterruptedException _) {
        Thread.currentThread().interrupt();
      }
      if (failOnUnblock.get()) {
        throw new IOException("stream closed");
      }
      return -1;
    }

    @Override
    public void close() {
      // A blocked read of standard input is not woken by closing it.
    }
  }

  /**
   * Asserts {@code condition} holds for a short window: nothing signals that something did not
   * happen, so stray work gets that long to surface.
   */
  private static void staysTrue(Callable<Boolean> condition) {
    await().during(QUIET).atMost(QUIET.plusSeconds(5)).until(condition);
  }

  @Nested
  class Closing {

    @Test
    void close_does_not_wait_for_a_request_that_ignores_interrupts() throws InterruptedException {
      StdioTransport transport = transport(new StdioSettings(MAX_BYTES, Duration.ofHours(1)));
      Thread reader = runInBackground(transport);
      in.line(request(1, "test/stubborn"));
      awaitQuietly(entered);

      transport.close();

      awaitEnd(reader);
    }

    @Test
    void close_cancels_in_flight_requests_itself_when_the_reader_stays_blocked()
        throws InterruptedException {
      StuckInput stuck = new StuckInput(request(1, "test/block"));
      StdioTransport transport =
          new StdioTransport(
              new ClewEngine(registry, null, ClewObservations.NOOP), WIRE, stuck, out, DEFAULTS);
      Thread reader = runInBackground(transport);
      awaitQuietly(entered);

      transport.close();

      awaitQuietly(cancelled);
      assertThat(sawCancelRequested).isTrue();
      stuck.unblock.countDown();
      awaitEnd(reader);
    }

    @Test
    void close_seals_the_output_itself_when_the_reader_stays_blocked() throws InterruptedException {
      StuckInput stuck = new StuckInput(request(1, "test/stubborn"));
      StdioTransport transport =
          new StdioTransport(
              new ClewEngine(registry, null, ClewObservations.NOOP), WIRE, stuck, out, DEFAULTS);
      Thread reader = runInBackground(transport);
      awaitQuietly(entered);

      transport.close();
      release.countDown();
      staysTrue(() -> out.lines().isEmpty());
      stuck.unblock.countDown();
      awaitEnd(reader);
    }

    @Test
    void a_second_close_cancels_nothing_again() throws InterruptedException {
      StuckInput stuck = new StuckInput(request(1, "test/stubborn"));
      StdioTransport transport =
          new StdioTransport(
              new ClewEngine(registry, null, ClewObservations.NOOP), WIRE, stuck, out, DEFAULTS);
      Thread reader = runInBackground(transport);
      awaitQuietly(entered);
      // Past its look at whether the transport is closed, or it would cancel the request too.
      awaitQuietly(stuck.blocked);

      transport.close();
      transport.close();

      assertThat(
              logs.list.stream()
                  .filter(e -> e.getFormattedMessage().startsWith("Cancelled request on"))
                  .count())
          .isEqualTo(1);
      stuck.unblock.countDown();
      awaitEnd(reader);
    }

    @Test
    void a_request_read_after_close_answers_nothing() throws InterruptedException {
      StuckInput stuck = new StuckInput(request(1, "test/block"));
      StdioTransport transport =
          new StdioTransport(
              new ClewEngine(registry, null, ClewObservations.NOOP), WIRE, stuck, out, DEFAULTS);
      Thread reader = runInBackground(transport);
      awaitQuietly(entered);
      transport.close();
      release.countDown();
      staysTrue(() -> out.lines().isEmpty());
      stuck.unblock.countDown();
      awaitEnd(reader);
    }

    @Test
    void a_read_that_fails_while_closing_is_not_a_warning() throws InterruptedException {
      StuckInput stuck = new StuckInput(request(1, "test/echo")).failingOnceUnblocked();
      StdioTransport transport =
          new StdioTransport(
              new ClewEngine(registry, null, ClewObservations.NOOP), WIRE, stuck, out, DEFAULTS);
      Thread reader = runInBackground(transport);
      awaitQuietly(stuck.blocked);
      transport.close();

      stuck.unblock.countDown();

      awaitEnd(reader);
      assertThat(logged(Level.WARN, "Reading the input failed")).isFalse();
    }

    @Test
    void a_read_that_fails_without_close_is_a_warning() throws InterruptedException {
      StuckInput stuck = new StuckInput(request(1, "test/echo")).failingOnceUnblocked();
      stuck.unblock.countDown();

      new StdioTransport(
              new ClewEngine(registry, null, ClewObservations.NOOP), WIRE, stuck, out, DEFAULTS)
          .run();

      assertThat(logged(Level.WARN, "Reading the input failed")).isTrue();
    }

    @Test
    void a_closed_transport_reads_nothing() {
      in.line(request(1, "test/block")).end();
      StdioTransport transport = transport();

      transport.close();
      transport.run();
      staysTrue(() -> entered.getCount() == 1);
    }

    @Test
    void a_read_that_fails_after_close_is_not_a_warning() throws InterruptedException {
      InputStream failing =
          new InputStream() {
            @Override
            public int read() throws IOException {
              throw new IOException("stream closed");
            }
          };
      StdioTransport transport =
          new StdioTransport(
              new ClewEngine(registry, null, ClewObservations.NOOP), WIRE, failing, out, DEFAULTS);
      transport.close();

      transport.run();

      assertThat(logged(Level.WARN, "Reading the input failed")).isFalse();
    }

    @Test
    void a_cancelled_request_that_fails_is_not_an_error() throws InterruptedException {
      StdioTransport transport = transport();
      Thread reader = runInBackground(transport);
      in.line(request(1, "test/block"));
      awaitQuietly(entered);

      transport.close();

      awaitEnd(reader);
      awaitQuietly(cancelled);
      await()
          .atMost(Duration.ofSeconds(10))
          .until(() -> logged(Level.DEBUG, "cancelled; no response sent"));
      staysTrue(() -> !logged(Level.ERROR, "Request thread for test/block failed"));
    }

    @Test
    void an_interrupted_reader_stays_interrupted() throws InterruptedException {
      AtomicBoolean interrupted = new AtomicBoolean();
      StdioTransport transport = transport(new StdioSettings(MAX_BYTES, Duration.ofHours(1)));
      Thread reader =
          Thread.ofPlatform()
              .name("stdio-reader")
              .start(() -> {
                transport.run();
                interrupted.set(Thread.currentThread().isInterrupted());
              });
      in.line(request(1, "test/block")).end();
      awaitQuietly(entered);
      awaitQuietly(in.ended);

      reader.interrupt();

      awaitEnd(reader);
      assertThat(interrupted).isTrue();
    }
  }

  @Nested
  class Lines_that_are_not_requests {

    @Test
    void a_line_of_carriage_returns_spaces_and_tabs_is_blank() {
      in.send("\r \t\n").line(request(1, "test/echo")).end();

      transport().run();

      assertThat(outputLines()).singleElement().extracting(r -> r.path("id").asInt()).isEqualTo(1);
    }

    @Test
    void a_message_with_a_method_is_not_a_response_whatever_else_it_has() {
      in.line("{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"test/echo\",\"result\":{}}").end();

      transport().run();

      assertThat(outputLines()).singleElement().extracting(r -> r.path("id").asInt()).isEqualTo(5);
    }

    @Test
    void a_message_without_a_method_result_or_error_is_an_invalid_request() {
      in.line("{\"jsonrpc\":\"2.0\",\"id\":5}").end();

      transport().run();

      assertThat(outputLines())
          .singleElement()
          .satisfies(r ->
              assertThat(r.path("error").path("code").asInt())
                  .isEqualTo(ErrorCodes.INVALID_REQUEST));
    }

    @Test
    void an_array_is_not_a_response() {
      in.line("[{\"jsonrpc\":\"2.0\",\"id\":5,\"result\":{}}]").end();

      transport().run();

      assertThat(outputLines())
          .singleElement()
          .satisfies(r ->
              assertThat(r.path("error").path("code").asInt())
                  .isEqualTo(ErrorCodes.INVALID_REQUEST));
    }
  }

  @Nested
  class Errors_that_end_the_request_thread {

    @BeforeEach
    void registerBroken() {
      registry
          .register(
              "test/broken",
              (params, ctx, sink) -> {
                throw new Broken();
              })
          .register(
              "test/progress-then-broken",
              (params, ctx, sink) -> {
                progress(params, sink);
                throw new Broken();
              })
          .register(
              "test/block-then-broken",
              (params, ctx, sink) -> {
                try {
                  return block(sink);
                } catch (IllegalStateException _) {
                  throw new Broken();
                }
              });
    }

    /** Awaitility would rethrow the Error, which reaches the JVM's default handler. */
    private static ConditionFactory awaitDespiteErrors() {
      return await().dontCatchUncaughtExceptions();
    }

    /** Waits for the request's thread to end, after which it cannot log again. */
    private void assertLoggedOnce(String method) throws InterruptedException {
      awaitDespiteErrors()
          .until(() -> logged(Level.ERROR, "Request thread for " + method + " failed"));
      Broken error = (Broken) ((ThrowableProxy) onlyWarning().getThrowableProxy()).getThrowable();
      awaitEnd(error.thread);
      onlyWarning();
    }

    /** The one event at WARN or above; more or none fail the test. */
    private ILoggingEvent onlyWarning() {
      synchronized (logs) {
        return assertThat(logs.list)
            .filteredOn(event -> event.getLevel().isGreaterOrEqual(Level.WARN))
            .singleElement()
            .actual();
      }
    }

    private static void assertInternalError(JsonNode answer) {
      assertThat(answer.path("id").asInt()).isEqualTo(1);
      assertThat(answer.path("error"))
          .hasToString("{\"code\":-32603,\"message\":\"Internal error\"}");
    }

    @Test
    void the_client_gets_one_internal_error_and_the_next_request_works()
        throws InterruptedException {
      in.line(request(1, "test/broken"));
      Thread reader = runInBackground(transport());
      awaitDespiteErrors().until(() -> out.lines().size() == 1);
      in.line(request(2, "test/echo")).end();
      awaitDespiteErrors().until(() -> !reader.isAlive());

      assertThat(outputLines()).hasSize(2);
      assertInternalError(outputLines().get(0));
      assertThat(outputLines().get(1).path("result").path("ok").asBoolean()).isTrue();
      assertLoggedOnce("test/broken");
    }

    @Test
    void after_a_notification_the_internal_error_is_the_last_line() throws InterruptedException {
      in.line(request(1, "test/progress-then-broken", WIRE.createObjectNode().put("count", 1)))
          .end();

      transport().run();

      assertThat(outputLines()).hasSize(2);
      assertThat(outputLines().get(0).path("method").asString())
          .isEqualTo("notifications/progress");
      assertInternalError(outputLines().get(1));
      assertLoggedOnce("test/progress-then-broken");
    }

    @Test
    void after_the_response_nothing_more_is_sent() throws InterruptedException {
      ObservationRegistry observations = ObservationRegistry.create();
      observations
          .observationConfig()
          .observationHandler(
              new ObservationHandler<>() {
                @Override
                public void onStop(Observation.Context context) {
                  throw new Broken();
                }

                @Override
                public boolean supportsContext(Observation.Context context) {
                  return true;
                }
              });
      in.line(request(1, "test/echo")).end();

      new StdioTransport(
              new ClewEngine(registry, null, new ClewObservations(observations)),
              WIRE,
              in,
              out,
              DEFAULTS)
          .run();

      assertThat(outputLines())
          .singleElement()
          .satisfies(response -> assertThat(response.has("result")).isTrue());
      assertLoggedOnce("test/echo");
    }

    @Test
    void a_cancelled_request_is_not_answered() throws InterruptedException {
      StdioTransport transport = transport();
      Thread reader = runInBackground(transport);
      in.line(request(1, "test/block-then-broken"));
      awaitQuietly(entered);

      transport.close();

      awaitEnd(reader);
      assertLoggedOnce("test/block-then-broken");
      assertThat(out.lines()).isEmpty();
    }

    @Test
    void the_error_still_reaches_the_jvms_default_handler() throws InterruptedException {
      BlockingQueue<Throwable> uncaught = new LinkedBlockingQueue<>();
      Thread.UncaughtExceptionHandler original = Thread.getDefaultUncaughtExceptionHandler();
      Thread.setDefaultUncaughtExceptionHandler((_, thrown) -> uncaught.add(thrown));
      try {
        in.line(request(1, "test/broken")).end();

        transport().run();

        assertThat(uncaught.poll(5, TimeUnit.SECONDS)).isInstanceOf(Broken.class);
      } finally {
        Thread.setDefaultUncaughtExceptionHandler(original);
      }
    }

    @Test
    void the_error_reaches_the_jvms_default_handler_even_if_logging_fails()
        throws InterruptedException {
      AppenderBase<ILoggingEvent> failing =
          new AppenderBase<>() {
            @Override
            protected void append(ILoggingEvent event) {
              throw new AssertionError("no memory to log with");
            }
          };
      failing.start();
      clewLogger.addAppender(failing);
      try {
        the_error_still_reaches_the_jvms_default_handler();
      } finally {
        clewLogger.detachAppender(failing);
      }
    }
  }

  @Nested
  class A_failure_after_the_response {

    @Test
    void is_logged_without_a_second_response() {
      ObservationRegistry observations = ObservationRegistry.create();
      observations
          .observationConfig()
          .observationHandler(
              new ObservationHandler<>() {
                @Override
                public void onStop(Observation.Context context) {
                  throw new IllegalStateException("the tracer is down");
                }

                @Override
                public boolean supportsContext(Observation.Context context) {
                  return true;
                }
              });
      in.line(request(1, "test/echo")).end();

      new StdioTransport(
              new ClewEngine(registry, null, new ClewObservations(observations)),
              WIRE,
              in,
              out,
              DEFAULTS)
          .run();

      assertThat(outputLines()).hasSize(1);
      assertThat(logged(Level.ERROR, "Request thread for test/echo failed")).isTrue();
    }
  }
}
