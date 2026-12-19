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
package org.jwcarman.clew.stdio.it;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.model.ProtocolVersion;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Runs {@link StdioTestApp} as a subprocess, with the test JVM's {@code java} and classpath or,
 * when the system property {@code clew.stdio.binary} names one, as a native image, and talks to it
 * over its real standard input and output, reading standard error on the side.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class StdioProcessIT {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Duration DEADLINE = Duration.ofSeconds(60);
  private static final String TASKS = "io.modelcontextprotocol/tasks";

  /** Names a native image of {@link StdioTestApp} to launch instead of {@code java}. */
  private static final String BINARY = "clew.stdio.binary";

  private final List<Server> servers = new ArrayList<>();

  @AfterEach
  void stopServers() {
    servers.forEach(Server::kill);
  }

  private Server start(String... args) {
    Server server = new Server(args);
    servers.add(server);
    return server;
  }

  /** A {@code tools/call} or other request, with the protocol version and capabilities. */
  private static String request(int id, String method, ObjectNode params, ObjectNode capabilities) {
    ObjectNode meta = params.putObject("_meta");
    meta.put("io.modelcontextprotocol/protocolVersion", ProtocolVersion.CURRENT);
    meta.set("io.modelcontextprotocol/clientCapabilities", capabilities);
    meta.put("progressToken", "progress-" + id);
    ObjectNode message = JSON.createObjectNode().put("jsonrpc", "2.0").put("id", id);
    message.put("method", method);
    message.set("params", params);
    return message.toString();
  }

  private static String request(int id, String method, ObjectNode params) {
    return request(id, method, params, JSON.createObjectNode());
  }

  private static String call(int id, String tool, ObjectNode capabilities) {
    return request(id, "tools/call", JSON.createObjectNode().put("name", tool), capabilities);
  }

  private static String call(int id, String tool) {
    return call(id, tool, JSON.createObjectNode());
  }

  private static ObjectNode capabilities(Consumer<ObjectNode> declare) {
    ObjectNode capabilities = JSON.createObjectNode();
    declare.accept(capabilities);
    return capabilities;
  }

  private static String text(JsonNode result) {
    return result.at("/content/0/text").asString();
  }

  @Nested
  class Protocol {

    @Test
    void server_discover_answers() {
      Server server = start();

      server.send(request(1, "server/discover", JSON.createObjectNode()));

      JsonNode result = server.result(1);
      assertThat(result.path("capabilities").has("tools")).isTrue();
      assertThat(result.at("/_meta/io.modelcontextprotocol~1serverInfo/name").asString())
          .isEqualTo("clew-server");
    }

    @Test
    void tools_call_with_progress() {
      Server server = start();

      server.send(call(1, "countdown"));

      List<JsonNode> progress = new ArrayList<>();
      JsonNode response = server.response(1, progress::add);
      assertThat(progress)
          .hasSize(3)
          .allSatisfy(
              n -> assertThat(n.at("/params/progressToken").asString()).isEqualTo("progress-1"));
      assertThat(progress)
          .extracting(n -> n.at("/params/progress").asInt())
          .containsExactly(1, 2, 3);
      assertThat(text(response.path("result"))).isEqualTo("Lift-off");
    }

    @Test
    void an_elicitation_round_trip_with_request_state() {
      Server server = start();
      ObjectNode elicits = capabilities(c -> c.putObject("elicitation"));

      server.send(call(1, "ask", elicits));
      JsonNode asked = server.result(1);
      assertThat(asked.path("resultType").asString()).isEqualTo("input_required");
      assertThat(asked.at("/inputRequests/who/method").asString()).isEqualTo("elicitation/create");

      ObjectNode retry = JSON.createObjectNode().put("name", "ask");
      retry.put("requestState", asked.path("requestState").asString());
      retry
          .putObject("inputResponses")
          .putObject("who")
          .put("action", "accept")
          .putObject("content")
          .put("name", "Ada");
      server.send(request(2, "tools/call", retry, elicits));

      assertThat(text(server.result(2))).isEqualTo("Hello, Ada");
    }

    @Test
    void a_task_is_created_polled_and_completed() {
      Server server = start();
      ObjectNode tasks = capabilities(c -> c.putObject("extensions").putObject(TASKS));

      server.send(call(1, "compute", tasks));
      JsonNode created = server.result(1);
      assertThat(created.path("resultType").asString()).isEqualTo("task");
      String taskId = created.path("taskId").asString();

      Instant deadline = Instant.now().plus(DEADLINE);
      JsonNode task = created;
      int id = 2;
      while (!task.path("status").asString().equals("completed")
          && Instant.now().isBefore(deadline)) {
        server.send(request(id, "tasks/get", JSON.createObjectNode().put("taskId", taskId), tasks));
        task = server.result(id);
        id++;
      }

      assertThat(task.path("status").asString()).isEqualTo("completed");
      assertThat(text(task.path("result"))).isEqualTo("Computed 42");
    }
  }

  @Nested
  class Streams {

    @Test
    void stdout_carries_only_protocol_messages() {
      Server server = start();

      server.send(call(1, "chatty"));
      assertThat(text(server.result(1))).isEqualTo("printed");
      server.send(call(2, "countdown"));
      server.result(2);
      server.closeInput();

      assertThat(server.awaitExit()).isZero();
      assertThat(server.stdout())
          .isNotEmpty()
          .allSatisfy(
              line -> assertThat(JSON.readTree(line).path("jsonrpc").asString()).isEqualTo("2.0"));
      assertThat(server.stderr())
          .contains("hello from a careless library")
          .contains("Started StdioTestApp")
          .contains("· stdio");
    }
  }

  @Nested
  class Shutdown {

    @Test
    void a_piped_request_is_answered_then_the_process_exits() {
      Server server = start();

      server.send(request(1, "server/discover", JSON.createObjectNode()));
      server.closeInput();

      assertThat(server.result(1).has("capabilities")).isTrue();
      assertThat(server.awaitExit()).isZero();
      assertThat(server.stderr()).contains("· stdio").doesNotContain("Tomcat started");
    }

    @Test
    void a_blocked_call_is_cut_off_at_the_grace() {
      Server server = start("--clew.stdio.shutdown-grace=1s");

      server.send(call(1, "block"));
      JsonNode progress = server.next();
      assertThat(progress.path("method").asString()).isEqualTo("notifications/progress");
      server.closeInput();

      assertThat(server.awaitExit()).isZero();
      assertThat(server.stdout()).noneSatisfy(line -> assertThat(line).contains("\"id\":1"));
      assertThat(server.stderr()).contains("Cancelled request");
    }
  }

  /** One server subprocess, its pipes and the threads that read them. */
  private static final class Server {

    private final Process process;
    private final OutputStream stdin;
    private final BlockingQueue<String> lines = new LinkedBlockingQueue<>();
    private final List<String> stdout = new ArrayList<>();
    private final StringBuilder stderr = new StringBuilder();
    private final Thread stdoutReader;
    private final Thread stderrReader;

    Server(String... args) {
      List<String> command = new ArrayList<>();
      String binary = System.getProperty(BINARY);
      if (binary != null) {
        command.add(binary);
      } else {
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.add("-XX:TieredStopAtLevel=1");
        command.add("-cp");
        command.add(System.getProperty("java.class.path"));
        command.add(StdioTestApp.class.getName());
      }
      command.addAll(List.of(args));
      try {
        process = new ProcessBuilder(command).start();
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
      stdin = process.getOutputStream();
      stdoutReader = read(process.getInputStream(), this::stdoutLine);
      stderrReader = read(process.getErrorStream(), this::stderrLine);
    }

    private static Thread read(InputStream stream, Consumer<String> sink) {
      return Thread.ofPlatform()
          .daemon()
          .start(() -> {
            try (BufferedReader reader =
                new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
              String line;
              while ((line = reader.readLine()) != null) {
                sink.accept(line);
              }
            } catch (IOException _) {
              // The process was killed; its pipes are gone.
            }
          });
    }

    private synchronized void stdoutLine(String line) {
      stdout.add(line);
      lines.add(line);
    }

    private synchronized void stderrLine(String line) {
      stderr.append(line).append('\n');
    }

    synchronized List<String> stdout() {
      return List.copyOf(stdout);
    }

    synchronized String stderr() {
      return stderr.toString();
    }

    void send(String line) {
      try {
        stdin.write((line + "\n").getBytes(StandardCharsets.UTF_8));
        stdin.flush();
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }

    void closeInput() {
      try {
        stdin.close();
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }

    /** Returns the next stdout line, parsed; fails if none comes before the deadline. */
    JsonNode next() {
      try {
        String line = lines.poll(DEADLINE.toMillis(), TimeUnit.MILLISECONDS);
        assertThat(line).as("a line on stdout; stderr:%n%s", stderr()).isNotNull();
        return JSON.readTree(line);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(e);
      }
    }

    /** Returns the response to request {@code id}, handing each notification before it on. */
    JsonNode response(int id, Consumer<JsonNode> notifications) {
      while (true) {
        JsonNode message = next();
        if (message.has("method")) {
          notifications.accept(message);
        } else {
          assertThat(message.path("id").asInt()).isEqualTo(id);
          return message;
        }
      }
    }

    /** Returns the result of request {@code id}, which must not be an error. */
    JsonNode result(int id) {
      JsonNode response = response(id, _ -> {});
      assertThat(response.has("error")).as(response.toString()).isFalse();
      return response.path("result");
    }

    /** Waits for the process to exit, and for its output to be read; returns its exit code. */
    int awaitExit() {
      try {
        assertThat(process.waitFor(DEADLINE.toMillis(), TimeUnit.MILLISECONDS))
            .as("the server exits; stderr:%n%s", stderr())
            .isTrue();
        stdoutReader.join(DEADLINE);
        stderrReader.join(DEADLINE);
        return process.exitValue();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(e);
      }
    }

    void kill() {
      process.destroyForcibly();
    }
  }
}
