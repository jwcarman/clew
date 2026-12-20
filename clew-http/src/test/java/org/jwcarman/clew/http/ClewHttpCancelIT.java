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
import ch.qos.logback.core.AppenderBase;
import ch.qos.logback.core.read.ListAppender;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.Principal;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.slf4j.LoggerFactory;
import org.slf4j.bridge.SLF4JBridgeHandler;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.tomcat.autoconfigure.servlet.TomcatServletWebServerAutoConfiguration;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.context.annotation.Bean;
import tools.jackson.databind.JsonNode;

/**
 * A {@code notifications/cancelled} over real HTTP: clew accepts it like any other notification and
 * the call it names runs on. A plain call is cancelled only by its own stream closing ({@link
 * ClewHttpDisconnectIT}) or by the request timeout ({@link ClewHttpTimeoutIT}).
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.main.banner-mode=off",
      "spring.main.log-startup-info=false",
      "server.address=127.0.0.1"
    })
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewHttpCancelIT {

  private static final long TIMEOUT_SECONDS = 5;

  /** The test header a filter turns into the request's {@link Principal}. */
  private static final String USER_HEADER = "X-Test-User";

  private static final AtomicReference<Probe> PROBE = new AtomicReference<>(new Probe());

  static {
    // Tomcat logs through java.util.logging; route it to logback, where the test config mutes it.
    SLF4JBridgeHandler.removeHandlersForRootLogger();
    SLF4JBridgeHandler.install();
  }

  /** What the waiting method reports back to the test. */
  static final class Probe {
    final CountDownLatch started = new CountDownLatch(1);
    final CountDownLatch release = new CountDownLatch(1);
    final CountDownLatch interrupted = new CountDownLatch(1);
  }

  /** An embedded Tomcat and Spring MVC around the controller, with a test authentication filter. */
  @SpringBootConfiguration
  @ImportAutoConfiguration({
    TomcatServletWebServerAutoConfiguration.class,
    DispatcherServletAutoConfiguration.class,
    WebMvcAutoConfiguration.class
  })
  static class App {

    @Bean
    ClewEngine engine() {
      return TestEngines.create(
          methods -> methods.register("test/wait", (params, ctx, sink) -> await()));
    }

    /** Waits for the test to release it, or for an interrupt. */
    private static JsonNode await() {
      Probe probe = PROBE.get();
      probe.started.countDown();
      try {
        if (!probe.release.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
          throw new IllegalStateException("never released");
        }
        return TestEngines.JSON.readTree("{\"done\":true}");
      } catch (InterruptedException e) {
        probe.interrupted.countDown();
        Thread.currentThread().interrupt();
        throw new IllegalStateException("cancelled", e);
      }
    }

    @Bean
    JsonRpcCodec codec() {
      return new JsonRpcCodec(TestEngines.JSON);
    }

    @Bean
    ClewHttpController controller(ClewEngine engine, JsonRpcCodec codec) {
      return new ClewHttpController(
          engine, codec, TestEngines.SETTINGS, ClewIdentityResolver.fromUserPrincipal());
    }

    /** Authenticates a request as the user its test header names, as a security filter would. */
    @Bean
    FilterRegistrationBean<Filter> authenticationFilter() {
      Filter filter =
          (request, response, chain) -> {
            HttpServletRequest http = (HttpServletRequest) request;
            String user = http.getHeader(USER_HEADER);
            chain.doFilter(user == null ? request : authenticated(http, user), response);
          };
      FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>(filter);
      registration.setDispatcherTypes(DispatcherType.REQUEST);
      return registration;
    }

    private static HttpServletRequest authenticated(HttpServletRequest request, String user) {
      Principal principal = () -> user;
      return new HttpServletRequestWrapper(request) {
        @Override
        public Principal getUserPrincipal() {
          return principal;
        }
      };
    }
  }

  @LocalServerPort private int port;

  private final HttpClient client =
      HttpClient.newBuilder()
          .version(HttpClient.Version.HTTP_1_1)
          .connectTimeout(Duration.ofSeconds(TIMEOUT_SECONDS))
          .build();

  private final Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
  private final Logger engineLogger = (Logger) LoggerFactory.getLogger(ClewEngine.class);
  private final Logger controllerLogger =
      (Logger) LoggerFactory.getLogger(ClewHttpController.class);
  private final IgnoredCancels ignoredCancels = new IgnoredCancels();
  private Level engineLevel;
  private boolean engineAdditive;
  private Level controllerLevel;

  /** Counts down when the controller logs that it ignored a {@code notifications/cancelled}. */
  private static final class IgnoredCancels extends AppenderBase<ILoggingEvent> {

    private final CountDownLatch logged = new CountDownLatch(1);

    @Override
    protected void append(ILoggingEvent event) {
      String message = event.getFormattedMessage();
      if (message.startsWith("Ignoring") && message.contains("notifications/cancelled")) {
        logged.countDown();
      }
    }
  }

  @BeforeEach
  void reset() {
    PROBE.set(new Probe());
    logs.start();
    root.addAppender(logs);
    engineLevel = engineLogger.getLevel();
    engineAdditive = engineLogger.isAdditive();
    engineLogger.setLevel(Level.DEBUG);
    engineLogger.setAdditive(false);
    // With additivity off the root appender no longer sees the engine, so watch it directly.
    engineLogger.addAppender(logs);
    controllerLevel = controllerLogger.getLevel();
    controllerLogger.setLevel(Level.DEBUG);
    ignoredCancels.start();
    controllerLogger.addAppender(ignoredCancels);
  }

  @AfterEach
  void release_and_restore() {
    PROBE.get().release.countDown();
    controllerLogger.detachAppender(ignoredCancels);
    controllerLogger.setLevel(controllerLevel);
    engineLogger.detachAppender(logs);
    engineLogger.setLevel(engineLevel);
    engineLogger.setAdditive(engineAdditive);
    ignoredCancels.stop();
    root.detachAppender(logs);
    logs.stop();
    client.close();
  }

  private HttpRequest.Builder mcp(String method, String body, String user) {
    return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
        .timeout(Duration.ofSeconds(TIMEOUT_SECONDS))
        .header("Content-Type", "application/json")
        .header("Accept", "application/json, text/event-stream")
        .header("MCP-Protocol-Version", ProtocolVersion.CURRENT)
        .header("Mcp-Method", method)
        .header(USER_HEADER, user)
        .POST(HttpRequest.BodyPublishers.ofString(body));
  }

  /** Starts request 1 of {@code test/wait} as {@code user} and waits until its handler runs. */
  private CompletableFuture<HttpResponse<String>> start(String user) throws InterruptedException {
    String body =
        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"test/wait\",\"params\":{\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"%s\",\"io.modelcontextprotocol/clientCapabilities\":{}}}}"
            .formatted(ProtocolVersion.CURRENT);
    CompletableFuture<HttpResponse<String>> response =
        client.sendAsync(
            mcp("test/wait", body, user).build(), HttpResponse.BodyHandlers.ofString());
    assertThat(PROBE.get().started.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
    return response;
  }

  /** Sends {@code notifications/cancelled} for request 1 as {@code user}; returns its status. */
  private int cancel(String user) throws Exception {
    String body =
        "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":1,\"reason\":\"test\"}}";
    return client
        .send(
            mcp("notifications/cancelled", body, user).build(),
            HttpResponse.BodyHandlers.ofString())
        .statusCode();
  }

  @Nested
  class Cancel_notification {

    @Test
    void a_cancel_gets_202_and_the_running_call_completes_normally_with_its_result()
        throws Exception {
      CompletableFuture<HttpResponse<String>> pending = start("alice");

      assertThat(cancel("alice")).isEqualTo(202);
      assertThat(ignoredCancels.logged.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
      PROBE.get().release.countDown();

      HttpResponse<String> response = pending.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
      assertThat(response.statusCode()).isEqualTo(200);
      assertThat(response.body()).contains("\"done\":true");
      assertThat(PROBE.get().interrupted.getCount()).isOne();
      assertThat(logs.list).noneMatch(event -> event.getLevel().isGreaterOrEqual(Level.WARN));
    }
  }
}
