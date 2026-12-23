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

package org.jwcarman.clew.examples.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.boot.test.context.SpringBootTest.WebEnvironment.RANDOM_PORT;

import java.net.URI;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.examples.support.McpResponse;
import org.jwcarman.clew.examples.support.McpTestClient;
import org.jwcarman.clew.examples.support.TestKeys;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

/** Drives the running Trailhead server with real MCP requests over HTTP. */
@SpringBootTest(
    webEnvironment = RANDOM_PORT,
    properties = {"spring.main.banner-mode=off", "logging.level.root=WARN"})
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class HttpExampleTest {

  @LocalServerPort private int port;

  private McpTestClient client;

  @DynamicPropertySource
  static void replayKey(DynamicPropertyRegistry registry) {
    registry.add(TestKeys.ENCRYPTION_KEY_PROPERTY, () -> TestKeys.ENCRYPTION_KEY);
  }

  @BeforeEach
  void connect() {
    client = new McpTestClient(URI.create("http://localhost:" + port + "/mcp"));
  }

  @Test
  void server_discover_names_trailhead() {
    JsonNode result = client.discover().result();

    assertThat(result.at("/_meta/io.modelcontextprotocol~1serverInfo/name").asString())
        .isEqualTo("trailhead");
    assertThat(result.path("instructions").asString()).contains("find_trails");
  }

  @Nested
  class Tools {

    @Test
    void find_trails_filters_by_difficulty() {
      McpResponse response =
          client.callTool("find_trails", Map.of("query", Map.of("difficulty", "EASY")));

      assertThat(response.result().path("isError").asBoolean()).isFalse();
      assertThat(trailIds(response.result()))
          .containsExactlyInAnyOrder("heron-marsh", "fernhollow-loop");
    }

    @Test
    void an_out_of_range_argument_is_a_tool_error() {
      JsonNode result =
          client.callTool("find_trails", Map.of("query", Map.of("maxMiles", 99))).result();

      assertThat(result.path("isError").asBoolean()).isTrue();
      assertThat(text(result)).contains("maxMiles");
    }

    @Test
    void plan_hike_runs_both_steps() {
      JsonNode result = client.callTool("plan_hike", Map.of("trailId", "heron-marsh")).result();

      assertThat(text(result))
          .contains("Heron Marsh")
          .contains("Forecast: clear")
          .contains("Route: 4 miles");
    }
  }

  @Nested
  class UnknownTrails {

    @Test
    void plan_hike_for_an_unknown_trail_is_a_tool_error() {
      JsonNode result = client.callTool("plan_hike", Map.of("trailId", "nowhere")).result();

      assertThat(result.path("isError").asBoolean()).isTrue();
      assertThat(text(result)).contains("trails://index");
    }

    @Test
    void a_resource_for_an_unknown_trail_is_not_found() {
      assertThat(client.readResource("trails://nowhere").error().path("message").asString())
          .isEqualTo("Resource not found");
    }

    @Test
    void a_briefing_for_an_unknown_trail_is_invalid_params() {
      assertThat(
              client
                  .getPrompt("hike_briefing", Map.of("trailId", "nowhere"))
                  .error()
                  .path("code")
                  .asInt())
          .isEqualTo(-32602);
    }
  }

  @Nested
  class Resources {

    @Test
    void the_index_and_a_trail_resource_read() {
      String index = firstContent(client.readResource("trails://index").result());
      String trail = firstContent(client.readResource("trails://cinder-ridge").result());

      assertThat(index.lines().filter(line -> line.startsWith("- "))).hasSize(4);
      assertThat(trail).contains("Cinder Ridge");
    }
  }

  @Nested
  class Prompts {

    @Test
    void hike_briefing_defaults_the_pace() {
      JsonNode result =
          client.getPrompt("hike_briefing", Map.of("trailId", "lantern-gap")).result();

      assertThat(result.at("/messages/0/content/text").asString())
          .contains("Lantern Gap")
          .contains("steady pace");
    }
  }

  @Nested
  class Elicitation {

    private static final String TOOL = "request_permit";

    @Test
    void request_permit_offers_trailheads_with_a_default() {
      JsonNode result = client.callTool(TOOL, Map.of()).result();

      assertThat(result.path("resultType").asString()).isEqualTo("input_required");
      JsonNode properties = result.at("/inputRequests/permit/params/requestedSchema/properties");
      assertThat(properties.at("/trailhead/oneOf")).hasSize(4);
      assertThat(properties.at("/partySize/default").asInt()).isEqualTo(2);
    }

    @Test
    void request_permit_completes_with_an_answer() {
      String requestState =
          client.callTool(TOOL, Map.of()).result().path("requestState").asString();
      Map<String, Object> answer =
          Map.of(
              "permit",
              Map.of(
                  "action",
                  "accept",
                  "content",
                  Map.of("trailhead", "lantern-gap", "partySize", 3, "date", "2027-05-01")));

      JsonNode result = client.callTool(TOOL, Map.of(), requestState, answer).result();

      assertThat(text(result)).isEqualTo("Permit requested for 3 at Lantern Gap on 2027-05-01.");
    }

    @Test
    void declining_the_form_is_a_tool_error_that_says_so() {
      String requestState =
          client.callTool(TOOL, Map.of()).result().path("requestState").asString();

      JsonNode result =
          client
              .callTool(TOOL, Map.of(), requestState, Map.of("permit", Map.of("action", "decline")))
              .result();

      assertThat(result.path("isError").asBoolean()).isTrue();
      assertThat(text(result)).contains("The user declined the request");
    }
  }

  private static String text(JsonNode result) {
    return result.at("/content/0/text").asString();
  }

  private static String firstContent(JsonNode result) {
    return result.at("/contents/0/text").asString();
  }

  private static List<String> trailIds(JsonNode result) {
    return result
        .path("structuredContent")
        .valueStream()
        .map(t -> t.path("id").asString())
        .toList();
  }
}
