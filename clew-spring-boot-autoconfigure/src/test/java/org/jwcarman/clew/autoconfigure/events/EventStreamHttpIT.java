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
import static org.awaitility.Awaitility.await;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.ObservationView;
import io.micrometer.observation.contextpropagation.ObservationThreadLocalAccessor;
import io.micrometer.tracing.Tracer;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewClaims;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.event.ClewEventAccess;
import org.jwcarman.clew.api.event.ClewEventContext;
import org.jwcarman.clew.api.event.ClewEventPredicate;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.autoconfigure.LogCapture;
import org.jwcarman.clew.autoconfigure.events.wire.WireApp;
import org.jwcarman.clew.autoconfigure.events.wire.WireApp.ByCarrier;
import org.jwcarman.clew.autoconfigure.events.wire.WireApp.ParcelDelayed;
import org.jwcarman.clew.engine.event.EventStore;
import org.jwcarman.clew.http.ClewIdentityResolver;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.slf4j.bridge.SLF4JBridgeHandler;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Event streams of a whole application over real sockets: how they end, what they hold on to, and
 * what the clients see. Each test starts its own server, since some stop it.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EventStreamHttpIT {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String EVENT = "parcel_delayed";
  private static final String META = "io.modelcontextprotocol/";

  /** Long enough for a slow machine, and shorter than any timeout that would hide a hang. */
  private static final Duration PROMPTLY = Duration.ofSeconds(10);

  static {
    // Tomcat logs through java.util.logging; route it to logback, where the test config mutes it.
    SLF4JBridgeHandler.removeHandlersForRootLogger();
    SLF4JBridgeHandler.install();
  }

  /** Tells callers apart by a header, and has a tool that only a timeout ends. */
  @Configuration(proxyBeanMethods = false)
  static class Extras {

    @Bean
    ClewIdentityResolver identities() {
      return request ->
          Optional.ofNullable(request.getHeader("X-User"))
              .map(user -> new ClewIdentity(null, user, ClewClaims.NONE))
              .orElse(ClewIdentity.ANONYMOUS);
    }

    @Bean
    Blocker blocker() {
      return new Blocker();
    }

    @Bean
    Observed observed(ObservationRegistry registry, Tracer tracer) {
      return new Observed(registry, tracer);
    }

    @Bean
    ClewEventAccess<ParcelDelayed, ByCarrier> parcelAccess(Observed observed) {
      return new ClewEventAccess<>() {
        @Override
        public boolean allows(ByCarrier subscription, ClewEventContext ctx) {
          observed.note("access");
          return true;
        }
      };
    }

    @Bean
    ClewEventPredicate<ParcelDelayed, ByCarrier> parcelPredicate(Observed observed) {
      return new ClewEventPredicate<>() {
        @Override
        public boolean accepts(ParcelDelayed event, ByCarrier subscription, ClewEventContext ctx) {
          observed.note("predicate");
          return true;
        }
      };
    }
  }

  /** What the application's beans are called in: what they observe would be under it. */
  private static final class Observed {

    private final List<String> calls = new CopyOnWriteArrayList<>();
    private final ObservationRegistry registry;
    private final Tracer tracer;

    Observed(ObservationRegistry registry, Tracer tracer) {
      this.registry = registry;
      this.tracer = tracer;
    }

    void note(String bean) {
      Observation current = registry.getCurrentObservation();
      List<String> names = new ArrayList<>();
      ObservationView next = current;
      while (next != null) {
        names.add(next.getContextView().getName());
        next = next.getContextView().getParentObservation();
      }
      calls.add(bean + " in " + names + (tracer.currentSpan() == null ? "" : ", traced"));
    }
  }

  /** A tool that blocks until its request is cancelled. */
  public static class Blocker {
    @ClewTool(description = "Blocks")
    public String block() throws InterruptedException {
      new CountDownLatch(1).await();
      return "never";
    }
  }

  private final List<Client> clients = new ArrayList<>();
  private ConfigurableApplicationContext server;

  @AfterEach
  void stop() throws IOException {
    for (Client client : clients) {
      client.close();
    }
    server.close();
  }

  private void serve(String... properties) {
    server =
        new SpringApplicationBuilder(WireApp.class, Extras.class)
            .registerShutdownHook(false)
            .properties(
                "spring.main.banner-mode=off",
                "spring.main.log-startup-info=false",
                "server.address=127.0.0.1",
                "server.port=0",
                "clew.stdio.enabled=false",
                "clew.tasks.store=memory",
                "clew.events.store=memory",
                "clew.events.enabled=true",
                "clew.events.push.read-interval=20ms")
            .properties(properties)
            .run();
  }

  private void publish(String parcel, String note) {
    server.publishEvent(new ParcelDelayed(parcel, "acme", Optional.of(note)));
  }

  private void publish(String parcel) {
    publish(parcel, "snow");
  }

  /** One request on a connection of its own. */
  private final class Client {

    private final Socket socket = new Socket();
    private final BufferedReader lines;

    /** Sends the request; {@code receiveBuffer} is how much its machine takes unread. */
    Client(String method, ObjectNode params, String user, int receiveBuffer) throws IOException {
      clients.add(this);
      socket.setReceiveBufferSize(receiveBuffer);
      socket.setSoTimeout((int) PROMPTLY.toMillis());
      int port = server.getEnvironment().getRequiredProperty("local.server.port", Integer.class);
      socket.connect(new InetSocketAddress("127.0.0.1", port));
      ObjectNode meta = params.putObject("_meta");
      meta.put(META + "protocolVersion", ProtocolVersion.CURRENT);
      meta.putObject(META + "clientCapabilities")
          .putObject("extensions")
          .putObject(META + "events");
      ObjectNode message = JSON.createObjectNode().put("jsonrpc", "2.0").put("id", 7);
      message.put("method", method).set("params", params);
      byte[] body = message.toString().getBytes(StandardCharsets.UTF_8);
      List<String> head =
          new ArrayList<>(
              List.of(
                  "POST /mcp HTTP/1.1",
                  "Host: 127.0.0.1:" + port,
                  "Connection: close",
                  "Content-Type: application/json",
                  "Accept: application/json, text/event-stream",
                  "MCP-Protocol-Version: " + ProtocolVersion.CURRENT,
                  "Mcp-Method: " + method,
                  "Mcp-Name: " + params.required("name").stringValue(),
                  "Content-Length: " + body.length));
      if (user != null) {
        head.add("X-User: " + user);
      }
      OutputStream out = socket.getOutputStream();
      out.write((String.join("\r\n", head) + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
      out.write(body);
      out.flush();
      lines =
          new BufferedReader(
              new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
    }

    /** Returns the next message, of an event stream or the only one of a JSON response. */
    JsonNode next() throws IOException {
      String line = lines.readLine();
      while (line != null && !line.startsWith("data: ") && !line.startsWith("{")) {
        line = lines.readLine();
      }
      assertThat(line).as("a message before the end of the response").isNotNull();
      return JSON.readTree(line.startsWith("data: ") ? line.substring(6) : line);
    }

    /** Returns the next message's params, which must be of this kind. */
    JsonNode next(String kind) throws IOException {
      JsonNode message = next();
      assertThat(message.path("method").asString(message.toString()))
          .isEqualTo("notifications/events/" + kind);
      return message.required("params");
    }

    String nextParcel() throws IOException {
      return next("event").required("data").required("parcel").stringValue();
    }

    String status() throws IOException {
      return lines.readLine();
    }

    void assertEnded() throws IOException {
      assertThat(next().required("result").required("resultType").stringValue())
          .isEqualTo("complete");
      assertThat(lines.lines().filter(line -> line.startsWith("data: "))).isEmpty();
    }

    /** Leaves without a word: the server's next write fails. */
    void vanish() throws IOException {
      socket.setSoLinger(true, 0);
      socket.close();
    }

    void close() throws IOException {
      socket.close();
    }
  }

  private static ObjectNode params(String cursor) {
    return JSON.createObjectNode().put("name", EVENT).put("cursor", cursor);
  }

  private Client stream(String cursor, String user) throws IOException {
    return new Client("events/stream", params(cursor), user, 65_536);
  }

  private Client openStream(String cursor) throws IOException {
    Client client = stream(cursor, null);
    client.next("active");
    return client;
  }

  private JsonNode poll(String cursor) throws IOException {
    return new Client("events/poll", params(cursor), null, 65_536).next().required("result");
  }

  /** Has a client that never reads, whose stream is stuck in a write. */
  private void stall() throws IOException {
    new Client("events/stream", params(null), null, 4_096);
    await().until(() -> open() == 1);
    for (int i = 0; i < 20; i++) {
      publish("big-" + i, "x".repeat(1_000_000));
    }
  }

  private double open() {
    return server.getBean(MeterRegistry.class).find("clew.event.streams").gauges().stream()
        .mapToDouble(Gauge::value)
        .sum();
  }

  private static void assertExhausted(JsonNode response, String limit) {
    JsonNode error = response.required("error");
    assertThat(error.required("code").intValue()).isEqualTo(-32025);
    assertThat(error.required("data").required("limit").stringValue()).isEqualTo(limit);
    assertThat(error.required("data").required("max").intValue()).isEqualTo(1);
  }

  private static Duration took(Runnable action) {
    long start = System.nanoTime();
    action.run();
    return Duration.ofNanos(System.nanoTime() - start);
  }

  // ---------------------------------------------------------------- tests

  @Test
  void events_reach_the_client_as_they_are_published() throws Exception {
    serve();
    Client client = openStream(null);

    publish("p-1");
    assertThat(client.nextParcel()).isEqualTo("p-1");
    publish("p-2");
    assertThat(client.nextParcel()).isEqualTo("p-2");
  }

  /**
   * Has a client come back that has missed two events, which the store has lost, while another
   * stream keeps the node's memory. The reader has read each event by itself.
   *
   * @return whether the client is told of a gap
   */
  private boolean truncatedAfterTheStoreLostTwo() throws IOException {
    Client staying = stream(null, null);
    String start = staying.next("active").required("cursor").stringValue();
    publish("p-1");
    assertThat(staying.nextParcel()).isEqualTo("p-1");
    publish("p-2");
    assertThat(staying.nextParcel()).isEqualTo("p-2");
    server.getBean(EventStore.class).trim(EVENT, Instant.now().plusSeconds(60));
    return stream(start, null).next("active").required("truncated").booleanValue();
  }

  @Test
  void a_client_that_comes_back_is_served_from_memory() throws Exception {
    serve();

    assertThat(truncatedAfterTheStoreLostTwo()).isFalse();
    assertThat(clients.getLast().nextParcel()).isEqualTo("p-1");
    assertThat(clients.getLast().nextParcel()).isEqualTo("p-2");
  }

  @Test
  void with_a_buffer_size_of_zero_only_what_was_read_last_is_in_memory() throws Exception {
    serve("clew.events.push.buffer-size=0");

    assertThat(truncatedAfterTheStoreLostTwo()).isTrue();
  }

  @Test
  void a_client_that_leaves_gives_its_place_back() throws Exception {
    serve("clew.events.push.max-streams=1");
    Client first = openStream(null);
    assertExhausted(stream(null, null).next(), "streams");

    first.vanish();

    await()
        .until(() -> {
          publish("noticed");
          return stream(null, null).next().has("method");
        });
  }

  @Test
  void a_caller_that_leaves_gets_its_own_place_back() throws Exception {
    serve("clew.events.push.max-streams-per-caller=1");
    Client ada = stream(null, "ada");
    ada.next("active");
    assertExhausted(stream(null, "ada").next(), "streamsPerCaller");
    stream(null, "bob").next("active");

    ada.vanish();

    await()
        .until(() -> {
          publish("noticed");
          return stream(null, "ada").next().has("method");
        });
  }

  @Test
  void a_stream_outlives_the_request_timeout_and_a_call_does_not() throws Exception {
    serve("clew.http.request-timeout=500ms");
    Client client = openStream(null);

    for (int i = 0; i < 3; i++) {
      Client call =
          new Client("tools/call", JSON.createObjectNode().put("name", "block"), null, 65_536);
      assertThat(call.status()).startsWith("HTTP/1.1 503");
    }
    publish("late");

    assertThat(client.nextParcel()).isEqualTo("late");
  }

  @Test
  void a_client_goes_from_poll_to_stream_and_back() throws Exception {
    serve();
    String start = poll(null).required("cursor").stringValue();
    publish("p-1");

    Client client = stream(start, null);
    assertThat(client.next("active").required("truncated").booleanValue()).isFalse();
    JsonNode first = client.next("event");
    assertThat(first.required("data").required("parcel").stringValue()).isEqualTo("p-1");
    client.vanish();
    publish("p-2");

    JsonNode polled = poll(first.required("cursor").stringValue());
    assertThat(polled.required("truncated").booleanValue()).isFalse();
    assertThat(polled.required("events").valueStream())
        .extracting(event -> event.required("data").required("parcel").stringValue())
        .containsExactly("p-2");
    publish("p-3");
    Client again = openStream(polled.required("cursor").stringValue());
    assertThat(again.nextParcel()).isEqualTo("p-3");
  }

  @Test
  void an_open_stream_is_no_long_request() throws Exception {
    serve();
    openStream(null);
    MeterRegistry meters = server.getBean(MeterRegistry.class);

    assertThat(
            meters
                .get("mcp.server.operation.duration")
                .tags("mcp.method.name", "events/stream", "clew.event.name", EVENT)
                .timer()
                .count())
        .isEqualTo(1);
    assertThat(meters.find("mcp.server.operation.duration.active").longTaskTimers())
        .allSatisfy(running -> assertThat(running.activeTasks()).isZero());
    assertThat(open()).isEqualTo(1);
  }

  /** Else a trace would collect all that the beans and the store do while the stream is open. */
  @Test
  void what_runs_in_an_open_stream_is_not_under_its_http_request() throws Exception {
    serve();
    Observed observed = server.getBean(Observed.class);
    String start = poll(null).required("cursor").stringValue();
    publish("p-1");
    poll(start);
    String request = " in [mcp.server.operation.duration, http.server.requests], traced";
    assertThat(observed.calls)
        .contains("access" + request, "predicate" + request)
        .allMatch(call -> call.endsWith(request));

    Client client =
        new Client("events/stream", params(null).put("heartbeatMs", 5_000), null, 65_536);
    client.next("active");
    observed.calls.clear();
    publish("p-2");
    assertThat(client.nextParcel()).isEqualTo("p-2");
    await().atMost(PROMPTLY).until(() -> observed.calls.size() == 2);

    assertThat(observed.calls).containsExactly("predicate in []", "access in []");
    // It warns when a thread closes its scopes in the wrong order.
    assertThat(LogCapture.capture(ObservationThreadLocalAccessor.class, Level.WARN, server::close))
        .isEmpty();
  }

  @Test
  void a_client_that_does_not_read_does_not_delay_another() throws Exception {
    serve();
    stall();
    Client reading = openStream(null);

    for (int i = 0; i < 20; i++) {
      publish("p-" + i);
      assertThat(reading.nextParcel()).isEqualTo("p-" + i);
    }
    assertThat(open()).isEqualTo(2);
  }

  @Test
  void a_client_that_never_reads_loses_its_stream_after_the_connection_timeout() throws Exception {
    serve("server.tomcat.connection-timeout=1s");
    stall();

    await().atMost(PROMPTLY).until(() -> open() == 0);
  }

  /** What happens to open streams when the server stops. */
  @Nested
  class Shutdown {

    @Test
    void a_graceful_stop_ends_streams_with_their_result_in_moments() throws Exception {
      serve("server.shutdown=graceful");
      Client one = openStream(null);
      Client two = openStream(null);

      assertThat(took(server::close)).isLessThan(Duration.ofSeconds(5));

      one.assertEnded();
      two.assertEnded();
    }

    /**
     * No server can take a blocked write back, so the stop goes on without it: after the grace that
     * the streams have, and Spring's own limit for each phase, 30 seconds unless it is set.
     */
    @Test
    void a_client_that_does_not_read_delays_only_the_end_of_a_graceful_stop() throws Exception {
      serve("server.shutdown=graceful", "spring.lifecycle.timeout-per-shutdown-phase=1s");
      stall();
      Client reading = openStream(null);

      Thread stopping = Thread.ofVirtual().start(server::close);

      reading.assertEnded();
      assertThat(stopping.isAlive()).isTrue();
      assertThat(stopping.join(Duration.ofSeconds(60))).isTrue();
    }

    @Test
    void an_immediate_stop_ends_every_connection_in_moments() throws Exception {
      serve("server.shutdown=immediate");
      List<Client> open = new ArrayList<>();
      for (int i = 0; i < 50; i++) {
        open.add(openStream(null));
      }

      assertThat(took(server::close)).isLessThan(Duration.ofSeconds(5));

      // The results are on their way when the web server stops, and it does not wait for them.
      for (Client client : open) {
        assertThat(client.lines.lines().filter(line -> line.startsWith("data: ")))
            .hasSizeLessThanOrEqualTo(1)
            .allSatisfy(line -> assertThat(line).contains("\"resultType\":\"complete\""));
      }
    }

    /** Tomcat warns of each thread that has its class loader when the application stops. */
    @Test
    void a_stop_leaves_no_thread_of_the_streams_behind() throws Exception {
      serve();
      Client client = openStream(null);
      publish("p-1");
      assertThat(client.nextParcel()).isEqualTo("p-1");

      List<ILoggingEvent> warnings =
          LogCapture.capture(
              "org.apache.catalina.loader.WebappClassLoaderBase", Level.WARN, server::close);

      assertThat(warnings)
          .extracting(ILoggingEvent::getFormattedMessage)
          .noneMatch(warning -> warning.contains("ForkJoinPool"));
    }
  }
}
