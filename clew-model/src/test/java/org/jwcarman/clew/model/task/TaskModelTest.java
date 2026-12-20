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
package org.jwcarman.clew.model.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.model.ResultType;
import org.jwcarman.clew.model.elicitation.ElicitRequest;
import org.jwcarman.clew.model.elicitation.ElicitRequestFormParams;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class TaskModelTest {

  private static final JsonMapper MAPPER = JsonMapper.builder().build();
  private static final String CREATED = "2026-12-18T10:00:00Z";
  private static final String UPDATED = "2026-12-18T10:00:05Z";
  private static final Map<String, ElicitRequest> REQUESTS =
      Map.of(
          "name",
          ElicitRequest.of(ElicitRequestFormParams.of("Your name?", Map.of("type", "object"))));

  private static CreateTaskResult created(String status) {
    return CreateTaskResult.of("t1", status, CREATED, UPDATED, 3_600_000L);
  }

  private static GetTaskResult detailed(String status) {
    return GetTaskResult.of("t1", status, CREATED, UPDATED, 3_600_000L);
  }

  private static JsonNode json(String text) {
    return MAPPER.readTree(text);
  }

  private static Map<String, Object> map(String text) {
    return MAPPER.readValue(text, new TypeReference<LinkedHashMap<String, Object>>() {});
  }

  private static List<String> keys(Object value) {
    JsonNode tree = MAPPER.valueToTree(value);
    Iterator<String> names = tree.propertyNames().iterator();
    List<String> keys = new ArrayList<>();
    names.forEachRemaining(keys::add);
    return keys;
  }

  @Nested
  class Create_task_result {

    @Test
    void create_task_result_serializes_flat_with_result_type_task() {
      JsonNode tree = MAPPER.valueToTree(created(TaskStatus.WORKING));

      assertThat(keys(created(TaskStatus.WORKING)))
          .containsExactlyInAnyOrder(
              "resultType", "taskId", "status", "createdAt", "lastUpdatedAt", "ttlMs");
      assertThat(tree.get("resultType").asString()).isEqualTo("task");
      assertThat(tree.get("ttlMs").asLong()).isEqualTo(3_600_000L);
    }

    @Test
    void ttl_ms_null_is_written_as_null() {
      JsonNode tree =
          MAPPER.valueToTree(CreateTaskResult.of("t1", TaskStatus.WORKING, CREATED, UPDATED, null));

      assertThat(tree.has("ttlMs")).isTrue();
      assertThat(tree.get("ttlMs").isNull()).isTrue();
    }

    @Test
    void optional_members_are_written_when_set() {
      CreateTaskResult result =
          created(TaskStatus.WORKING)
              .withStatusMessage("starting")
              .withPollIntervalMs(1000L)
              .withMeta(Map.of("example.com/k", "v"));

      assertThat(keys(result))
          .contains("statusMessage", "pollIntervalMs", "_meta")
          .doesNotContain("meta");
    }

    @Test
    void a_result_type_other_than_task_is_rejected() {
      assertThatThrownBy(() ->
              new CreateTaskResult(
                  null,
                  ResultType.COMPLETE,
                  "t1",
                  TaskStatus.WORKING,
                  null,
                  CREATED,
                  UPDATED,
                  null,
                  null))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("resultType");
    }

    @Test
    void a_status_outside_task_status_is_rejected() {
      assertThatThrownBy(() -> created("paused"))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("paused");
    }

    @Test
    void a_null_status_is_rejected() {
      assertThatThrownBy(() -> created(null)).isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Nested
  class Get_task_result {

    @Test
    void a_working_task_has_no_payload_and_complete_result_type() {
      GetTaskResult task = detailed(TaskStatus.WORKING);

      assertThat(keys(task))
          .containsExactlyInAnyOrder(
              "resultType", "taskId", "status", "createdAt", "lastUpdatedAt", "ttlMs");
      assertThat(task.resultType()).isEqualTo(ResultType.COMPLETE);
    }

    @Test
    void ttl_ms_null_is_written_as_null() {
      GetTaskResult task = GetTaskResult.of("t1", TaskStatus.WORKING, CREATED, UPDATED, null);

      assertThat(MAPPER.valueToTree(task).get("ttlMs").isNull()).isTrue();
    }

    @Test
    void a_completed_detailed_task_inlines_its_result() {
      GetTaskResult task =
          detailed(TaskStatus.WORKING).withResult(map("{\"content\":[],\"isError\":false}"));

      JsonNode tree = MAPPER.valueToTree(task);
      assertThat(tree.get("status").asString()).isEqualTo("completed");
      assertThat(tree.get("result")).isEqualTo(json("{\"content\":[],\"isError\":false}"));
      assertThat(tree.has("error")).isFalse();
      assertThat(tree.has("inputRequests")).isFalse();
    }

    @Test
    void a_failed_detailed_task_inlines_its_error() {
      GetTaskResult task =
          detailed(TaskStatus.WORKING).withError(map("{\"code\":-32603,\"message\":\"x\"}"));

      JsonNode tree = MAPPER.valueToTree(task);
      assertThat(tree.get("status").asString()).isEqualTo("failed");
      assertThat(tree.get("error")).isEqualTo(json("{\"code\":-32603,\"message\":\"x\"}"));
      assertThat(tree.has("result")).isFalse();
    }

    @Test
    void an_input_required_detailed_task_inlines_its_requests_in_order() {
      GetTaskResult task = detailed(TaskStatus.WORKING).withInputRequests(REQUESTS);

      JsonNode tree = MAPPER.valueToTree(task);
      assertThat(tree.get("status").asString()).isEqualTo("input_required");
      assertThat(tree.get("inputRequests").get("name").get("method").asString())
          .isEqualTo("elicitation/create");
    }

    @Test
    void input_required_needs_input_requests() {
      assertThatThrownBy(() -> detailed(TaskStatus.INPUT_REQUIRED))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("inputRequests");
    }

    @Test
    void input_required_rejects_empty_input_requests() {
      GetTaskResult working = detailed(TaskStatus.WORKING);

      assertThatThrownBy(() -> working.withInputRequests(Map.of()))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("inputRequests");
    }

    @Test
    void completed_needs_a_result() {
      assertThatThrownBy(() -> detailed(TaskStatus.COMPLETED))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("result");
    }

    @Test
    void failed_needs_an_error() {
      assertThatThrownBy(() -> detailed(TaskStatus.FAILED))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("error");
    }

    @Test
    void input_requests_are_rejected_unless_input_required() {
      assertThatThrownBy(() ->
              new GetTaskResult(
                  null,
                  ResultType.COMPLETE,
                  "t1",
                  TaskStatus.WORKING,
                  null,
                  CREATED,
                  UPDATED,
                  null,
                  null,
                  REQUESTS,
                  null,
                  null))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("inputRequests");
    }

    @Test
    void a_result_is_rejected_unless_completed() {
      Map<String, Object> result = map("{}");

      assertThatThrownBy(() ->
              new GetTaskResult(
                  null,
                  ResultType.COMPLETE,
                  "t1",
                  TaskStatus.WORKING,
                  null,
                  CREATED,
                  UPDATED,
                  null,
                  null,
                  null,
                  result,
                  null))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("result");
    }

    @Test
    void an_error_is_rejected_unless_failed() {
      Map<String, Object> error = map("{}");

      assertThatThrownBy(() ->
              new GetTaskResult(
                  null,
                  ResultType.COMPLETE,
                  "t1",
                  TaskStatus.CANCELLED,
                  null,
                  CREATED,
                  UPDATED,
                  null,
                  null,
                  null,
                  null,
                  error))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("error");
    }

    @Test
    void a_result_type_other_than_complete_is_rejected() {
      assertThatThrownBy(() ->
              new GetTaskResult(
                  null,
                  ResultType.TASK,
                  "t1",
                  TaskStatus.WORKING,
                  null,
                  CREATED,
                  UPDATED,
                  null,
                  null,
                  null,
                  null,
                  null))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("resultType");
    }

    @Test
    void a_status_outside_task_status_is_rejected() {
      assertThatThrownBy(() -> detailed("paused"))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("paused");
    }

    @Test
    void result_and_error_are_copied_defensively() {
      Map<String, Object> source = new LinkedHashMap<>(map("{\"a\":1}"));
      GetTaskResult completed = detailed(TaskStatus.WORKING).withResult(source);
      GetTaskResult failed = detailed(TaskStatus.WORKING).withError(source);
      source.put("b", 2);

      assertThat(completed.result()).containsOnlyKeys("a");
      assertThat(failed.error()).containsOnlyKeys("a");
      Map<String, Object> result = completed.result();

      assertThatThrownBy(() -> result.put("c", 3))
          .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void with_status_message_poll_interval_and_meta_keep_the_payload() {
      GetTaskResult task =
          detailed(TaskStatus.WORKING)
              .withResult(map("{}"))
              .withStatusMessage("done")
              .withPollIntervalMs(500L)
              .withMeta(Map.of("example.com/k", "v"));

      assertThat(task.status()).isEqualTo(TaskStatus.COMPLETED);
      assertThat(task.result()).isEmpty();
      assertThat(keys(task)).contains("statusMessage", "pollIntervalMs", "_meta");
    }
  }
}
