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
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.jwcarman.clew.examples.support.McpResponse;
import org.jwcarman.clew.examples.support.McpTestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * What clew everything does, checked over Streamable HTTP. {@link EverythingHttpTest} runs these
 * against the app on the JVM, and the image tests against the container, so nothing here depends on
 * how the server was started.
 */
public final class EverythingHttpScenarios {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String ROOM_TEMPLATE = "labyrinth://rooms/{room}";
  private static final String ERROR_META = "org.jwcarman.clew/error";
  private static final String IS_ERROR = "isError";
  private static final String PLAN_EXPEDITION = "plan_expedition";
  private static final String EXPEDITION = "expedition";

  private final McpTestClient client;

  /** Scenarios against the server at {@code baseUri}, such as {@code http://localhost:8098}. */
  public EverythingHttpScenarios(URI baseUri) {
    this.client = new McpTestClient(baseUri.resolve("/mcp"));
  }

  public void toolsListNamesAllSixToolsWithInputSchemas() {
    JsonNode tools =
        client.send("tools/list", null, JSON.createObjectNode()).result().path("tools");

    List<String> names = new ArrayList<>();
    tools.forEach(tool -> names.add(tool.path("name").asString()));
    assertThat(names)
        .containsExactlyInAnyOrder(
            "measure_thread",
            "describe_room",
            "show_map",
            "pull_the_thread",
            "walk_the_labyrinth",
            "plan_expedition");
    tools.forEach(tool ->
        assertThat(tool.at("/inputSchema/type").asString())
            .as(tool.toString())
            .isEqualTo("object"));
  }

  public void measureThreadMeasuresTheCorridors() {
    JsonNode result = client.callTool("measure_thread", Map.of("corridors", 4)).result();

    assertThat(result.path(IS_ERROR).asBoolean()).as(result.toString()).isFalse();
    assertThat(text(result)).isEqualTo("4 corridors take 120 metres of thread.");
  }

  public void measureThreadRejectsZeroWithAToolErrorNamingTheLimit() {
    McpResponse response = client.callTool("measure_thread", Map.of("corridors", 0));

    assertThat(response.error().isMissingNode()).as(response.body().toString()).isTrue();
    assertThat(response.result().path(IS_ERROR).asBoolean()).isTrue();
    assertThat(text(response.result())).contains("/corridors").contains("minimum");
  }

  public void describeRoomReturnsStructuredContentMatchingItsOutputSchema() {
    JsonNode result = client.callTool("describe_room", Map.of("room", "bronze-door")).result();

    assertThat(result.path(IS_ERROR).asBoolean()).as(result.toString()).isFalse();
    JsonNode room = result.path("structuredContent");
    assertThat(room.path("name").asString()).isEqualTo("Bronze Door");
    assertThat(strings(room.path("exits")))
        .containsExactly("gallery-of-masks", "well-of-stars", "bull-court");
    JsonNode schema = tool("describe_room").path("outputSchema");
    assertThat(strings(schema.path("required"))).containsExactlyInAnyOrder("id", "name", "exits");
    assertThat(room.propertyNames())
        .containsExactlyInAnyOrderElementsOf(schema.path("properties").propertyNames());
    assertThat(tool("describe_room").at("/annotations/readOnlyHint").asBoolean()).isTrue();
  }

  public void showMapReturnsTextAndAnImage() {
    JsonNode content = client.callTool("show_map", Map.of()).result().path("content");

    assertThat(content).hasSize(2);
    assertThat(content.at("/0/type").asString()).isEqualTo("text");
    assertThat(content.at("/1/type").asString()).isEqualTo("image");
    assertThat(content.at("/1/mimeType").asString()).isEqualTo("image/png");
    byte[] png = Base64.getDecoder().decode(content.at("/1/data").asString());
    assertThat(png).startsWith(0x89, 'P', 'N', 'G');
  }

  public void pullTheThreadReturnsIsErrorWithItsMessage() {
    JsonNode result = client.callTool("pull_the_thread", Map.of()).result();

    assertThat(result.path(IS_ERROR).asBoolean()).as(result.toString()).isTrue();
    assertThat(text(result)).contains("snagged").contains("walk_the_labyrinth");
    JsonNode error = result.path("_meta").path(ERROR_META);
    assertThat(error.path("code").asString()).isEqualTo("THREAD_SNAGGED");
    assertThat(error.at("/details/room").asString()).isEqualTo("hall-of-echoes");
  }

  public void walkTheLabyrinthReturnsATaskThatCompletesWithOneStepPerCorridor() {
    JsonNode created = client.callTool("walk_the_labyrinth", Map.of("corridors", 3)).result();
    assertThat(created.path("resultType").asString()).as(created.toString()).isEqualTo("task");

    JsonNode task = client.awaitTask(created.path("taskId").asString());

    assertThat(task.path("status").asString()).as(task.toString()).isEqualTo("completed");
    JsonNode walk = task.at("/result/structuredContent");
    assertThat(walk.path("corridors").asInt()).isEqualTo(3);
    assertThat(strings(walk.path("notes")))
        .containsExactly(
            "Corridor 1: the thread runs on",
            "Corridor 2: the thread runs on",
            "Corridor 3: the thread runs on");
  }

  /** After {@code tasks/cancel} the walk's loop exits and the task ends {@code cancelled}. */
  public void walkTheLabyrinthCanBeCancelled() {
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

  public void anUnknownTaskIdGetsACleanError() {
    String taskId = "no-such-task";

    McpResponse response = client.send("tasks/get", taskId, taskParams(taskId));

    assertThat(response.status()).as(response.body().toString()).isLessThan(500);
    assertThat(response.error().path("code").asInt()).isEqualTo(-32602);
    assertThat(response.error().path("message").asString()).isEqualTo("Task not found");
  }

  public void planExpeditionAsksWithAFormThenAnswersOnRetry() {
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
                "action", "accept", "content", Map.of("startRoom", "sunken-stair", "torches", 3)));
    JsonNode answered =
        client
            .callTool(PLAN_EXPEDITION, Map.of(), asked.path("requestState").asString(), answer)
            .result();

    assertThat(text(answered))
        .isEqualTo("The thread is tied at the Sunken Stair, and you carry 3 torches.");
  }

  public void planExpeditionRefusesARoomOutsideItsChoices() {
    String requestState = askForAnExpedition();
    Map<String, Object> answer =
        Map.of(
            EXPEDITION,
            Map.of("action", "accept", "content", Map.of("startRoom", "nowhere", "torches", 3)));

    JsonNode error = client.callTool(PLAN_EXPEDITION, Map.of(), requestState, answer).error();

    assertThat(error.path("code").asInt()).as(error.toString()).isEqualTo(-32602);
    assertThat(error.path("message").asString()).isEqualTo("Invalid input response 'expedition'");
  }

  public void decliningThePlanExpeditionFormIsAToolErrorTheModelSees() {
    String requestState = askForAnExpedition();
    Map<String, Object> answer = Map.of(EXPEDITION, Map.of("action", "decline"));

    JsonNode result = client.callTool(PLAN_EXPEDITION, Map.of(), requestState, answer).result();

    assertThat(result.path(IS_ERROR).asBoolean()).as(result.toString()).isTrue();
    assertThat(text(result)).contains("The user declined the request");
  }

  public void describeRoomWithAnUnknownRoomIsAToolError() {
    JsonNode result = client.callTool("describe_room", Map.of("room", "nowhere")).result();

    assertThat(result.path(IS_ERROR).asBoolean()).as(result.toString()).isTrue();
    assertThat(text(result)).contains("labyrinth://map");
  }

  public void escapePlanForAnUnknownRoomIsInvalidParams() {
    JsonNode error = client.getPrompt("escape_plan", Map.of("room", "nowhere")).error();

    assertThat(error.path("code").asInt()).as(error.toString()).isEqualTo(-32602);
  }

  public void theRoomTemplateForAnUnknownRoomIsNotFound() {
    JsonNode error = client.readResource("labyrinth://rooms/nowhere").error();

    assertThat(error.path("message").asString())
        .as(error.toString())
        .isEqualTo("Resource not found");
  }

  public void theMapResourceListsEveryRoom() {
    String map = client.readResource("labyrinth://map").result().at("/contents/0/text").asString();

    assertThat(map.lines().filter(line -> line.startsWith("- "))).hasSize(8);
    assertThat(map).contains("Minotaur's Den");
  }

  public void theRoomTemplateReadsOneRoom() {
    JsonNode contents =
        client.readResource("labyrinth://rooms/well-of-stars").result().at("/contents/0");

    assertThat(contents.path("uri").asString()).isEqualTo("labyrinth://rooms/well-of-stars");
    assertThat(contents.path("text").asString()).contains("Well of Stars").contains("sunken-stair");
  }

  public void theRoomTemplateCompletesRoomNamesByPrefix() {
    ObjectNode ref = JSON.createObjectNode().put("type", "ref/resource").put("uri", ROOM_TEMPLATE);

    assertThat(complete(ref, "b")).containsExactly("bronze-door", "bull-court");
  }

  public void escapePlanCompletesRoomNamesByPrefix() {
    ObjectNode ref = JSON.createObjectNode().put("type", "ref/prompt").put("name", "escape_plan");

    assertThat(complete(ref, "s")).containsExactly("sunken-stair");
  }

  public void escapePlanRendersWithAndWithoutItsOptionalArgument() {
    String alone = promptText(Map.of("room", "bull-court"));
    String accompanied = promptText(Map.of("room", "bull-court", "companion", "Daedalus"));

    assertThat(alone).contains("Bull Court").contains("with Theseus");
    assertThat(accompanied).contains("Bull Court").contains("with Daedalus");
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
    for (JsonNode tool :
        client.send("tools/list", null, JSON.createObjectNode()).result().path("tools")) {
      if (name.equals(tool.path("name").asString())) {
        return tool;
      }
    }
    throw new AssertionError("No tool named " + name);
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
