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

package org.jwcarman.clew.examples.everything.http;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.examples.support.McpResponse;
import org.jwcarman.clew.examples.support.McpTestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * What clew everything does, checked over Streamable HTTP. A test class extends it and supplies the
 * server's MCP endpoint; JUnit runs the nested groups below against that server. {@link
 * EverythingHttpTest} runs them against the app on the JVM, and {@link EverythingHttpRemoteIT}
 * against a native binary or a container, so nothing here depends on how the server was started.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
abstract class EverythingHttpScenarios {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String ROOM_TEMPLATE = "labyrinth://rooms/{room}";
  private static final String ERROR_META = "org.jwcarman.clew/error";
  private static final String IS_ERROR = "isError";
  private static final String PLAN_EXPEDITION = "plan_expedition";
  private static final String EXPEDITION = "expedition";
  private static final String MAP_VIEW = "ui://labyrinth/map";
  private static final String APP_MIME_TYPE = "text/html;profile=mcp-app";
  private static final String APPS_EXTENSION = "io.modelcontextprotocol/ui";
  private static final String DESCRIBE_ROOM = "describe_room";
  private static final String SHOW_MAP = "show_map";
  private static final String UNWIND_THREAD = "unwind_thread";
  private static final String SKILLS_EXTENSION = "io.modelcontextprotocol/skills";
  private static final String GUIDE = "skill://labyrinth-guide/SKILL.md";
  private static final String PLANNING = "skill://labyrinth-guide/expedition-planning/SKILL.md";
  private static final String ROOMS = "skill://labyrinth-guide/reference/rooms.md";
  private static final String GUIDE_FOLDER = "skill://labyrinth-guide";
  private static final String DIRECTORY = "inode/directory";

  private McpTestClient client;

  /** Returns the server's MCP endpoint, used as given: {@code http://localhost:8098/mcp}, say. */
  protected abstract URI mcpUri();

  @BeforeEach
  void connect() {
    client = new McpTestClient(mcpUri());
  }

  @Nested
  class ToolsList {

    @Test
    void tools_list_names_all_seven_tools_with_input_schemas() {
      JsonNode tools =
          client.send("tools/list", null, JSON.createObjectNode()).result().path("tools");

      List<String> names = new ArrayList<>();
      tools.forEach(tool -> names.add(tool.path("name").asString()));
      assertThat(names)
          .containsExactlyInAnyOrder(
              "measure_thread",
              DESCRIBE_ROOM,
              SHOW_MAP,
              UNWIND_THREAD,
              "pull_the_thread",
              "walk_the_labyrinth",
              "plan_expedition");
      tools.forEach(tool ->
          assertThat(tool.at("/inputSchema/type").asString())
              .as(tool.toString())
              .isEqualTo("object"));
    }
  }

  @Nested
  class ServerInfo {

    @Test
    void server_info_carries_the_apps_build_version() {
      JsonNode result = client.send("tools/list", null, JSON.createObjectNode()).result();

      assertThat(result.at("/_meta/io.modelcontextprotocol~1serverInfo/version").asString())
          .as(result.toString())
          .matches("\\d+\\.\\d+\\.\\d+(-SNAPSHOT)?")
          .isNotEqualTo("0.0.0");
    }
  }

  @Nested
  class MeasureThread {

    @Test
    void measure_thread_measures_the_corridors() {
      JsonNode result = client.callTool("measure_thread", Map.of("corridors", 4)).result();

      assertThat(result.path(IS_ERROR).asBoolean()).as(result.toString()).isFalse();
      assertThat(text(result)).isEqualTo("4 corridors take 120 metres of thread.");
    }

    @Test
    void measure_thread_rejects_zero_with_a_tool_error_naming_the_limit() {
      McpResponse response = client.callTool("measure_thread", Map.of("corridors", 0));

      assertThat(response.error().isMissingNode()).as(response.body().toString()).isTrue();
      assertThat(response.result().path(IS_ERROR).asBoolean()).isTrue();
      assertThat(text(response.result())).contains("/corridors").contains("minimum");
    }
  }

  @Nested
  class DescribeRoom {

    @Test
    void describe_room_gives_the_model_a_sentence_and_the_view_the_room_highlighted() {
      JsonNode result = client.callTool(DESCRIBE_ROOM, Map.of("room", "bronze-door")).result();

      assertThat(result.path(IS_ERROR).asBoolean()).as(result.toString()).isFalse();
      assertThat(result.path("content")).hasSize(1);
      assertThat(text(result))
          .isEqualTo(
              "The Bronze Door has exits to gallery-of-masks, well-of-stars and bull-court.");
      JsonNode view = result.path("structuredContent");
      assertThat(view.path("current").asString()).isEqualTo("bronze-door");
      assertThat(view.path("rooms")).hasSize(8);
      JsonNode schema = tool(DESCRIBE_ROOM).path("outputSchema");
      assertThat(schema.path("properties").propertyNames())
          .containsExactlyInAnyOrder("rooms", "current");
      assertThat(tool(DESCRIBE_ROOM).at("/annotations/readOnlyHint").asBoolean()).isTrue();
    }

    @Test
    void describe_room_with_an_unknown_room_is_a_tool_error() {
      JsonNode result = client.callTool(DESCRIBE_ROOM, Map.of("room", "nowhere")).result();

      assertThat(result.path(IS_ERROR).asBoolean()).as(result.toString()).isTrue();
      assertThat(text(result)).contains("labyrinth://map");
    }
  }

  @Nested
  class ShowMap {

    @Test
    void show_map_gives_the_model_a_text_map_and_the_view_the_rooms() {
      JsonNode result = client.withApps().callTool(SHOW_MAP, Map.of()).result();

      assertThat(result.path("content")).as(result.toString()).hasSize(1);
      assertThat(result.at("/content/0/type").asString()).isEqualTo("text");
      assertThat(text(result))
          .startsWith("The labyrinth has 8 rooms. You are in the Entrance.")
          .contains("Bronze Door: exits to gallery-of-masks, well-of-stars and bull-court.");
      JsonNode view = result.path("structuredContent");
      assertThat(view.path("rooms")).hasSize(8);
      assertThat(view.path("current").asString()).isEqualTo("entrance");
      view.path("rooms")
          .forEach(room -> assertThat(text(result)).contains(room.path("name").asString()));
      assertThat(tool(SHOW_MAP).at("/outputSchema/properties").propertyNames())
          .containsExactlyInAnyOrder("rooms", "current");
    }

    /** MCP Apps degrade gracefully: the same result goes to every client, view or not. */
    @Test
    void a_plain_client_gets_the_same_show_map_result_as_a_ui_client() {
      JsonNode plain = client.callTool(SHOW_MAP, Map.of()).result();
      JsonNode ui = client.withApps().callTool(SHOW_MAP, Map.of()).result();

      assertThat(plain.path("content")).isEqualTo(ui.path("content"));
      assertThat(plain.path("structuredContent")).isEqualTo(ui.path("structuredContent"));
    }
  }

  @Nested
  class LabyrinthMapView {

    @Test
    void a_ui_client_sees_the_map_view_and_unwind_thread() {
      McpTestClient ui = client.withApps();

      JsonNode unwind = tool(ui, UNWIND_THREAD);
      assertThat(unwind.at("/_meta/ui/resourceUri").asString()).isEqualTo(MAP_VIEW);
      assertThat(strings(unwind.at("/_meta/ui/visibility"))).containsExactly("app");
      for (String linked : List.of(DESCRIBE_ROOM, SHOW_MAP)) {
        JsonNode link = tool(ui, linked).at("/_meta/ui");
        assertThat(link.path("resourceUri").asString()).as(linked).isEqualTo(MAP_VIEW);
        assertThat(link.has("visibility")).as(linked).isFalse();
      }
      JsonNode view = resource(ui, MAP_VIEW);
      assertThat(view.path("mimeType").asString()).isEqualTo(APP_MIME_TYPE);
      JsonNode contents = ui.readResource(MAP_VIEW).result().at("/contents/0");
      assertThat(contents.path("mimeType").asString()).isEqualTo(APP_MIME_TYPE);
      assertThat(contents.path("text").asString()).startsWithIgnoringCase("<!doctype html>");
    }

    /** The view's own {@code _meta.ui}, configured in application.properties, on both paths. */
    @Test
    void the_map_view_carries_its_configured_ui_meta() {
      JsonNode listed = resource(client, MAP_VIEW);
      JsonNode contents = client.readResource(MAP_VIEW).result().at("/contents/0");

      assertThat(listed.at("/_meta/ui/prefersBorder").isBoolean()).as(listed.toString()).isTrue();
      assertThat(listed.at("/_meta/ui/prefersBorder").asBoolean()).isTrue();
      assertThat(contents.at("/_meta/ui/prefersBorder").isBoolean())
          .as(contents.path("_meta").toString())
          .isTrue();
      assertThat(contents.at("/_meta/ui/prefersBorder").asBoolean()).isTrue();
    }

    /** The bundle inlines third-party code, so it must carry each package's license notice. */
    @Test
    void the_map_view_carries_the_licenses_of_the_code_it_bundles() {
      String html = client.readResource(MAP_VIEW).result().at("/contents/0/text").asString();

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

    @Test
    void a_plain_client_lists_unwind_thread() {
      assertThat(strings(tool(client, UNWIND_THREAD).at("/_meta/ui/visibility")))
          .containsExactly("app");
    }

    @Test
    void discover_carries_the_apps_extension() {
      JsonNode result = client.discover().result();

      assertThat(
              strings(result.at("/capabilities/extensions").path(APPS_EXTENSION).path("mimeTypes")))
          .as(result.toString())
          .containsExactly(APP_MIME_TYPE);
    }

    @Test
    void unwind_thread_gives_the_shortest_path_from_the_entrance() {
      JsonNode result =
          client.withApps().callTool(UNWIND_THREAD, Map.of("room", "minotaurs-den")).result();

      assertThat(result.path(IS_ERROR).asBoolean()).as(result.toString()).isFalse();
      assertThat(strings(result.at("/structuredContent/rooms")))
          .containsExactly(
              "entrance",
              "hall-of-echoes",
              "gallery-of-masks",
              "bronze-door",
              "bull-court",
              "minotaurs-den");
      assertThat(text(result))
          .isEqualTo(
              "The thread runs Entrance → Hall of Echoes → Gallery of Masks → Bronze Door → Bull"
                  + " Court → Minotaur's Den.");
    }

    @Test
    void unwind_thread_to_the_entrance_is_the_entrance_alone() {
      JsonNode result =
          client.withApps().callTool(UNWIND_THREAD, Map.of("room", "entrance")).result();

      assertThat(strings(result.at("/structuredContent/rooms"))).containsExactly("entrance");
      assertThat(text(result)).isEqualTo("The thread is tied at the Entrance.");
    }

    @Test
    void unwind_thread_with_an_unknown_room_is_a_tool_error() {
      JsonNode result =
          client.withApps().callTool(UNWIND_THREAD, Map.of("room", "nowhere")).result();

      assertThat(result.path(IS_ERROR).asBoolean()).as(result.toString()).isTrue();
      assertThat(text(result)).contains("labyrinth://map");
    }
  }

  @Nested
  class PullTheThread {

    @Test
    void pull_the_thread_returns_is_error_with_its_message() {
      JsonNode result = client.callTool("pull_the_thread", Map.of()).result();

      assertThat(result.path(IS_ERROR).asBoolean()).as(result.toString()).isTrue();
      assertThat(text(result)).contains("snagged").contains("walk_the_labyrinth");
      JsonNode error = result.path("_meta").path(ERROR_META);
      assertThat(error.path("code").asString()).isEqualTo("THREAD_SNAGGED");
      assertThat(error.at("/details/room").asString()).isEqualTo("hall-of-echoes");
    }
  }

  @Nested
  class WalkTheLabyrinth {

    @Test
    void walk_the_labyrinth_returns_a_task_that_completes_with_one_step_per_corridor() {
      JsonNode created = client.callTool("walk_the_labyrinth", Map.of("corridors", 3)).result();
      assertThat(created.path("resultType").asString()).as(created.toString()).isEqualTo("task");

      JsonNode task = client.awaitTask(created.path("taskId").asString());

      assertThat(task.path("status").asString()).as(task.toString()).isEqualTo("completed");
      JsonNode walk = task.at("/result/structuredContent");
      assertThat(strings(walk.path("notes")))
          .containsExactly(
              "Corridor 1: the thread runs on",
              "Corridor 2: the thread runs on",
              "Corridor 3: the thread runs on");
    }

    /** After {@code tasks/cancel} the walk's loop exits and the task ends {@code cancelled}. */
    @Test
    void walk_the_labyrinth_can_be_cancelled() {
      String taskId =
          client
              .callTool("walk_the_labyrinth", Map.of("corridors", 20))
              .result()
              .path("taskId")
              .asString();

      McpResponse cancel = client.send("tasks/cancel", taskId, taskParams(taskId));

      assertThat(cancel.error().isMissingNode()).as(cancel.body().toString()).isTrue();
      assertThat(client.awaitTask(taskId).path("status").asString()).isEqualTo("cancelled");
    }

    @Test
    void an_unknown_task_id_gets_a_clean_error() {
      String taskId = "no-such-task";

      McpResponse response = client.send("tasks/get", taskId, taskParams(taskId));

      assertThat(response.status()).as(response.body().toString()).isLessThan(500);
      assertThat(response.error().path("code").asInt()).isEqualTo(-32602);
      assertThat(response.error().path("message").asString()).isEqualTo("Task not found");
    }
  }

  @Nested
  class PlanExpedition {

    @Test
    void plan_expedition_asks_with_a_form_then_answers_on_retry() {
      JsonNode asked = client.callTool(PLAN_EXPEDITION, Map.of()).result();
      assertThat(asked.path("resultType").asString())
          .as(asked.toString())
          .isEqualTo("input_required");
      JsonNode properties = asked.at("/inputRequests/expedition/params/requestedSchema/properties");
      assertThat(properties.at("/startRoom/oneOf")).hasSize(8);
      assertThat(properties.at("/startRoom/title").asString()).isEqualTo("Starting room");
      assertThat(properties.at("/torches/default").asInt()).isEqualTo(2);
      assertThat(properties.at("/torches/maximum").asInt()).isEqualTo(6);

      Map<String, Object> answer =
          Map.of(
              EXPEDITION,
              Map.of(
                  "action",
                  "accept",
                  "content",
                  Map.of("startRoom", "sunken-stair", "torches", 3)));
      JsonNode answered =
          client
              .callTool(PLAN_EXPEDITION, Map.of(), asked.path("requestState").asString(), answer)
              .result();

      assertThat(text(answered))
          .isEqualTo("The thread is tied at the Sunken Stair, and you carry 3 torches.");
    }

    @Test
    void plan_expedition_refuses_a_room_outside_its_choices() {
      String requestState = askForAnExpedition();
      Map<String, Object> answer =
          Map.of(
              EXPEDITION,
              Map.of("action", "accept", "content", Map.of("startRoom", "nowhere", "torches", 3)));

      JsonNode error = client.callTool(PLAN_EXPEDITION, Map.of(), requestState, answer).error();

      assertThat(error.path("code").asInt()).as(error.toString()).isEqualTo(-32602);
      assertThat(error.path("message").asString()).isEqualTo("Invalid input response 'expedition'");
    }

    @Test
    void declining_the_plan_expedition_form_is_a_tool_error_the_model_sees() {
      String requestState = askForAnExpedition();
      Map<String, Object> answer = Map.of(EXPEDITION, Map.of("action", "decline"));

      JsonNode result = client.callTool(PLAN_EXPEDITION, Map.of(), requestState, answer).result();

      assertThat(result.path(IS_ERROR).asBoolean()).as(result.toString()).isTrue();
      assertThat(text(result)).contains("The user declined the request");
    }
  }

  @Nested
  class MapResource {

    @Test
    void the_map_resource_lists_every_room() {
      String map =
          client.readResource("labyrinth://map").result().at("/contents/0/text").asString();

      assertThat(map.lines().filter(line -> line.startsWith("- "))).hasSize(8);
      assertThat(map).contains("Minotaur's Den");
    }
  }

  @Nested
  class RoomTemplate {

    @Test
    void the_room_template_reads_one_room() {
      JsonNode contents =
          client.readResource("labyrinth://rooms/well-of-stars").result().at("/contents/0");

      assertThat(contents.path("uri").asString()).isEqualTo("labyrinth://rooms/well-of-stars");
      assertThat(contents.path("text").asString())
          .contains("Well of Stars")
          .contains("sunken-stair");
    }

    @Test
    void the_room_template_for_an_unknown_room_is_not_found() {
      JsonNode error = client.readResource("labyrinth://rooms/nowhere").error();

      assertThat(error.path("message").asString())
          .as(error.toString())
          .isEqualTo("Resource not found");
    }

    @Test
    void the_room_template_completes_room_names_by_prefix() {
      ObjectNode ref =
          JSON.createObjectNode().put("type", "ref/resource").put("uri", ROOM_TEMPLATE);

      assertThat(complete(ref, "b")).containsExactly("bronze-door", "bull-court");
    }
  }

  @Nested
  class EscapePlan {

    @Test
    void escape_plan_completes_room_names_by_prefix() {
      ObjectNode ref = JSON.createObjectNode().put("type", "ref/prompt").put("name", "escape_plan");

      assertThat(complete(ref, "s")).containsExactly("sunken-stair");
    }

    @Test
    void escape_plan_renders_with_and_without_its_optional_argument() {
      String alone = promptText(Map.of("room", "bull-court"));
      String accompanied = promptText(Map.of("room", "bull-court", "companion", "Daedalus"));

      assertThat(alone).contains("Bull Court").contains("with Theseus");
      assertThat(accompanied).contains("Bull Court").contains("with Daedalus");
    }

    @Test
    void escape_plan_for_an_unknown_room_is_invalid_params() {
      JsonNode error = client.getPrompt("escape_plan", Map.of("room", "nowhere")).error();

      assertThat(error.path("code").asInt()).as(error.toString()).isEqualTo(-32602);
    }
  }

  @Nested
  class Skills {

    @Test
    void discover_carries_the_skills_extension() {
      JsonNode result = client.discover().result();

      assertThat(result.at("/capabilities/extensions").path(SKILLS_EXTENSION))
          .as(result.toString())
          .isEqualTo(JSON.createObjectNode().put("directoryRead", true));
      assertThat(result.path("instructions").asString()).contains(GUIDE);
    }

    @Test
    void skills_list_names_the_guide_and_its_nested_skill() {
      JsonNode result = client.listSkills().result();

      assertThat(uris(result.path("skills")))
          .as(result.toString())
          .containsExactly(GUIDE, PLANNING);
      assertThat(result.path("ttlMs").asLong()).isEqualTo(300_000L);
      assertThat(result.path("cacheScope").asString()).isEqualTo("public");
      assertThat(uris(listedSkill(GUIDE).path("resources")))
          .containsExactly(GUIDE, PLANNING, ROOMS);
    }

    @Test
    void every_manifest_file_reads_back_with_its_digest_and_size() throws NoSuchAlgorithmException {
      List<JsonNode> entries = new ArrayList<>();
      client
          .listSkills()
          .result()
          .path("skills")
          .forEach(skill -> skill.path("resources").forEach(entries::add));
      assertThat(entries).isNotEmpty();

      for (JsonNode entry : entries) {
        String uri = entry.path("uri").asString();
        byte[] bytes =
            client
                .readResource(uri)
                .result()
                .at("/contents/0/text")
                .asString()
                .getBytes(StandardCharsets.UTF_8);
        String digest =
            "sha256:"
                + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        assertThat(digest).as(uri).isEqualTo(entry.path("digest").asString());
        assertThat((long) bytes.length).as(uri).isEqualTo(entry.path("size").asLong());
      }
    }

    @Test
    void skills_get_returns_the_nested_skill() {
      JsonNode result = client.getSkill(PLANNING).result();

      JsonNode skill = result.path("skill");
      assertThat(skill.path("uri").asString()).as(result.toString()).isEqualTo(PLANNING);
      assertThat(skill.at("/frontmatter/name").asString()).isEqualTo("expedition-planning");
      assertThat(uris(skill.path("resources"))).containsExactly(PLANNING);
      assertThat(skill).isEqualTo(listedSkill(PLANNING));
    }

    @Test
    void directory_read_lists_the_guide_folder() {
      JsonNode result = client.readDirectory(GUIDE_FOLDER).result();

      JsonNode resources = result.path("resources");
      assertThat(uris(resources))
          .as(result.toString())
          .containsExactly(
              GUIDE, GUIDE_FOLDER + "/expedition-planning", GUIDE_FOLDER + "/reference");
      JsonNode skillMd = resources.get(0);
      JsonNode guide = listedSkill(GUIDE);
      assertThat(skillMd.path("mimeType").asString()).isEqualTo("text/markdown");
      assertThat(skillMd.path("name").asString()).isEqualTo("labyrinth-guide");
      assertThat(skillMd.path("description").asString())
          .isNotBlank()
          .isEqualTo(guide.at("/frontmatter/description").asString());
      assertThat(skillMd.path("size").asLong())
          .isEqualTo(manifestEntry(guide, GUIDE).path("size").asLong());
      assertThat(resources.get(1).path("mimeType").asString()).isEqualTo(DIRECTORY);
      assertThat(resources.get(2).path("mimeType").asString()).isEqualTo(DIRECTORY);
    }

    @Test
    void skill_files_are_not_in_resources_list() {
      JsonNode resources =
          client.send("resources/list", null, JSON.createObjectNode()).result().path("resources");

      assertThat(uris(resources))
          .as(resources.toString())
          .isNotEmpty()
          .noneMatch(uri -> uri.startsWith("skill://"));
    }

    /** The {@code skills/list} entry for the skill at {@code uri}. */
    private JsonNode listedSkill(String uri) {
      for (JsonNode skill : client.listSkills().result().path("skills")) {
        if (uri.equals(skill.path("uri").asString())) {
          return skill;
        }
      }
      throw new AssertionError("No skills/list entry with uri " + uri);
    }

    private static JsonNode manifestEntry(JsonNode skill, String uri) {
      for (JsonNode entry : skill.path("resources")) {
        if (uri.equals(entry.path("uri").asString())) {
          return entry;
        }
      }
      throw new AssertionError("No manifest entry with uri " + uri + " in " + skill);
    }

    private static List<String> uris(JsonNode array) {
      List<String> uris = new ArrayList<>();
      array.forEach(entry -> uris.add(entry.path("uri").asString()));
      return uris;
    }
  }

  /** Calls {@code plan_expedition}, which asks for the form, and returns its requestState. */
  private String askForAnExpedition() {
    return client.callTool(PLAN_EXPEDITION, Map.of()).result().path("requestState").asString();
  }

  private String promptText(Map<String, Object> arguments) {
    return client
        .getPrompt("escape_plan", arguments)
        .result()
        .at("/messages/0/content/text")
        .asString();
  }

  private List<String> complete(ObjectNode ref, String prefix) {
    ObjectNode params = JSON.createObjectNode();
    params.set("ref", ref);
    params.putObject("argument").put("name", "room").put("value", prefix);
    return strings(
        client.send("completion/complete", null, params).result().at("/completion/values"));
  }

  private JsonNode tool(String name) {
    return tool(client, name);
  }

  private static JsonNode tool(McpTestClient lister, String name) {
    return listed(lister, "tools/list", "tools", "name", name);
  }

  private static JsonNode resource(McpTestClient lister, String uri) {
    return listed(lister, "resources/list", "resources", "uri", uri);
  }

  /** The entry of a list result whose {@code key} is {@code value}. */
  private static JsonNode listed(
      McpTestClient lister, String method, String list, String key, String value) {
    for (JsonNode entry : lister.send(method, null, JSON.createObjectNode()).result().path(list)) {
      if (value.equals(entry.path(key).asString())) {
        return entry;
      }
    }
    throw new AssertionError("No " + method + " entry with " + key + " " + value);
  }

  private static ObjectNode taskParams(String taskId) {
    return JSON.createObjectNode().put("taskId", taskId);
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
