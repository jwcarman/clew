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
import static org.jwcarman.clew.examples.support.StdioServer.JSON;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.examples.support.StdioServer;
import org.jwcarman.clew.examples.support.TestKeys;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Launches Trailhead as a subprocess, the way an MCP client does, and talks to it over its real
 * standard input and output.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class StdioExampleTest {

  // The version requests.jsonl names; update both when the spec revises. A server on another
  // version answers with an error, so the tests fail loudly.
  private static final String PROTOCOL_VERSION = "2026-07-28";

  private StdioServer server;

  @AfterEach
  void stopServer() {
    if (server != null) {
      server.kill();
    }
  }

  @Nested
  class Tools {

    @Test
    void server_discover_answers() {
      server = launch();

      server.send(request(1, "server/discover", JSON.createObjectNode(), false));

      JsonNode result = server.result(1);
      assertThat(result.at("/_meta/io.modelcontextprotocol~1serverInfo/name").asString())
          .isEqualTo("trailhead");
      assertThat(result.path("instructions").asString()).contains("find_trails");
    }

    @Test
    void find_trails_returns_trails() {
      server = launch();

      server.send(request(1, "tools/call", findTrails(4), false));

      JsonNode trails = server.result(1).path("structuredContent");
      assertThat(trails.findValuesAsString("id")).containsExactly("fernhollow-loop", "heron-marsh");
    }

    @Test
    void request_permit_round_trips_with_request_state() {
      server = launch();

      server.send(request(1, "tools/call", name("request_permit"), true));
      JsonNode asked = server.result(1);

      assertThat(asked.path("resultType").asString()).isEqualTo("input_required");
      assertThat(asked.at("/inputRequests/permit/method").asString())
          .isEqualTo("elicitation/create");

      ObjectNode retry = name("request_permit");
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
  }

  @Nested
  class Streams {

    @Test
    void stdout_carries_only_protocol_lines() {
      server = launch();

      server.send(request(1, "tools/call", findTrails(20), false));
      server.result(1);
      server.closeInput();

      assertThat(server.awaitExit()).isZero();
      assertThat(server.stdout())
          .isNotEmpty()
          .allSatisfy(line ->
              assertThat(StdioServer.parse(line).path("jsonrpc").asString())
                  .as("a stdout line: %s", line)
                  .isEqualTo("2.0"));
      assertThat(server.stderr()).contains("find_trails: up to 20 miles");
    }

    @Test
    void requests_jsonl_gets_one_response_per_line() throws IOException {
      server = launch();
      List<String> requests = Files.readAllLines(Path.of("requests.jsonl"));

      requests.forEach(server::send);

      // Each request runs on its own thread, so responses are matched by id, not by order.
      for (int id = 1; id <= requests.size(); id++) {
        assertThat(server.result(id)).isNotEmpty();
      }
    }
  }

  @Nested
  class Shutdown {

    @Test
    void closing_stdin_ends_the_process_with_code_0() {
      server = launch();

      server.closeInput();

      await().atMost(Duration.ofSeconds(30)).until(() -> !server.alive());
      assertThat(server.awaitExit()).isZero();
    }
  }

  /**
   * CLEW_ENCRYPTION_ACTIVEKEY is clew.encryption.active-key: an environment variable stays out of
   * the process list, and the key is random for each test JVM, so none is committed.
   */
  private static StdioServer launch() {
    return StdioServer.onClasspath(
        TrailheadStdioApp.class, Map.of("CLEW_ENCRYPTION_ACTIVEKEY", TestKeys.ENCRYPTION_KEY));
  }

  private static ObjectNode name(String tool) {
    return JSON.createObjectNode().put("name", tool);
  }

  private static ObjectNode findTrails(int maxMiles) {
    ObjectNode params = name("find_trails");
    params.putObject("arguments").put("maxMiles", maxMiles);
    return params;
  }

  /** A request with the protocol version and, when asked, the elicitation capability. */
  private static String request(int id, String method, ObjectNode params, boolean elicits) {
    ObjectNode meta = params.putObject("_meta");
    meta.put("io.modelcontextprotocol/protocolVersion", PROTOCOL_VERSION);
    ObjectNode capabilities = meta.putObject("io.modelcontextprotocol/clientCapabilities");
    if (elicits) {
      capabilities.putObject("elicitation");
    }
    ObjectNode message = JSON.createObjectNode().put("jsonrpc", "2.0").put("id", id);
    message.put("method", method);
    message.set("params", params);
    return message.toString();
  }
}
