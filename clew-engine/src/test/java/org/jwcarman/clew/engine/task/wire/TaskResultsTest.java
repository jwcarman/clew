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
package org.jwcarman.clew.engine.task.wire;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.jwcarman.clew.api.tool.TakeoverPolicy;
import org.jwcarman.clew.engine.task.TaskPhase;
import org.jwcarman.clew.engine.task.TaskRecord;
import org.jwcarman.clew.engine.task.TaskRequest;
import org.jwcarman.clew.engine.task.TaskSettings;
import org.jwcarman.clew.engine.task.TaskState;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.exc.JsonNodeException;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class TaskResultsTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Instant T0 = Instant.parse("2026-12-18T10:00:00Z");
  private static final Instant LATER = Instant.parse("2026-12-18T10:00:01.250Z");
  private static final TaskSettings SETTINGS =
      new TaskSettings(
          Duration.ofMinutes(90),
          Duration.ofMillis(1500),
          Duration.ofSeconds(30),
          Duration.ofSeconds(10),
          1024,
          "node-a",
          TaskSettings.Limits.defaults());
  private static final String ELICIT =
      "{\"method\":\"elicitation/create\",\"params\":{\"mode\":\"form\",\"message\":\"Name?\","
          + "\"requestedSchema\":{\"type\":\"object\",\"properties\":{\"name\":"
          + "{\"type\":\"string\"}},\"required\":[\"name\"]}}}";

  private final TaskResults results = new TaskResults(JSON);

  private static TaskRecord working() {
    TaskRequest request =
        new TaskRequest(
            "slow",
            JSON.createObjectNode(),
            JSON.createObjectNode(),
            "alice",
            JsonNodeFactory.instance.objectNode(),
            TakeoverPolicy.RESUME,
            T0,
            Duration.ofMinutes(5));
    return TaskRecord.of("task-1", "exec-1", request, JSON.createArrayNode());
  }

  private static JsonNode json(String text) {
    return JSON.readTree(text);
  }

  @Nested
  class Created {

    @Test
    void writes_the_create_task_result() {
      JsonNode result = results.created(working(), SETTINGS);

      // Compared as the client reads it: Long members are long nodes in the written tree.
      assertThat(json(result.toString()))
          .isEqualTo(
              json(
                  "{\"resultType\":\"task\",\"taskId\":\"task-1\",\"status\":\"working\","
                      + "\"createdAt\":\"2026-12-18T10:00:00Z\","
                      + "\"lastUpdatedAt\":\"2026-12-18T10:00:00Z\","
                      + "\"ttlMs\":300000,\"pollIntervalMs\":1500}"));
    }

    @Test
    void carries_the_status_message_and_the_last_update() {
      TaskRecord task = working().withPhase(new TaskPhase(TaskState.WORKING, "1/2", LATER, null));

      JsonNode result = results.created(task, SETTINGS);

      assertThat(result.get("statusMessage").asString()).isEqualTo("1/2");
      assertThat(result.get("lastUpdatedAt").asString()).isEqualTo("2026-12-18T10:00:01.250Z");
      assertThat(result.get("ttlMs").isIntegralNumber()).isTrue();
    }
  }

  @Nested
  class Detailed {

    @Test
    void a_working_task_has_no_payload() {
      JsonNode result = results.detailed(working(), SETTINGS);

      assertThat(json(result.toString()))
          .isEqualTo(
              json(
                  "{\"resultType\":\"complete\",\"taskId\":\"task-1\",\"status\":\"working\","
                      + "\"createdAt\":\"2026-12-18T10:00:00Z\","
                      + "\"lastUpdatedAt\":\"2026-12-18T10:00:00Z\","
                      + "\"ttlMs\":300000,\"pollIntervalMs\":1500}"));
    }

    @Test
    void an_input_required_task_carries_its_request_under_its_key() {
      TaskRecord task =
          working().awaitInput("user_name", json(ELICIT), JSON.createArrayNode(), LATER);

      JsonNode result = results.detailed(task, SETTINGS);

      assertThat(result.get("status").asString()).isEqualTo("input_required");
      assertThat(result.get("inputRequests").get("user_name")).isEqualTo(json(ELICIT));
      assertThat(result.has("result")).isFalse();
      assertThat(result.has("error")).isFalse();
    }

    @Test
    void a_completed_task_carries_its_result() {
      JsonNode outcome =
          json(
              "{\"content\":[{\"type\":\"text\",\"text\":\"done\"}],\"isError\":true,"
                  + "\"structuredContent\":{\"n\":12.50}}");
      TaskRecord task = working().settle(TaskState.COMPLETED, outcome, LATER);

      JsonNode result = results.detailed(task, SETTINGS);

      assertThat(result.get("status").asString()).isEqualTo("completed");
      assertThat(result.get("result")).isEqualTo(outcome);
      assertThat(result.get("lastUpdatedAt").asString()).isEqualTo("2026-12-18T10:00:01.250Z");
      assertThat(result.has("error")).isFalse();
    }

    @Test
    void a_failed_task_carries_its_error() {
      JsonNode error = json("{\"code\":-32603,\"message\":\"Task execution was lost\"}");
      TaskRecord task = working().settle(TaskState.FAILED, error, LATER);

      JsonNode result = results.detailed(task, SETTINGS);

      assertThat(result.get("status").asString()).isEqualTo("failed");
      assertThat(result.get("error")).isEqualTo(error);
      assertThat(result.has("result")).isFalse();
    }

    @Test
    void a_cancelled_task_has_no_payload_and_keeps_its_status_message() {
      TaskRecord task =
          working().withPhase(new TaskPhase(TaskState.WORKING, "halfway", T0, null)).cancel(LATER);

      JsonNode result = results.detailed(task, SETTINGS);

      assertThat(result.get("status").asString()).isEqualTo("cancelled");
      assertThat(result.get("statusMessage").asString()).isEqualTo("halfway");
      assertThat(result.has("result")).isFalse();
      assertThat(result.has("error")).isFalse();
      assertThat(result.has("inputRequests")).isFalse();
    }

    @ParameterizedTest
    @EnumSource(
        value = TaskState.class,
        names = {"COMPLETED", "FAILED"})
    void a_stored_outcome_that_is_not_an_object_throws(TaskState state) {
      TaskRecord task = working().settle(state, json("[1]"), LATER);

      assertThatThrownBy(() -> results.detailed(task, SETTINGS))
          .isInstanceOf(JsonNodeException.class);
    }

    @Test
    void the_record_trees_are_left_unchanged() {
      JsonNode outcome = json("{\"content\":[{\"type\":\"text\",\"text\":\"done\"}]}");
      TaskRecord task = working().settle(TaskState.COMPLETED, outcome, LATER);

      JsonNode result = results.detailed(task, SETTINGS);
      ((ObjectNode) result.get("result")).put("extra", 1);

      assertThat(outcome).isEqualTo(json("{\"content\":[{\"type\":\"text\",\"text\":\"done\"}]}"));
    }
  }
}
