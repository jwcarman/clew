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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.ResponseSink;
import org.jwcarman.clew.engine.handler.internal.HandlerContext;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.slf4j.LoggerFactory;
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

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.main.banner-mode=off",
      "spring.main.log-startup-info=false",
      "server.address=127.0.0.1"
    })
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewHttpTimeoutIT {

  private static final long TIMEOUT_SECONDS = 5;
  private static final Probe PROBE = new Probe();

  static {
    // Tomcat logs through java.util.logging; route it to logback, where the test config mutes it.
    SLF4JBridgeHandler.removeHandlersForRootLogger();
    SLF4JBridgeHandler.install();
  }

  /** What the blocking method reports back to the test. */
  static final class Probe {
    final CountDownLatch started = new CountDownLatch(1);
    final CountDownLatch release = new CountDownLatch(1);
    final CountDownLatch interrupted = new CountDownLatch(1);
    final CountDownLatch done = new CountDownLatch(1);
    final AtomicBoolean cancelledSeen = new AtomicBoolean();
  }

  /**
   * A minimal application with a 200 ms request timeout and a handler that never writes: only the
   * timeout can end the idle call.
   */
  @SpringBootConfiguration
  @ImportAutoConfiguration({
    TomcatServletWebServerAutoConfiguration.class,
    DispatcherServletAutoConfiguration.class,
    WebMvcAutoConfiguration.class
  })
  static class App {

    @Bean
    ClewEngine engine() {
      return TestEngines.create(methods -> methods.register("test/block", App::block));
    }

    private static JsonNode block(JsonNode params, RequestContext ctx, ResponseSink sink) {
      HandlerContext context =
          new HandlerContext(
              ClewIdentity.ANONYMOUS,
              null,
              sink,
              "test/block",
              TestEngines.JSON,
              TestEngines.REPLAY.ephemeral("test/block"));
      PROBE.started.countDown();
      try {
        if (PROBE.release.await(30, TimeUnit.SECONDS)) {
          return TestEngines.JSON.readTree("{}");
        }
        throw new IllegalStateException("never interrupted");
      } catch (InterruptedException e) {
        // Catching the interrupt cleared the flag; the context still reports the cancel.
        PROBE.cancelledSeen.set(context.isCancelled());
        PROBE.interrupted.countDown();
        Thread.currentThread().interrupt();
        throw new IllegalStateException("cancelled", e);
      } finally {
        PROBE.done.countDown();
      }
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
          new ClewHttpSettings(List.of(), 1024, Duration.ofMillis(200)),
          ClewIdentityResolver.fromUserPrincipal());
    }
  }

  @LocalServerPort private int port;

  private final Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

  @BeforeEach
  void capture_logs() {
    logs.start();
    root.addAppender(logs);
  }

  @AfterEach
  void release_capture() {
    root.detachAppender(logs);
    logs.stop();
  }

  private void send(Socket socket) throws IOException {
    String body =
        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"test/block\",\"params\":{\"_meta\":"
            + "{\"io.modelcontextprotocol/protocolVersion\":\""
            + ProtocolVersion.CURRENT
            + "\",\"io.modelcontextprotocol/clientCapabilities\":{}}}}";
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    String head =
        "POST /mcp HTTP/1.1\r\n"
            + "Host: 127.0.0.1:"
            + port
            + "\r\nContent-Type: application/json\r\n"
            + "Accept: application/json, text/event-stream\r\n"
            + "MCP-Protocol-Version: "
            + ProtocolVersion.CURRENT
            + "\r\nMcp-Method: test/block\r\n"
            + "Connection: close\r\n"
            + "Content-Length: "
            + bytes.length
            + "\r\n\r\n";
    OutputStream out = socket.getOutputStream();
    out.write(head.getBytes(StandardCharsets.US_ASCII));
    out.write(bytes);
    out.flush();
  }

  /** Reads the whole response; the request asked the server to close the connection after it. */
  private static String receive(Socket socket) throws IOException {
    socket.setSoTimeout((int) TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
    return new String(socket.getInputStream().readAllBytes(), StandardCharsets.US_ASCII);
  }

  @Nested
  class Request_timeout {

    @Test
    void request_timeout_interrupts_an_idle_handler_and_the_client_gets_503() throws Exception {
      String response;
      try (Socket socket = new Socket("127.0.0.1", port)) {
        send(socket);
        assertThat(PROBE.started.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
        response = receive(socket);
      }

      // Spring answers an async request that timed out with 503 Service Unavailable.
      assertThat(response).startsWith("HTTP/1.1 503 ");

      assertThat(PROBE.interrupted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
      assertThat(PROBE.done.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
      assertThat(PROBE.cancelledSeen).isTrue();
      assertThat(logs.list).noneMatch(event -> event.getLevel().isGreaterOrEqual(Level.WARN));
    }
  }
}
