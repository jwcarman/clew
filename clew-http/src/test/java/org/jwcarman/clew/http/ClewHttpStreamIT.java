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
package org.jwcarman.clew.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.ResponseSink;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.slf4j.bridge.SLF4JBridgeHandler;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.tomcat.autoconfigure.servlet.TomcatServletWebServerAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.context.annotation.Bean;
import tools.jackson.databind.JsonNode;

/** Kept-open requests over real sockets, with a request timeout much shorter than they live. */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.main.banner-mode=off",
      "spring.main.log-startup-info=false",
      "server.address=127.0.0.1"
    })
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewHttpStreamIT {

  private static final Duration REQUEST_TIMEOUT = Duration.ofMillis(300);
  private static final Map<String, Probe> PROBES = new ConcurrentHashMap<>();

  static {
    // Tomcat logs through java.util.logging; route it to logback, where the test config mutes it.
    SLF4JBridgeHandler.removeHandlersForRootLogger();
    SLF4JBridgeHandler.install();
  }

  /** What one request's handler is told to do, and what it reports back. */
  private static final class Probe {
    private final boolean keepOpen;
    private final int bytes;
    private final long startNanos = System.nanoTime();
    private final CountDownLatch finish = new CountDownLatch(1);
    private final CountDownLatch done = new CountDownLatch(1);
    private final AtomicInteger sent = new AtomicInteger();
    private final AtomicBoolean cancelled = new AtomicBoolean();

    Probe(boolean keepOpen, int bytes) {
      this.keepOpen = keepOpen;
      this.bytes = bytes;
    }

    boolean olderThan(Duration age) {
      return System.nanoTime() - startNanos > age.toNanos();
    }

    boolean isDone() {
      return done.getCount() == 0;
    }
  }

  /** An embedded Tomcat and Spring MVC around the controller. */
  @SpringBootConfiguration
  @ImportAutoConfiguration({
    TomcatServletWebServerAutoConfiguration.class,
    DispatcherServletAutoConfiguration.class,
    WebMvcAutoConfiguration.class
  })
  static class App {

    @Bean
    ClewEngine engine() {
      return TestEngines.create(methods -> {
        methods.register("test/stream", App::stream);
        methods.register("test/silent", App::silent);
      });
    }

    /** Sends a notification every 20 ms until it is told to finish or its client has gone. */
    private static JsonNode stream(JsonNode params, RequestContext ctx, ResponseSink sink) {
      Probe probe = PROBES.get(params.path("probe").asString());
      JsonNode payload = TestEngines.JSON.createObjectNode().put("pad", "x".repeat(probe.bytes));
      if (probe.keepOpen) {
        sink.keepOpen();
      }
      try {
        do {
          sink.notify(new JsonRpcNotification("notifications/progress", payload));
          probe.sent.incrementAndGet();
        } while (!sink.cancelRequested() && !probe.finish.await(20, TimeUnit.MILLISECONDS));
      } catch (InterruptedException _) {
        Thread.currentThread().interrupt();
      } finally {
        probe.cancelled.set(sink.cancelRequested());
        probe.done.countDown();
      }
      return TestEngines.JSON.readTree("{\"finished\":true}");
    }

    /** Asks to be kept open, but sends nothing. */
    private static JsonNode silent(JsonNode params, RequestContext ctx, ResponseSink sink) {
      Probe probe = PROBES.get(params.path("probe").asString());
      sink.keepOpen();
      try {
        probe.finish.await();
      } catch (InterruptedException _) {
        Thread.currentThread().interrupt();
      } finally {
        probe.cancelled.set(sink.cancelRequested());
        probe.done.countDown();
      }
      return TestEngines.JSON.readTree("{}");
    }

    @Bean
    JsonRpcCodec codec() {
      return new JsonRpcCodec(TestEngines.JSON);
    }

    @Bean
    ClewHttpController controller(ClewEngine engine, JsonRpcCodec codec) {
      return new ClewHttpController(
          engine,
          codec,
          new ClewHttpSettings(List.of(), 1024, REQUEST_TIMEOUT),
          ClewIdentityResolver.fromUserPrincipal());
    }
  }

  @LocalServerPort private int port;

  private static Probe probe(String name, boolean keepOpen, int bytes) {
    Probe probe = new Probe(keepOpen, bytes);
    PROBES.put(name, probe);
    return probe;
  }

  private Socket call(String method, String probe) throws IOException {
    Socket socket = new Socket("127.0.0.1", port);
    socket.setSoTimeout(10_000);
    byte[] body =
        """
        {"jsonrpc":"2.0","id":1,"method":"%s","params":{"probe":"%s","_meta":{\
        "io.modelcontextprotocol/protocolVersion":"%s",\
        "io.modelcontextprotocol/clientCapabilities":{}}}}\
        """
            .formatted(method, probe, ProtocolVersion.CURRENT)
            .getBytes(StandardCharsets.UTF_8);
    String head =
        String.join(
            "\r\n",
            "POST /mcp HTTP/1.1",
            "Host: 127.0.0.1:" + port,
            "Content-Type: application/json",
            "Accept: application/json, text/event-stream",
            "MCP-Protocol-Version: " + ProtocolVersion.CURRENT,
            "Mcp-Method: " + method,
            "Connection: close",
            "Content-Length: " + body.length,
            "",
            "");
    OutputStream out = socket.getOutputStream();
    out.write(head.getBytes(StandardCharsets.US_ASCII));
    out.write(body);
    out.flush();
    return socket;
  }

  private static String readAll(Socket socket) throws IOException {
    return new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
  }

  @Test
  void a_stream_outlives_the_request_timeout() throws Exception {
    Probe probe = probe("outlives", true, 1);

    try (Socket socket = call("test/stream", "outlives")) {
      await().until(() -> probe.isDone() || probe.olderThan(REQUEST_TIMEOUT.multipliedBy(4)));
      probe.finish.countDown();

      assertThat(readAll(socket)).startsWith("HTTP/1.1 200 ").contains("\"finished\":true");
      assertThat(probe.cancelled).isFalse();
    }
  }

  @Test
  void a_streaming_request_that_is_not_kept_open_still_times_out() throws Exception {
    Probe probe = probe("limited", false, 1);

    try (Socket socket = call("test/stream", "limited")) {
      await().until(probe::isDone);

      assertThat(probe.cancelled).isTrue();
      assertThat(readAll(socket)).doesNotContain("finished");
    }
  }

  @Test
  void the_limit_applies_until_the_first_notification() throws Exception {
    Probe probe = probe("silent", true, 1);

    try (Socket socket = call("test/silent", "silent")) {
      assertThat(readAll(socket)).startsWith("HTTP/1.1 503 ");
    }

    await().until(probe::isDone);
    assertThat(probe.cancelled).isTrue();
  }

  @Test
  void a_client_that_vanishes_is_released_at_the_next_write() throws Exception {
    Probe probe = probe("vanishes", true, 1);

    try (Socket socket = call("test/stream", "vanishes")) {
      // Reset on close, so the server's next write fails at once.
      socket.setSoLinger(true, 0);
      await().until(() -> probe.sent.get() > 0);
    }

    await().until(probe::isDone);
    assertThat(probe.cancelled).isTrue();
  }

  @Test
  void a_client_that_stops_reading_does_not_delay_another() throws Exception {
    Probe stalled = probe("stalled", true, 1_000_000);
    Probe reading = probe("reading", true, 1);

    try (Socket neverRead = call("test/stream", "stalled")) {
      neverRead.setSoLinger(true, 0);
      // Its count stands still once a write waits for the client.
      AtomicInteger last = new AtomicInteger(-1);
      await()
          .pollInterval(Duration.ofMillis(500))
          .until(() -> last.getAndSet(stalled.sent.get()) == stalled.sent.get());

      try (Socket socket = call("test/stream", "reading");
          BufferedReader lines =
              new BufferedReader(
                  new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))) {
        long events = lines.lines().filter(line -> line.startsWith("data:")).limit(20).count();
        reading.finish.countDown();

        assertThat(events).isEqualTo(20);
        assertThat(stalled.isDone()).isFalse();
      }
    }

    await().until(stalled::isDone);
  }
}
