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

package org.jwcarman.clew.examples.tasks;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.Set;
import org.jwcarman.clew.examples.support.McpResponse;
import org.jwcarman.clew.examples.support.McpTestClient;
import tools.jackson.databind.JsonNode;

/**
 * The assertions every store must pass, written once and run against each: they know the wire, not
 * the store.
 */
final class TaskScenarios {

  private TaskScenarios() {}

  static void assertSurveyIsAcceptedAsATask(McpTestClient client) {
    JsonNode result = survey(client).result();

    assertThat(result.path("resultType").asString()).isEqualTo("task");
    assertThat(result.path("taskId").asString()).isNotBlank();
    assertThat(result.path("status").asString()).isIn(Set.of("working", "completed"));
  }

  static void assertSurveyCompletesWithAReport(McpTestClient client) {
    String taskId = survey(client).result().path("taskId").asString();

    JsonNode task = client.awaitTask(taskId);

    assertThat(task.path("status").asString()).isEqualTo("completed");
    JsonNode report = task.path("result").path("structuredContent");
    assertThat(report.path("trailId").asString()).isEqualTo("fernhollow-loop");
    assertThat(report.path("checkpoints").asInt()).isEqualTo(3);
    assertThat(report.path("notes")).hasSize(3);
  }

  static void assertSurveyOverTheLimitIsAToolError(McpTestClient client) {
    McpResponse response =
        client.callTool("survey_trail", Map.of("trailId", "fernhollow-loop", "checkpoints", 11));

    assertThat(response.result().path("resultType").asString()).isNotEqualTo("task");
    assertThat(response.result().path("isError").asBoolean()).isTrue();
    assertThat(response.result().path("content").path(0).path("text").asString())
        .contains("checkpoints");
  }

  static void assertTrailStatusAnswersSynchronously(McpTestClient client) {
    McpResponse response = client.callTool("trail_status", Map.of("trailId", "heron-marsh"));

    assertThat(response.result().path("resultType").asString()).isNotEqualTo("task");
    assertThat(response.result().path("content").path(0).path("text").asString())
        .isEqualTo("heron-marsh is open");
  }

  /** Starts a survey of three checkpoints and returns the reply, which carries the task. */
  static McpResponse survey(McpTestClient client) {
    return client.callTool("survey_trail", Map.of("trailId", "fernhollow-loop", "checkpoints", 3));
  }
}
