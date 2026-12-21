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

package org.jwcarman.clew.examples.apps;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.boot.test.context.SpringBootTest.WebEnvironment.RANDOM_PORT;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.examples.support.McpTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Drives the running trail-cards server: one view, ui://trail, and the two tools linked to it. */
@SpringBootTest(
    webEnvironment = RANDOM_PORT,
    properties = {"spring.main.banner-mode=off", "logging.level.root=WARN"})
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class AppsExampleTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String VIEW = "ui://trail";
  private static final String APP_MIME_TYPE = "text/html;profile=mcp-app";
  private static final String SHOW_TRAIL = "show_trail";
  private static final String COMPARE_TRAILS = "compare_trails";
  private static final String IS_ERROR = "isError";

  @LocalServerPort private int port;

  private McpTestClient client;

  @BeforeEach
  void connect() {
    client = new McpTestClient(URI.create("http://localhost:" + port + "/mcp"));
  }

  @Nested
  class The_trail_view {

    @Test
    void show_trail_links_the_card_view() {
      JsonNode link = tool(client.withApps(), SHOW_TRAIL).at("/_meta/ui");

      assertThat(link.path("resourceUri").asString()).as(link.toString()).isEqualTo(VIEW);
      assertThat(link.has("visibility")).isFalse();
    }

    @Test
    void compare_trails_is_app_only() {
      JsonNode link = tool(client.withApps(), COMPARE_TRAILS).at("/_meta/ui");

      assertThat(link.path("resourceUri").asString()).as(link.toString()).isEqualTo(VIEW);
      assertThat(strings(link.path("visibility"))).containsExactly("app");
    }

    @Test
    void the_view_is_served_as_an_app() {
      JsonNode contents = client.readResource(VIEW).result().at("/contents/0");

      assertThat(contents.path("mimeType").asString()).isEqualTo(APP_MIME_TYPE);
      assertThat(contents.path("text").asString()).startsWithIgnoringCase("<!doctype html>");
      assertThat(contents.at("/_meta/ui/prefersBorder").isBoolean())
          .as(contents.path("_meta").toString())
          .isTrue();
      assertThat(contents.at("/_meta/ui/prefersBorder").asBoolean()).isTrue();
    }

    /** The bundle inlines third-party code, so it must carry each package's license notice. */
    @Test
    void the_view_carries_the_licenses_of_the_code_it_bundles() {
      String html = client.readResource(VIEW).result().at("/contents/0/text").asString();

      assertThat(html)
          .contains("@modelcontextprotocol/ext-apps 2.2.0 (MIT)")
          .contains("@modelcontextprotocol/client 2.6.0 (Apache-2.0)")
          .contains("@modelcontextprotocol/core 2.6.0 (Apache-2.0)")
          .contains("zod 4.6.7 (MIT)")
          .contains("Copyright (c) 2024-2025 Model Context Protocol a Series of LF Projects, LLC.")
          .contains("Copyright (c) 2025 Colin McDonnell")
          .contains("Permission is hereby granted, free of charge")
          .contains("Apache License");
    }
  }

  @Nested
  class Show_trail {

    @Test
    void a_text_only_client_gets_the_summary() {
      JsonNode result = client.callTool(SHOW_TRAIL, Map.of("name", "cinder-ridge")).result();

      assertThat(result.path(IS_ERROR).asBoolean()).as(result.toString()).isFalse();
      assertThat(text(result)).isEqualTo("Cinder Ridge: 11 miles, 3,040 ft of climb, hard.");
      JsonNode card = result.path("structuredContent");
      assertThat(card.path("profile")).hasSize(12);
      assertThat(card.path("climbFeet").asInt()).isEqualTo(3040);
    }

    @Test
    void the_climb_is_the_sum_of_the_rises_in_the_profile() {
      for (String id : List.of("fernhollow-loop", "cinder-ridge", "heron-marsh", "lantern-gap")) {
        JsonNode card =
            client.callTool(SHOW_TRAIL, Map.of("name", id)).result().path("structuredContent");

        JsonNode profile = card.path("profile");
        assertThat(profile).as(id).hasSize(card.path("miles").asInt() + 1);
        int climb = 0;
        for (int i = 1; i < profile.size(); i++) {
          climb +=
              Math.max(
                  0, profile.get(i).path("feet").asInt() - profile.get(i - 1).path("feet").asInt());
          assertThat(profile.get(i).path("mile").asDouble()).as(id).isEqualTo(i);
        }
        assertThat(card.path("climbFeet").asInt()).as(id).isEqualTo(climb);
      }
    }

    @Test
    void an_unknown_trail_is_a_tool_error() {
      JsonNode result = client.callTool(SHOW_TRAIL, Map.of("name", "nowhere")).result();

      assertThat(result.path(IS_ERROR).asBoolean()).as(result.toString()).isTrue();
      assertThat(text(result))
          .contains("fernhollow-loop")
          .contains("cinder-ridge")
          .contains("heron-marsh")
          .contains("lantern-gap");
    }
  }

  @Nested
  class Compare_trails {

    @Test
    void the_view_gets_both_cards() {
      JsonNode result =
          client
              .withApps()
              .callTool(COMPARE_TRAILS, Map.of("a", "lantern-gap", "b", "cinder-ridge"))
              .result();

      assertThat(result.path(IS_ERROR).asBoolean()).as(result.toString()).isFalse();
      assertThat(text(result)).isEqualTo("Compared Lantern Gap with Cinder Ridge.");
      assertThat(result.at("/structuredContent/first/id").asString()).isEqualTo("lantern-gap");
      assertThat(result.at("/structuredContent/second/id").asString()).isEqualTo("cinder-ridge");
      assertThat(result.at("/structuredContent/second/profile")).hasSize(12);
    }

    @Test
    void an_unknown_trail_is_a_tool_error() {
      JsonNode result =
          client
              .withApps()
              .callTool(COMPARE_TRAILS, Map.of("a", "lantern-gap", "b", "nowhere"))
              .result();

      assertThat(result.path(IS_ERROR).asBoolean()).as(result.toString()).isTrue();
      assertThat(text(result)).contains("cinder-ridge");
    }
  }

  private static JsonNode tool(McpTestClient lister, String name) {
    for (JsonNode tool :
        lister.send("tools/list", null, JSON.createObjectNode()).result().path("tools")) {
      if (name.equals(tool.path("name").asString())) {
        return tool;
      }
    }
    throw new AssertionError("No tools/list entry named " + name);
  }

  private static String text(JsonNode result) {
    return result.at("/content/0/text").asString();
  }

  private static List<String> strings(JsonNode array) {
    List<String> values = new ArrayList<>();
    array.forEach(value -> values.add(value.asString()));
    return values;
  }
}
