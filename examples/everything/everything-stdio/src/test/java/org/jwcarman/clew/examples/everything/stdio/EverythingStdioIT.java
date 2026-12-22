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

package org.jwcarman.clew.examples.everything.stdio;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.jwcarman.clew.examples.support.StdioServer.JSON;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.examples.support.StdioServer;
import org.jwcarman.clew.model.server.ProtocolVersion;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Launches clew everything the way an MCP client does and talks to it over its real standard input
 * and output. With {@code clew.everything.stdio.command} unset it runs the app on the test
 * classpath; with it set, it runs that command line (a native binary, or {@code docker run -i --rm
 * <image>}), so the same tests check every way the app ships.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EverythingStdioIT {

  private static final String COMMAND_PROPERTY = "clew.everything.stdio.command";
  private static final String META = "io.modelcontextprotocol/";
  private static final String MAP_VIEW = "ui://labyrinth/map";
  private static final Set<String> TERMINAL = Set.of("completed", "failed", "cancelled");
  private static final Duration TASK_DEADLINE = Duration.ofSeconds(60);
  private static final Duration SHUTDOWN_GRACE = Duration.ofSeconds(10);
  private static final Duration SIGTERM_DEADLINE = Duration.ofSeconds(2);

  private StdioServer server;
  private int nextId = 1;

  @AfterEach
  void stopServer() {
    if (server != null) {
      server.kill();
    }
  }

  @Nested
  class Tools {

    @Test
    void lists_the_same_seven_tools_as_http() {
      launch();

      int id = send("tools/list", JSON.createObjectNode());

      List<String> names = new ArrayList<>();
      server.result(id).path("tools").forEach(tool -> names.add(tool.path("name").asString()));
      assertThat(names)
          .containsExactlyInAnyOrder(
              "measure_thread",
              "describe_room",
              "show_map",
              "unwind_thread",
              "pull_the_thread",
              "walk_the_labyrinth",
              "plan_expedition");
    }

    @Test
    void server_info_carries_the_apps_build_version() {
      launch();

      JsonNode result = server.result(send("tools/list", JSON.createObjectNode()));

      assertThat(result.at("/_meta/io.modelcontextprotocol~1serverInfo/version").asString())
          .as(result.toString())
          .matches("\\d+\\.\\d+\\.\\d+(-SNAPSHOT)?")
          .isNotEqualTo("0.0.0");
    }

    @Test
    void walks_the_labyrinth_as_a_task() {
      launch();
      ObjectNode params = JSON.createObjectNode().put("name", "walk_the_labyrinth");
      params.putObject("arguments").put("corridors", 3);

      JsonNode created = server.result(send("tools/call", params));

      assertThat(created.path("resultType").asString()).as(created.toString()).isEqualTo("task");
      JsonNode task = awaitTask(created.path("taskId").asString());
      assertThat(task.path("status").asString()).as(task.toString()).isEqualTo("completed");
      assertThat(task.at("/result/structuredContent/notes")).hasSize(3);
    }
  }

  @Nested
  class Views {

    @Test
    void reads_the_labyrinth_map_view_from_the_classpath() {
      launch();

      JsonNode contents =
          server
              .result(send("resources/read", JSON.createObjectNode().put("uri", MAP_VIEW)))
              .at("/contents/0");

      assertThat(contents.path("mimeType").asString())
          .as(contents.toString())
          .isEqualTo("text/html;profile=mcp-app");
      assertThat(contents.path("text").asString()).startsWithIgnoringCase("<!doctype html>");
      assertThat(contents.at("/_meta/ui/prefersBorder").isBoolean())
          .as(contents.path("_meta").toString())
          .isTrue();
      assertThat(contents.at("/_meta/ui/prefersBorder").asBoolean()).isTrue();
    }
  }

  @Nested
  class Skills {

    @Test
    void lists_the_labyrinth_guide_over_stdio() {
      launch();

      JsonNode result = server.result(send("skills/list", JSON.createObjectNode()));

      List<String> uris = new ArrayList<>();
      result.path("skills").forEach(skill -> uris.add(skill.path("uri").asString()));
      assertThat(uris)
          .as(result.toString())
          .containsExactly(
              "skill://labyrinth-guide/SKILL.md",
              "skill://labyrinth-guide/expedition-planning/SKILL.md");
    }
  }

  @Nested
  class Streams {

    @Test
    void stdout_carries_only_protocol_messages() {
      launch();
      ObjectNode params = JSON.createObjectNode().put("name", "describe_room");
      params.putObject("arguments").put("room", "bronze-door");
      server.result(send("tools/call", params));
      server.closeInput();

      assertThat(server.awaitExit()).isZero();

      assertThat(server.stdout())
          .isNotEmpty()
          .allSatisfy(line ->
              assertThat(StdioServer.parse(line).path("jsonrpc").asString())
                  .as("a stdout line: %s", line)
                  .isEqualTo("2.0"));
      // The app sets no encryption key, so clew says so, and on standard error.
      assertThat(server.stderr()).contains("ephemeral key");
    }
  }

  @Nested
  class Shutdown {

    @Test
    void exits_zero_within_the_shutdown_grace_when_stdin_closes() {
      launch();
      server.result(send("tools/list", JSON.createObjectNode()));

      server.closeInput();

      await().atMost(SHUTDOWN_GRACE).until(() -> !server.alive());
      assertThat(server.awaitExit()).isZero();
    }

    @Test
    void exits_promptly_on_sigterm() {
      launch();
      server.result(send("tools/list", JSON.createObjectNode()));

      server.terminate();

      await().atMost(SIGTERM_DEADLINE).until(() -> !server.alive());
    }
  }

  /** The app on the test classpath, or the command the property gives. */
  private void launch() {
    String command = System.getProperty(COMMAND_PROPERTY);
    server =
        command == null || command.isBlank()
            ? StdioServer.onClasspath(EverythingStdioApp.class, Map.of())
            : StdioServer.command(List.of(command.strip().split("\\s+")), Map.of());
  }

  /** Sends a request with the protocol version and the tasks and elicitation capabilities. */
  private int send(String method, ObjectNode params) {
    int id = nextId++;
    ObjectNode meta = params.putObject("_meta");
    meta.put(META + "protocolVersion", ProtocolVersion.CURRENT);
    ObjectNode capabilities = meta.putObject(META + "clientCapabilities");
    capabilities.putObject("elicitation");
    capabilities.putObject("extensions").putObject(META + "tasks");
    ObjectNode message = JSON.createObjectNode().put("jsonrpc", "2.0").put("id", id);
    message.put("method", method);
    message.set("params", params);
    server.send(message.toString());
    return id;
  }

  /** Polls {@code tasks/get} until the task is completed, failed or cancelled. */
  private JsonNode awaitTask(String taskId) {
    return await()
        .atMost(TASK_DEADLINE)
        .pollInterval(Duration.ofMillis(100))
        .until(
            () -> server.result(send("tasks/get", JSON.createObjectNode().put("taskId", taskId))),
            task -> TERMINAL.contains(task.path("status").asString()));
  }
}
