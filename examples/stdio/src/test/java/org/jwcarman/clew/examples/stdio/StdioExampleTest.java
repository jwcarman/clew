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

package org.jwcarman.clew.examples.stdio;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Launches Trailhead as a subprocess, the way an MCP client does, and talks to it over its real
 * standard input and output. Standard error is read on its own thread.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class StdioExampleTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Duration DEADLINE = Duration.ofSeconds(60);
  // The version requests.jsonl names; a server on another version answers with an error.
  private static final String PROTOCOL_VERSION = "2026-07-28";
  private static final String ELICITATION = "elicitation";

  private Server server;

  @AfterEach
  void stopServer() {
    if (server != null) {
      server.kill();
    }
  }

  @Test
  void server_discover_answers() {
    server = new Server();

    server.send(request(1, "server/discover", JSON.createObjectNode(), false));

    JsonNode result = server.result(1);
    assertThat(result.at("/_meta/io.modelcontextprotocol~1serverInfo/name").asString())
        .isEqualTo("trailhead");
    assertThat(result.path("instructions").asString()).contains("find_trails");
  }

  @Test
  void find_trails_returns_trails() {
    server = new Server();
    ObjectNode params = JSON.createObjectNode().put("name", "find_trails");
    params.putObject("arguments").put("maxMiles", 4);

    server.send(request(1, "tools/call", params, false));

    JsonNode trails = server.result(1).path("structuredContent");
    assertThat(trails.findValuesAsString("id")).containsExactly("fernhollow-loop", "heron-marsh");
  }

  @Test
  void request_permit_round_trips_with_request_state() {
    server = new Server();
    ObjectNode first = JSON.createObjectNode().put("name", "request_permit");

    server.send(request(1, "tools/call", first, true));
    JsonNode asked = server.result(1);

    assertThat(asked.path("resultType").asString()).isEqualTo("input_required");
    assertThat(asked.at("/inputRequests/permit/method").asString()).isEqualTo("elicitation/create");

    ObjectNode retry = JSON.createObjectNode().put("name", "request_permit");
    retry.put("requestState", asked.path("requestState").asString());
    ObjectNode content =
        retry
            .putObject("inputResponses")
            .putObject("permit")
            .put("action", "accept")
            .putObject("content");
    content.put("trailhead", "heron-marsh").put("partySize", 3);
    server.send(request(2, "tools/call", retry, true));

    assertThat(server.result(2).at("/content/0/text").asString())
        .isEqualTo("Permit requested for 3 at heron-marsh.");
  }

  @Test
  void stdout_carries_only_protocol_lines() {
    server = new Server();
    ObjectNode params = JSON.createObjectNode().put("name", "find_trails");
    params.putObject("arguments").put("maxMiles", 20);

    server.send(request(1, "tools/call", params, false));
    server.result(1);
    server.closeInput();

    assertThat(server.awaitExit()).isZero();
    assertThat(server.stdout())
        .isNotEmpty()
        .allSatisfy(
            line -> assertThat(JSON.readTree(line).path("jsonrpc").asString()).isEqualTo("2.0"));
    assertThat(server.stderr()).contains("find_trails: up to 20 miles");
  }

  @Test
  void requests_jsonl_gets_one_response_per_line() throws IOException {
    server = new Server();
    List<String> requests = Files.readAllLines(Path.of("requests.jsonl"));

    requests.forEach(server::send);

    for (int id = 1; id <= requests.size(); id++) {
      assertThat(server.result(id)).isNotEmpty();
    }
  }

  @Test
  void closing_stdin_ends_the_process_with_code_0() {
    server = new Server();

    server.closeInput();

    await().atMost(Duration.ofSeconds(30)).until(() -> !server.alive());
    assertThat(server.awaitExit()).isZero();
  }

  /** A request with the protocol version and, when asked, the elicitation capability. */
  private static String request(int id, String method, ObjectNode params, boolean elicits) {
    ObjectNode meta = params.putObject("_meta");
    meta.put("io.modelcontextprotocol/protocolVersion", PROTOCOL_VERSION);
    ObjectNode capabilities = meta.putObject("io.modelcontextprotocol/clientCapabilities");
    if (elicits) {
      capabilities.putObject(ELICITATION);
    }
    ObjectNode message = JSON.createObjectNode().put("jsonrpc", "2.0").put("id", id);
    message.put("method", method);
    message.set("params", params);
    return message.toString();
  }

  /** The server subprocess: its pipes, and the threads that read them. */
  private static final class Server {

    private final Process process;
    private final OutputStream stdin;
    private final BlockingQueue<String> lines = new LinkedBlockingQueue<>();
    private final List<String> stdout = new ArrayList<>();
    private final StringBuilder stderr = new StringBuilder();
    private final Thread stdoutReader;
    private final Thread stderrReader;

    Server() {
      // The test JVM's own java and classpath, so no jar has to be built first.
      List<String> command =
          List.of(
              Path.of(System.getProperty("java.home"), "bin", "java").toString(),
              "-cp",
              System.getProperty("java.class.path"),
              TrailheadStdioApp.class.getName(),
              // A fixed key for the test only: real apps generate their own (openssl rand -base64
              // 32).
              "--clew.replay.active-key=ACV4YqiQ6/Jo8fQZFeHDQFWqX538EydlODrKpQhHR2U=");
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

    boolean alive() {
      return process.isAlive();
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

    /** Returns the result of request {@code id}, which must not be an error. */
    JsonNode result(int id) {
      try {
        String line = lines.poll(DEADLINE.toMillis(), TimeUnit.MILLISECONDS);
        assertThat(line).as("a line on stdout; stderr:%n%s", stderr()).isNotNull();
        JsonNode response = JSON.readTree(line);
        assertThat(response.path("id").asInt()).isEqualTo(id);
        assertThat(response.has("error")).as(line).isFalse();
        return response.path("result");
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(e);
      }
    }

    /** Waits for the process to exit and its output to be read; returns its exit code. */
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
