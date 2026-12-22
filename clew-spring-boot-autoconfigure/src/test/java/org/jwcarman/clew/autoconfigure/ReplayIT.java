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

package org.jwcarman.clew.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.security.Principal;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.ClewToolContext;
import org.jwcarman.clew.engine.replay.Replay;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.slf4j.bridge.SLF4JBridgeHandler;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Journaled replay end to end: real JSON-RPC over HTTP against the starter stack, with a client
 * that carries each {@code requestState} token from one round to the next.
 */
@SpringBootTest(
    classes = ReplayIT.App.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.main.banner-mode=off",
      "spring.main.log-startup-info=false",
      "server.address=127.0.0.1",
      "clew.test.form-title=Full name"
    })
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ReplayIT {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** One client for every request, closed after the last test. */
  private static final HttpClient HTTP =
      HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

  private static final String KEY_A = newKey();
  private static final String KEY_B = newKey();
  private static final String KEY_C = newKey();
  private static final String ELICITING = "{\"elicitation\":{}}";
  private static final String WHO_ADA =
      "{\"who\":{\"action\":\"accept\",\"content\":{\"name\":\"Ada\"}}}";

  private static final List<String> STEP_KEYS = new CopyOnWriteArrayList<>();
  private static final AtomicInteger DRIFT = new AtomicInteger();

  @BeforeAll
  static void routeJulToLogback() {
    // Tomcat logs through java.util.logging; route it to logback, where the test config mutes it.
    SLF4JBridgeHandler.removeHandlersForRootLogger();
    SLF4JBridgeHandler.install();
  }

  @AfterAll
  static void restoreJul() {
    HTTP.close();
    SLF4JBridgeHandler.uninstall();
  }

  @DynamicPropertySource
  static void replayKey(DynamicPropertyRegistry registry) {
    registry.add("clew.encryption.active-key", () -> KEY_A);
  }

  private static String newKey() {
    byte[] bytes = new byte[32];
    new SecureRandom().nextBytes(bytes);
    return Base64.getEncoder().encodeToString(bytes);
  }

  @LocalServerPort private int port;

  private final List<ConfigurableApplicationContext> started = new ArrayList<>();

  @BeforeEach
  void resetTestState() {
    STEP_KEYS.clear();
    DRIFT.set(0);
  }

  @AfterEach
  void stopExtraContexts() {
    started.forEach(ConfigurableApplicationContext::close);
    started.clear();
  }

  /** The application: the starter, the test tools, and a filter that authenticates by header. */
  @SpringBootConfiguration
  @EnableAutoConfiguration
  static class App {

    @Bean
    Tools tools() {
      return new Tools();
    }

    @Bean
    Filter headerPrincipal() {
      return (request, response, chain) -> {
        String user = ((HttpServletRequest) request).getHeader("X-Test-User");
        if (user == null) {
          chain.doFilter(request, response);
          return;
        }
        Principal principal = () -> user;
        chain.doFilter(
            new HttpServletRequestWrapper((HttpServletRequest) request) {
              @Override
              public Principal getUserPrincipal() {
                return principal;
              }
            },
            response);
      };
    }
  }

  /** What the user is asked for. */
  public record Who(String name) {}

  /** A form field whose title comes from a property placeholder. */
  public record Titled(@Schema(title = "${clew.test.form-title}") String name) {}

  /** What the user is asked for next. */
  public record Day(String day) {}

  /** A price, quoted once and recorded. */
  public record Quote(BigDecimal price) {}

  /** Whether the user agrees. */
  public record Confirm(boolean ok) {}

  /** The tools under test. */
  public static class Tools {

    @ClewTool(description = "Asks who")
    public String ask(ClewToolContext ctx) {
      Who who = ctx.elicit("who", "Who are you?", Who.class).orElseThrow();
      return "Hello, " + who.name();
    }

    @ClewTool(description = "Asks for a titled field")
    public String askTitled(ClewToolContext ctx) {
      return ctx.elicit("titled", "Your name?", Titled.class).orElseThrow().name();
    }

    @ClewTool(description = "Asks twice, with a step between")
    public String multi(ClewToolContext ctx) {
      String first = ctx.step("first", String.class, () -> "A");
      Who who = ctx.elicit("who", "Who are you?", Who.class).orElseThrow();
      String second = ctx.step("second", String.class, () -> "B");
      Day day = ctx.elicit("day", "Which day?", Day.class).orElseThrow();
      return first + second + who.name() + day.day();
    }

    @ClewTool(description = "Records the key of a step that runs after the first answer")
    public String keyed(ClewToolContext ctx) {
      ctx.elicit("who", "Who are you?", Who.class).orElseThrow();
      ctx.stepWithKey(
          "charge",
          String.class,
          key -> {
            STEP_KEYS.add(key.value());
            return "charged";
          });
      Day day = ctx.elicit("day", "Which day?", Day.class).orElseThrow();
      return "done " + day.day();
    }

    @ClewTool(description = "Records a step result bigger than a small journal cap")
    public String big(ClewToolContext ctx) {
      ctx.step("big", String.class, () -> "x".repeat(2048));
      Who who = ctx.elicit("who", "Who are you?", Who.class).orElseThrow();
      return "Hello, " + who.name();
    }

    @ClewTool(description = "Quotes a price, asks to book at it, and books")
    public String book(ClewToolContext ctx) {
      Quote quote = ctx.step("quote", Quote.class, () -> new Quote(new BigDecimal("12.50")));
      ctx.elicit("confirm", "Book at " + quote.price() + "?", Confirm.class).orElseThrow();
      return "Booked at " + quote.price();
    }

    @ClewTool(description = "Asks who, then echoes its amount")
    public String amount(@Schema(description = "The amount") double amount, ClewToolContext ctx) {
      Who who = ctx.elicit("who", "Who are you?", Who.class).orElseThrow();
      return who.name() + " sent " + amount;
    }

    @ClewTool(description = "Names its step differently on every execution")
    public String drifty(ClewToolContext ctx) {
      int run = DRIFT.getAndIncrement();
      ctx.step("step-" + run, String.class, () -> "v");
      Who who = ctx.elicit("who", "Who are you?", Who.class).orElseThrow();
      return "Hello, " + who.name();
    }
  }

  /** A client of one running server. */
  private static final class Client {

    private final HttpClient http = HTTP;
    private final int port;

    Client(int port) {
      this.port = port;
    }

    /** One {@code tools/call}; a null state, responses or user is left out. */
    HttpResponse<String> call(
        String tool, String capabilities, String user, String state, String responses) {
      return call(tool, null, capabilities, user, state, responses);
    }

    /** One {@code tools/call} with arguments; a null value is left out. */
    HttpResponse<String> call(
        String tool,
        String arguments,
        String capabilities,
        String user,
        String state,
        String responses) {
      String params =
          "\"name\":\"%s\"%s%s%s,\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"%s\",\"io.modelcontextprotocol/clientCapabilities\":%s}"
              .formatted(
                  tool,
                  arguments == null ? "" : ",\"arguments\":" + arguments,
                  state == null ? "" : ",\"requestState\":\"" + state + "\"",
                  responses == null ? "" : ",\"inputResponses\":" + responses,
                  ProtocolVersion.CURRENT,
                  capabilities);
      String body =
          "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{%s}}"
              .formatted(params);
      HttpRequest.Builder request =
          HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
              .header("Content-Type", "application/json")
              .header("Accept", "application/json, text/event-stream")
              .header("MCP-Protocol-Version", ProtocolVersion.CURRENT)
              .header("Mcp-Method", "tools/call")
              .header("Mcp-Name", tool)
              .POST(BodyPublishers.ofString(body));
      if (user != null) {
        request.header("X-Test-User", user);
      }
      try {
        return http.send(request.build(), BodyHandlers.ofString());
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(e);
      }
    }

    HttpResponse<String> first(String tool) {
      return call(tool, ELICITING, null, null, null);
    }

    HttpResponse<String> retry(String tool, String state, String responses) {
      return call(tool, ELICITING, null, state, responses);
    }
  }

  private Client main() {
    return new Client(port);
  }

  private Client start(String... properties) {
    List<String> all = new ArrayList<>(List.of(properties));
    all.add("server.port=0");
    all.add("server.address=127.0.0.1");
    all.add("spring.main.banner-mode=off");
    all.add("spring.main.log-startup-info=false");
    ConfigurableApplicationContext context =
        new SpringApplicationBuilder(App.class)
            .web(WebApplicationType.SERVLET)
            .properties(all.toArray(String[]::new))
            .run();
    started.add(context);
    return new Client(((WebServerApplicationContext) context).getWebServer().getPort());
  }

  /** The JSON-RPC message in the body; a body that is not JSON fails with its status and text. */
  private static JsonNode message(HttpResponse<String> response) {
    try {
      return JSON.readTree(response.body());
    } catch (JacksonException e) {
      throw new AssertionError(
          "Not JSON (status %d from %s): %s"
              .formatted(response.statusCode(), response.uri(), response.body()),
          e);
    }
  }

  private static JsonNode result(HttpResponse<String> response) {
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode message = message(response);
    assertThat(message.has("error")).as(response.body()).isFalse();
    return message.get("result");
  }

  private static String state(HttpResponse<String> response) {
    JsonNode result = result(response);
    assertThat(result.get("resultType").asString()).isEqualTo("input_required");
    return result.get("requestState").asString();
  }

  private static String text(HttpResponse<String> response) {
    return result(response).get("content").get(0).get("text").asString();
  }

  private static void assertRpcError(
      HttpResponse<String> response, int status, int code, String errorMessage) {
    assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
    JsonNode error = message(response).get("error");
    assertThat(error.get("code").asInt()).isEqualTo(code);
    assertThat(error.get("message").asString()).isEqualTo(errorMessage);
  }

  private static String tamper(String state) {
    int at = state.length() - 5;
    char flipped = state.charAt(at) == 'A' ? 'B' : 'A';
    return state.substring(0, at) + flipped + state.substring(at + 1);
  }

  private static List<ILoggingEvent> warnings(Runnable task) {
    return LogCapture.capture(Replay.class, Level.WARN, task);
  }

  @Nested
  class Elicitation {

    @Test
    void two_round_elicitation_completes() {
      HttpResponse<String> asked = main().first("ask");

      JsonNode request = result(asked).get("inputRequests").get("who");
      assertThat(request.get("method").asString()).isEqualTo("elicitation/create");
      assertThat(text(main().retry("ask", state(asked), WHO_ADA))).isEqualTo("Hello, Ada");
    }

    @Test
    void a_schema_title_resolves_its_placeholder() {
      JsonNode request = result(main().first("ask_titled")).get("inputRequests").get("titled");

      assertThat(request.at("/params/requestedSchema/properties/name/title").asString())
          .isEqualTo("Full name");
    }

    @Test
    void three_round_multi_step_completes_with_distinct_states() {
      HttpResponse<String> round1 = main().first("multi");
      String state1 = state(round1);
      assertThat(result(round1).get("inputRequests").has("who")).isTrue();

      HttpResponse<String> round2 = main().retry("multi", state1, WHO_ADA);
      String state2 = state(round2);
      assertThat(result(round2).get("inputRequests").has("day")).isTrue();

      HttpResponse<String> round3 =
          main()
              .retry(
                  "multi",
                  state2,
                  "{\"who\":{\"action\":\"accept\",\"content\":{\"name\":\"Ada\"}},"
                      + "\"day\":{\"action\":\"accept\",\"content\":{\"day\":\"Tue\"}}}");

      assertThat(state1).isNotEqualTo(state2);
      assertThat(text(round3)).isEqualTo("ABAdaTue");
    }

    @Test
    void a_decimal_step_result_is_the_same_in_every_round() {
      HttpResponse<String> asked = main().first("book");
      JsonNode request = result(asked).get("inputRequests").get("confirm");

      HttpResponse<String> booked =
          main()
              .retry(
                  "book",
                  state(asked),
                  "{\"confirm\":{\"action\":\"accept\",\"content\":{\"ok\":true}}}");

      assertThat(request.get("params").get("message").asString()).isEqualTo("Book at 12.50?");
      assertThat(text(booked)).isEqualTo("Booked at 12.50");
    }

    @Test
    void a_number_too_large_for_a_double_is_out_of_range_before_any_round() {
      HttpResponse<String> response =
          main().call("amount", "{\"amount\":1e400}", ELICITING, null, null, null);

      JsonNode result = result(response);
      assertThat(result.get("isError").asBoolean()).isTrue();
      assertThat(text(response)).isEqualTo("/amount: number is out of range");
    }

    @Test
    void no_capability_is_400_32021() {
      HttpResponse<String> response = main().call("ask", "{}", null, null, null);

      assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
      JsonNode error = message(response).get("error");
      assertThat(error.get("code").asInt()).isEqualTo(-32021);
      assertThat(error.get("message").asString()).isEqualTo("Missing required client capability");
    }
  }

  @Nested
  class Tokens {

    @Test
    void old_token_replay_reuses_the_step_key() {
      String state1 = state(main().first("keyed"));
      String state2 = state(main().retry("keyed", state1, WHO_ADA));

      HttpResponse<String> again = main().retry("keyed", state1, WHO_ADA);

      assertThat(state2).isNotEqualTo(state1);
      assertThat(state(again)).isNotEmpty();
      assertThat(STEP_KEYS).hasSize(2);
      assertThat(STEP_KEYS.get(0)).isNotEmpty().isEqualTo(STEP_KEYS.get(1));
    }

    @Test
    void tampered_token_is_32602_http_400() {
      String state = state(main().first("ask"));
      String tampered = tamper(state);
      List<HttpResponse<String>> responses = new ArrayList<>();

      List<ILoggingEvent> warnings =
          warnings(() -> responses.add(main().retry("ask", tampered, WHO_ADA)));

      assertRpcError(responses.get(0), 400, -32602, "Invalid requestState");
      assertThat(warnings).isEmpty();
    }

    @Test
    void tampered_and_other_key_errors_are_identical() {
      String state = state(main().first("ask"));
      HttpResponse<String> tampered = main().retry("ask", tamper(state), WHO_ADA);
      Client other = start("clew.encryption.active-key=" + KEY_B);
      List<HttpResponse<String>> responses = new ArrayList<>();

      List<ILoggingEvent> warnings =
          warnings(() -> responses.add(other.retry("ask", state, WHO_ADA)));

      JsonNode tamperedError = message(tampered).get("error");
      JsonNode otherKeyError = message(responses.get(0)).get("error");
      assertThat(otherKeyError).isEqualTo(tamperedError);
      // The data holds only the server info, which is the same for every error.
      assertThat(tamperedError.propertyNames()).containsExactly("code", "message", "data");
      assertThat(tamperedError.get("data").propertyNames()).containsExactly("_meta");
      assertThat(warnings).hasSize(1);
    }

    @Test
    void key_rotation_keeps_tokens_valid() {
      String state = state(main().first("ask"));
      Client rotated =
          start("clew.encryption.active-key=" + KEY_C, "clew.encryption.previous-keys[0]=" + KEY_A);

      assertThat(text(rotated.retry("ask", state, WHO_ADA))).isEqualTo("Hello, Ada");
    }

    @Test
    void token_from_a_node_with_another_key_is_32602_with_one_server_warn() {
      String state = state(main().first("ask"));
      Client other = start("clew.encryption.active-key=" + KEY_B);

      List<HttpResponse<String>> responses = new ArrayList<>();
      List<ILoggingEvent> warnings =
          warnings(() -> responses.add(other.retry("ask", state, WHO_ADA)));

      assertRpcError(responses.get(0), 400, -32602, "Invalid requestState");
      assertThat(warnings).hasSize(1);
      assertThat(warnings.get(0).getLevel()).isEqualTo(Level.WARN);
      assertThat(warnings.get(0).getFormattedMessage())
          .contains("issued under a key this node does not have");
    }

    @Test
    void other_principal_cannot_use_the_token() {
      String state = state(main().call("ask", ELICITING, "alice", null, null));

      HttpResponse<String> bob = main().call("ask", ELICITING, "bob", state, WHO_ADA);
      HttpResponse<String> alice = main().call("ask", ELICITING, "alice", state, WHO_ADA);

      assertRpcError(bob, 400, -32602, "requestState does not match this request");
      assertThat(text(alice)).isEqualTo("Hello, Ada");
    }
  }

  @Nested
  class Failures {

    @Test
    void journal_over_cap_is_32603() {
      Client small =
          start("clew.encryption.active-key=" + KEY_A, "clew.replay.max-journal-size=1KB");

      List<HttpResponse<String>> responses = new ArrayList<>();
      List<ILoggingEvent> warnings = warnings(() -> responses.add(small.first("big")));

      assertThat(responses.get(0).statusCode()).isEqualTo(200);
      assertRpcError(responses.get(0), 200, -32603, "Internal error");
      assertThat(warnings).hasSize(1);
      assertThat(warnings.get(0).getFormattedMessage()).contains("max-journal-size");
    }

    @Test
    void drift_is_32602() {
      String state = state(main().first("drifty"));

      HttpResponse<String> response = main().retry("drifty", state, WHO_ADA);

      assertThat(response.statusCode()).isEqualTo(400);
      JsonNode error = message(response).get("error");
      assertThat(error.get("code").asInt()).isEqualTo(-32602);
      assertThat(error.get("message").asString())
          .startsWith("Replay diverged at journal entry 0: expected step 'step-0', reached ");
    }
  }
}
