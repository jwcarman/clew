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

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.tool.ClewTask;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.ClewToolContext;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.slf4j.bridge.SLF4JBridgeHandler;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The tasks extension end to end: real JSON-RPC over HTTP, with real routing headers, against the
 * starter stack. A declaring client creates tasks, polls them with {@code tasks/get}, answers their
 * input with {@code tasks/update} and cancels them with {@code tasks/cancel}.
 */
@SpringBootTest(
    classes = TasksIT.App.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.main.banner-mode=off",
      "spring.main.log-startup-info=false",
      "server.address=127.0.0.1",
      "clew.tasks.heartbeat-interval=100ms",
      "clew.tasks.lease-duration=10s"
    })
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class TasksIT {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String TASKS = "io.modelcontextprotocol/tasks";

  /** Only reached when a test fails: every wait ends as soon as what it waits for happens. */
  private static final Duration DEADLINE = Duration.ofSeconds(30);

  /** How long a cancelled task is watched to stay cancelled. */
  private static final Duration WATCH = Duration.ofSeconds(1);

  private static final Set<String> TERMINAL = Set.of("completed", "failed", "cancelled");

  /** Counted down when {@code hang} starts its step. */
  private static final AtomicReference<CountDownLatch> STARTED = new AtomicReference<>();

  /** Counted down when {@code hang}'s step is interrupted. */
  private static final AtomicReference<CountDownLatch> INTERRUPTED = new AtomicReference<>();

  @BeforeAll
  static void routeJulToLogback() {
    // Tomcat logs through java.util.logging; route it to logback, where the test config mutes it.
    SLF4JBridgeHandler.removeHandlersForRootLogger();
    SLF4JBridgeHandler.install();
  }

  @AfterAll
  static void restoreJul() {
    SLF4JBridgeHandler.uninstall();
  }

  @DynamicPropertySource
  static void replayKey(DynamicPropertyRegistry registry) {
    byte[] key = new byte[32];
    new SecureRandom().nextBytes(key);
    String encoded = Base64.getEncoder().encodeToString(key);
    registry.add("clew.encryption.active-key", () -> encoded);
  }

  @LocalServerPort private int port;

  private final HttpClient http = HttpClient.newHttpClient();

  @AfterEach
  void closeClient() {
    http.close();
  }

  @BeforeEach
  void resetLatches() {
    STARTED.set(new CountDownLatch(1));
    INTERRUPTED.set(new CountDownLatch(1));
  }

  /** The application: the starter and the test tools. */
  @SpringBootConfiguration
  @EnableAutoConfiguration
  static class App {

    @Bean
    Tools tools() {
      return new Tools();
    }
  }

  /** Whether the user agrees. */
  public record Confirm(boolean ok) {}

  /** What the user is asked for. */
  public record Who(String name) {}

  /** The tools under test. */
  public static class Tools {

    @ClewTool(description = "Computes a number as a task")
    @ClewTask
    public String compute(ClewToolContext ctx) {
      return "Computed " + ctx.step("compute", Integer.class, () -> 42);
    }

    @ClewTool(description = "Looks a file up, asks to delete it, and deletes it")
    @ClewTask
    public String confirm(ClewToolContext ctx) {
      String file = ctx.step("lookup", String.class, () -> "a.txt");
      Confirm answer = ctx.elicit("confirm", "Delete " + file + "?", Confirm.class).orElseThrow();
      return answer.ok() ? "Deleted " + file : "Kept " + file;
    }

    @ClewTool(description = "Works until it is interrupted")
    @ClewTask
    public String hang(ClewToolContext ctx) {
      return ctx.step(
          "hang",
          String.class,
          () -> {
            STARTED.get().countDown();
            try {
              new CountDownLatch(1).await();
            } catch (InterruptedException e) {
              INTERRUPTED.get().countDown();
              Thread.currentThread().interrupt();
              throw new IllegalStateException("Interrupted", e);
            }
            return "never";
          });
    }

    @ClewTool(description = "Asks for a name, then greets it as a task")
    @ClewTask(required = true)
    public String named(ClewToolContext ctx) {
      Who who = ctx.elicit("user_name", "What is your name?", Who.class).orElseThrow();
      return ctx.step("greet", String.class, () -> "Hello, " + who.name() + "!");
    }
  }

  /** Client capabilities that declare elicitation and, if {@code tasks}, the tasks extension. */
  private static ObjectNode capabilities(boolean tasks) {
    ObjectNode capabilities = JSON.createObjectNode();
    capabilities.putObject("elicitation");
    if (tasks) {
      capabilities.putObject("extensions").putObject(TASKS);
    }
    return capabilities;
  }

  /**
   * One JSON-RPC request, with {@code Mcp-Method} set to {@code method} and {@code Mcp-Name} to
   * {@code name}, and the protocol version and client capabilities in the params' {@code _meta}.
   */
  private HttpResponse<String> send(
      String method, String name, ObjectNode params, ObjectNode capabilities) {
    ObjectNode meta = params.putObject("_meta");
    meta.put("io.modelcontextprotocol/protocolVersion", ProtocolVersion.CURRENT);
    meta.set("io.modelcontextprotocol/clientCapabilities", capabilities);
    ObjectNode body = JSON.createObjectNode();
    body.put("jsonrpc", "2.0");
    body.put("id", 1);
    body.put("method", method);
    body.set("params", params);
    HttpRequest request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .header("MCP-Protocol-Version", ProtocolVersion.CURRENT)
            .header("Mcp-Method", method)
            .header("Mcp-Name", name)
            .POST(BodyPublishers.ofString(JSON.writeValueAsString(body)))
            .build();
    try {
      return http.send(request, BodyHandlers.ofString());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  /** A {@code tools/call} from a client that declares the tasks extension. */
  private HttpResponse<String> call(String tool) {
    return call(tool, JSON.createObjectNode(), true);
  }

  private HttpResponse<String> call(String tool, ObjectNode extra, boolean declaring) {
    ObjectNode params = extra.deepCopy();
    params.put("name", tool);
    return send("tools/call", tool, params, capabilities(declaring));
  }

  /** A {@code tasks/*} request for {@code taskId}, with {@code Mcp-Name} set to {@code name}. */
  private HttpResponse<String> task(String method, String taskId, String name, ObjectNode extra) {
    ObjectNode params = extra.deepCopy();
    params.put("taskId", taskId);
    return send(method, name, params, capabilities(true));
  }

  private JsonNode get(String taskId) {
    return result(task("tasks/get", taskId, taskId, JSON.createObjectNode()));
  }

  /** Polls {@code tasks/get} until the task reaches {@code status} or a terminal one. */
  private JsonNode awaitStatus(String taskId, String status) {
    Instant deadline = Instant.now().plus(DEADLINE);
    JsonNode task = get(taskId);
    while (!task.get("status").asString().equals(status)
        && !TERMINAL.contains(task.get("status").asString())
        && Instant.now().isBefore(deadline)) {
      task = get(taskId);
    }
    return task;
  }

  private static JsonNode message(HttpResponse<String> response) {
    return JSON.readTree(response.body());
  }

  private static JsonNode result(HttpResponse<String> response) {
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode message = message(response);
    assertThat(message.has("error")).as(response.body()).isFalse();
    return message.get("result");
  }

  /** Asserts {@code response} creates a task and returns its ID. */
  private static String created(HttpResponse<String> response) {
    JsonNode result = result(response);
    assertThat(result.get("resultType").asString()).isEqualTo("task");
    assertThat(result.has("requestState")).isFalse();
    return result.get("taskId").asString();
  }

  private static String text(JsonNode task) {
    return task.get("result").get("content").get(0).get("text").asString();
  }

  private static void assertRpcError(HttpResponse<String> response, int status, int code) {
    assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
    assertThat(message(response).get("error").get("code").asInt()).isEqualTo(code);
  }

  private static boolean await(CountDownLatch latch) {
    try {
      return latch.await(DEADLINE.toMillis(), TimeUnit.MILLISECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  @Nested
  class Lifecycle {

    @Test
    void create_poll_complete() {
      HttpResponse<String> response = call("compute");
      JsonNode creation = result(response);

      JsonNode task = awaitStatus(created(response), "completed");

      assertThat(creation.get("status").asString()).isEqualTo("working");
      assertThat(task.get("resultType").asString()).isEqualTo("complete");
      assertThat(task.get("status").asString()).isEqualTo("completed");
      assertThat(text(task)).isEqualTo("Computed 42");
    }

    @Test
    void input_required_then_update_then_complete() {
      String taskId = created(call("confirm"));
      JsonNode waiting = awaitStatus(taskId, "input_required");
      ObjectNode update = JSON.createObjectNode();
      update
          .putObject("inputResponses")
          .putObject("confirm")
          .put("action", "accept")
          .putObject("content")
          .put("ok", true);

      JsonNode ack = result(task("tasks/update", taskId, taskId, update));
      JsonNode task = awaitStatus(taskId, "completed");

      assertThat(waiting.get("status").asString()).isEqualTo("input_required");
      JsonNode request = waiting.get("inputRequests").get("confirm");
      assertThat(request.get("method").asString()).isEqualTo("elicitation/create");
      assertThat(request.get("params").get("message").asString()).isEqualTo("Delete a.txt?");
      assertThat(ack.propertyNames()).containsExactly("resultType", "_meta");
      assertThat(ack.get("resultType").asString()).isEqualTo("complete");
      assertThat(task.get("status").asString()).isEqualTo("completed");
      assertThat(text(task)).isEqualTo("Deleted a.txt");
    }

    @Test
    void cancel_while_running_settles_cancelled() {
      String taskId = created(call("hang"));
      assertThat(await(STARTED.get())).isTrue();

      JsonNode ack = result(task("tasks/cancel", taskId, taskId, JSON.createObjectNode()));
      JsonNode cancelled = get(taskId);
      boolean interrupted = await(INTERRUPTED.get());

      assertThat(ack.propertyNames()).containsExactly("resultType", "_meta");
      assertThat(cancelled.get("status").asString()).isEqualTo("cancelled");
      assertThat(interrupted).isTrue();
      Instant until = Instant.now().plus(WATCH);
      do {
        JsonNode settled = get(taskId);
        assertThat(settled.get("status").asString()).isEqualTo("cancelled");
        assertThat(settled.has("result")).isFalse();
        assertThat(settled.has("error")).isFalse();
      } while (Instant.now().isBefore(until));
    }
  }

  @Nested
  class Composition {

    @Test
    void composition_round_one_input_required_round_two_create_task() {
      JsonNode round1 = result(call("named"));
      ObjectNode retry = JSON.createObjectNode();
      retry.put("requestState", round1.get("requestState").asString());
      retry
          .putObject("inputResponses")
          .putObject("user_name")
          .put("action", "accept")
          .putObject("content")
          .put("name", "Ada");

      String taskId = created(call("named", retry, true));
      JsonNode task = awaitStatus(taskId, "completed");

      assertThat(round1.get("resultType").asString()).isEqualTo("input_required");
      assertThat(round1.has("taskId")).isFalse();
      JsonNode request = round1.get("inputRequests").get("user_name");
      assertThat(request.get("method").asString()).isEqualTo("elicitation/create");
      assertThat(task.get("status").asString()).isEqualTo("completed");
      assertThat(text(task)).isEqualTo("Hello, Ada!");
    }
  }

  @Nested
  class Errors {

    @Test
    void mcp_name_mismatch_is_400_32020() {
      String taskId = created(call("compute"));

      HttpResponse<String> response =
          task("tasks/get", taskId, "another-task", JSON.createObjectNode());

      assertRpcError(response, 400, -32020);
    }

    @Test
    void non_declaring_client_gets_400_32021_for_a_required_tool() {
      HttpResponse<String> response = call("named", JSON.createObjectNode(), false);

      assertRpcError(response, 400, -32021);
      JsonNode required = message(response).get("error").get("data").get("requiredCapabilities");
      assertThat(required.get("extensions").has(TASKS)).isTrue();
    }
  }
}
