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
package org.jwcarman.clew.task.redis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.tool.TakeoverPolicy;
import org.jwcarman.clew.engine.task.Lease;
import org.jwcarman.clew.engine.task.TaskInput;
import org.jwcarman.clew.engine.task.TaskPhase;
import org.jwcarman.clew.engine.task.TaskRecord;
import org.jwcarman.clew.engine.task.TaskRequest;
import org.jwcarman.clew.engine.task.TaskState;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.DecimalNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class RedisTaskFieldsTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Instant NOW = Instant.parse("2026-12-18T10:00:00.123Z");
  private static final String TASK_ID = "task-1";

  private static TaskRequest request(ObjectNode arguments) {
    return new TaskRequest(
        "job",
        arguments,
        JSON.createObjectNode().put("elicitation", true),
        "alice",
        JSON.createObjectNode().put("tenant", "acme"),
        TakeoverPolicy.FAIL,
        NOW,
        Duration.ofMinutes(90).plusMillis(7));
  }

  private static TaskRecord working() {
    ArrayNode journal = JSON.createArrayNode();
    journal.addObject().put("kind", "step").put("n", 1);
    return TaskRecord.of(TASK_ID, "exec-1", request(JSON.createObjectNode().put("a", 1)), journal);
  }

  private static TaskRecord full() {
    ObjectNode pending = JSON.createObjectNode().put("method", "elicitation/create");
    ObjectNode responses = JSON.createObjectNode();
    responses.putObject("ask").put("action", "accept");
    TaskRecord base = working();
    return new TaskRecord(
        base.taskId(),
        base.executionId(),
        base.request(),
        new TaskPhase(
            TaskState.COMPLETED,
            "all done",
            NOW.plusMillis(42),
            JSON.createObjectNode().put("ok", true)),
        base.journal(),
        new TaskInput("ask", pending, responses),
        new Lease("node-a", NOW.plusSeconds(30), "token-1"),
        3);
  }

  @Nested
  class Round_trips {

    @Test
    void a_full_record_comes_back_equal_in_every_field() {
      TaskRecord original = full();

      TaskRecord back = RedisTaskFields.fromFields(RedisTaskFields.toFields(original));

      assertThat(back).isEqualTo(original);
    }

    @Test
    void a_full_record_round_trips_field_for_field() {
      Map<String, String> fields = RedisTaskFields.toFields(full());

      assertThat(RedisTaskFields.toFields(RedisTaskFields.fromFields(fields))).isEqualTo(fields);
    }

    @Test
    void a_full_record_has_every_field() {
      assertThat(RedisTaskFields.toFields(full()).keySet())
          .containsExactlyInAnyOrderElementsOf(RedisTaskFields.NAMES);
    }

    @Test
    void instants_are_epoch_milliseconds_and_the_ttl_is_milliseconds() {
      Map<String, String> fields = RedisTaskFields.toFields(full());

      assertThat(fields)
          .containsEntry(RedisTaskFields.CREATED_AT, Long.toString(NOW.toEpochMilli()))
          .containsEntry(
              RedisTaskFields.TTL_MS,
              Long.toString(Duration.ofMinutes(90).plusMillis(7).toMillis()))
          .containsEntry(
              RedisTaskFields.LEASE_EXPIRES_AT, Long.toString(NOW.plusSeconds(30).toEpochMilli()))
          .containsEntry(RedisTaskFields.STATE, "COMPLETED")
          .containsEntry(RedisTaskFields.ON_TAKEOVER, "FAIL");
    }

    @Test
    void numbers_keep_their_exact_value() {
      BigInteger big = BigInteger.TWO.pow(70);
      ObjectNode arguments = JSON.createObjectNode();
      arguments.set("price", DecimalNode.valueOf(new BigDecimal("1.10")));
      arguments.set("big", JSON.getNodeFactory().numberNode(big));
      TaskRecord task =
          TaskRecord.of(TASK_ID, "exec-1", request(arguments), JSON.createArrayNode());

      Map<String, String> fields = RedisTaskFields.toFields(task);
      JsonNode read = RedisTaskFields.fromFields(fields).request().arguments();

      assertThat(fields.get(RedisTaskFields.ARGUMENTS))
          .contains("1.10")
          .contains("1180591620717411303424");
      assertThat(read.get("price").decimalValue()).isEqualTo(new BigDecimal("1.10"));
      assertThat(read.get("big").bigIntegerValue()).isEqualTo(big);
    }

    @Test
    void large_doubles_round_trip_field_for_field_everywhere() {
      ArrayNode journal = JSON.createArrayNode();
      journal.add(1e20).add(1e300);
      ObjectNode arguments = JSON.createObjectNode().put("d", 1e20);
      arguments.put("f", 1e300);
      ObjectNode outcome = JSON.createObjectNode().put("d", 1e20);
      outcome.putArray("list").add(1e300);
      TaskRecord task =
          TaskRecord.of(TASK_ID, "exec-1", request(arguments), journal)
              .withPhase(new TaskPhase(TaskState.COMPLETED, null, NOW, outcome));

      Map<String, String> fields = RedisTaskFields.toFields(task);

      assertThat(RedisTaskFields.toFields(RedisTaskFields.fromFields(fields))).isEqualTo(fields);
      assertThat(journal.get(0).isDouble()).isTrue();
    }

    @Test
    void a_minimal_record_omits_its_null_parts() {
      TaskRequest bare =
          new TaskRequest(
              "job",
              null,
              null,
              null,
              JsonNodeFactory.instance.objectNode(),
              TakeoverPolicy.RESUME,
              NOW,
              Duration.ofHours(1));
      TaskRecord task = TaskRecord.of(TASK_ID, "exec-1", bare, JSON.createArrayNode());

      Map<String, String> fields = RedisTaskFields.toFields(task);
      TaskRecord decoded = RedisTaskFields.fromFields(fields);

      assertThat(fields.keySet())
          .containsExactlyInAnyOrder(
              RedisTaskFields.TASK_ID,
              RedisTaskFields.EXECUTION_ID,
              RedisTaskFields.TOOL_NAME,
              RedisTaskFields.ATTRIBUTES,
              RedisTaskFields.ON_TAKEOVER,
              RedisTaskFields.CREATED_AT,
              RedisTaskFields.TTL_MS,
              RedisTaskFields.STATE,
              RedisTaskFields.LAST_UPDATED_AT,
              RedisTaskFields.ATTEMPTS,
              RedisTaskFields.JOURNAL);
      assertThat(decoded.lease()).isNull();
      assertThat(decoded.input()).isNull();
      assertThat(decoded.phase().outcome()).isNull();
      assertThat(decoded.phase().statusMessage()).isNull();
      assertThat(decoded.request().owner()).isNull();
      assertThat(decoded.request().arguments()).isNull();
      assertThat(RedisTaskFields.toFields(decoded)).isEqualTo(fields);
    }

    @Test
    void the_callers_trees_are_not_changed() {
      ArrayNode journal = JSON.createArrayNode().add(1.5);
      TaskRecord task = TaskRecord.of(TASK_ID, "exec-1", request(null), journal);

      RedisTaskFields.toFields(task);

      assertThat(journal.get(0).isDouble()).isTrue();
    }
  }

  @Nested
  class Bad_fields {

    @Test
    void a_missing_required_field_is_rejected() {
      Map<String, String> fields = new HashMap<>(RedisTaskFields.toFields(full()));
      fields.remove(RedisTaskFields.TASK_ID);

      assertThatThrownBy(() -> RedisTaskFields.fromFields(fields))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining(RedisTaskFields.TASK_ID);
    }

    @Test
    void an_unparsable_number_is_rejected() {
      Map<String, String> fields = new HashMap<>(RedisTaskFields.toFields(full()));
      fields.put(RedisTaskFields.CREATED_AT, "yesterday");

      assertThatThrownBy(() -> RedisTaskFields.fromFields(fields))
          .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void malformed_tree_text_is_rejected() {
      Map<String, String> fields = new HashMap<>(RedisTaskFields.toFields(full()));
      fields.put(RedisTaskFields.JOURNAL, "{not json");

      assertThatThrownBy(() -> RedisTaskFields.fromFields(fields))
          .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void a_journal_that_is_not_an_array_is_rejected() {
      Map<String, String> fields = new HashMap<>(RedisTaskFields.toFields(full()));
      fields.put(RedisTaskFields.JOURNAL, "{}");

      assertThatThrownBy(() -> RedisTaskFields.fromFields(fields))
          .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void attributes_that_are_not_an_object_are_rejected() {
      Map<String, String> fields = new HashMap<>(RedisTaskFields.toFields(full()));
      fields.put(RedisTaskFields.ATTRIBUTES, "[]");

      assertThatThrownBy(() -> RedisTaskFields.fromFields(fields))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("The task's 'attributes' is not an object");
    }

    @Test
    void attempts_beyond_an_int_are_rejected() {
      Map<String, String> fields = new HashMap<>(RedisTaskFields.toFields(full()));
      fields.put(RedisTaskFields.ATTEMPTS, "4294967296");

      assertThatThrownBy(() -> RedisTaskFields.fromFields(fields))
          .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void an_unknown_enum_name_is_rejected() {
      Map<String, String> fields = new HashMap<>(RedisTaskFields.toFields(full()));
      fields.put(RedisTaskFields.STATE, "DANCING");

      assertThatThrownBy(() -> RedisTaskFields.fromFields(fields))
          .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void a_lease_with_an_owner_but_no_deadline_is_rejected() {
      Map<String, String> fields = new HashMap<>(RedisTaskFields.toFields(full()));
      fields.remove(RedisTaskFields.LEASE_EXPIRES_AT);

      assertThatThrownBy(() -> RedisTaskFields.fromFields(fields))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining(RedisTaskFields.LEASE_EXPIRES_AT);
    }

    @Test
    void unknown_fields_are_ignored() {
      Map<String, String> fields = new HashMap<>(RedisTaskFields.toFields(full()));
      fields.put("version", "7");

      assertThat(RedisTaskFields.fromFields(fields)).isEqualTo(full());
    }
  }
}
