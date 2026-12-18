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
package org.jwcarman.clew.engine.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.TakeoverPolicy;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.DecimalNode;
import tools.jackson.databind.node.ObjectNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class TaskRecordCodecTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Instant NANOS = Instant.parse("2026-12-18T10:00:00.123456789Z");
  private static final String TASK_ID = "task-1";

  private static TaskRequest request(ObjectNode arguments) {
    return new TaskRequest(
        "job",
        arguments,
        JSON.createObjectNode().put("elicitation", true),
        "alice",
        TakeoverPolicy.FAIL,
        NANOS,
        Duration.ofMinutes(90).plusNanos(7));
  }

  private static TaskRecord full() {
    ArrayNode journal = JSON.createArrayNode();
    journal.addObject().put("kind", "step").put("n", 1);
    ObjectNode pending = JSON.createObjectNode().put("method", "elicitation/create");
    ObjectNode responses = JSON.createObjectNode();
    responses.putObject("ask").put("action", "accept");
    TaskRecord working =
        TaskRecord.of(TASK_ID, "exec-1", request(JSON.createObjectNode().put("a", 1)), journal)
            .withInput(new TaskInput("ask", pending, responses))
            .withLease(new Lease("node-a", NANOS.plusSeconds(30).plusNanos(5)));
    return working.withPhase(
        new TaskPhase(
            TaskState.COMPLETED,
            "all done",
            NANOS.plusNanos(42),
            JSON.createObjectNode().put("ok", true)));
  }

  @Test
  void a_full_record_round_trips_byte_for_byte() {
    String text = TaskRecordCodec.encode(full());

    assertThat(TaskRecordCodec.encode(TaskRecordCodec.decode(text))).isEqualTo(text);
  }

  @Test
  void a_full_record_decodes_to_its_fields() {
    TaskRecord decoded = TaskRecordCodec.decode(TaskRecordCodec.encode(full()));

    assertThat(decoded.taskId()).isEqualTo(TASK_ID);
    assertThat(decoded.request().createdAt()).isEqualTo(NANOS);
    assertThat(decoded.request().ttl()).isEqualTo(Duration.ofMinutes(90).plusNanos(7));
    assertThat(decoded.request().onTakeover()).isEqualTo(TakeoverPolicy.FAIL);
    assertThat(decoded.phase().state()).isEqualTo(TaskState.COMPLETED);
    assertThat(decoded.phase().lastUpdatedAt()).isEqualTo(NANOS.plusNanos(42));
    assertThat(decoded.lease()).isEqualTo(full().lease());
    assertThat(decoded.input().pendingKey()).isEqualTo("ask");
  }

  @Test
  void numbers_keep_their_exact_value() {
    BigInteger big = BigInteger.TWO.pow(70);
    ObjectNode arguments = JSON.createObjectNode();
    arguments.set("price", DecimalNode.valueOf(new BigDecimal("1.10")));
    arguments.set("big", JSON.getNodeFactory().numberNode(big));
    TaskRecord task = TaskRecord.of(TASK_ID, "exec-1", request(arguments), JSON.createArrayNode());

    String text = TaskRecordCodec.encode(task);
    JsonNode read = TaskRecordCodec.decode(text).request().arguments();

    assertThat(text).contains("1.10").contains("1180591620717411303424");
    assertThat(read.get("price").decimalValue()).isEqualTo(new BigDecimal("1.10"));
    assertThat(read.get("big").bigIntegerValue()).isEqualTo(big);
    assertThat(TaskRecordCodec.encode(TaskRecordCodec.decode(text))).isEqualTo(text);
  }

  @Test
  void large_doubles_round_trip_byte_for_byte_everywhere() {
    ArrayNode journal = JSON.createArrayNode();
    journal.add(1e20).add(1e300);
    ObjectNode arguments = JSON.createObjectNode().put("d", 1e20);
    arguments.put("f", 1e300);
    TaskRecord working = TaskRecord.of(TASK_ID, "exec-1", request(arguments), journal);
    ObjectNode outcome = JSON.createObjectNode().put("d", 1e20);
    outcome.putArray("list").add(1e300);
    TaskRecord task = working.withPhase(new TaskPhase(TaskState.COMPLETED, null, NANOS, outcome));

    String text = TaskRecordCodec.encode(task);

    assertThat(TaskRecordCodec.encode(TaskRecordCodec.decode(text))).isEqualTo(text);
    assertThat(journal.get(0).isDouble()).isTrue();
  }

  @Test
  void a_minimal_record_round_trips() {
    TaskRequest bare =
        new TaskRequest("job", null, null, null, TakeoverPolicy.RESUME, NANOS, Duration.ofHours(1));
    TaskRecord task = TaskRecord.of(TASK_ID, "exec-1", bare, JSON.createArrayNode());

    String text = TaskRecordCodec.encode(task);
    TaskRecord decoded = TaskRecordCodec.decode(text);

    assertThat(decoded.lease()).isNull();
    assertThat(decoded.input()).isNull();
    assertThat(decoded.phase().outcome()).isNull();
    assertThat(decoded.phase().statusMessage()).isNull();
    assertThat(decoded.request().principal()).isNull();
    assertThat(decoded.request().arguments()).isNull();
    assertThat(TaskRecordCodec.encode(decoded)).isEqualTo(text);
  }

  @Test
  void the_text_carries_version_1() {
    String text = TaskRecordCodec.encode(full());

    assertThat(JSON.readTree(text).get("v").asInt()).isEqualTo(1);
  }

  @Test
  void an_unknown_version_is_rejected() {
    ObjectNode tree = (ObjectNode) JSON.readTree(TaskRecordCodec.encode(full()));
    tree.put("v", 2);
    String text = tree.toString();

    assertThatThrownBy(() -> TaskRecordCodec.decode(text))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("version 2");
  }

  @Test
  void malformed_text_is_rejected() {
    assertThatThrownBy(() -> TaskRecordCodec.decode("{not json"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void text_missing_a_required_field_is_rejected() {
    ObjectNode tree = (ObjectNode) JSON.readTree(TaskRecordCodec.encode(full()));
    tree.remove("taskId");
    String text = tree.toString();

    assertThatThrownBy(() -> TaskRecordCodec.decode(text))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void text_that_is_not_an_object_is_rejected() {
    assertThatThrownBy(() -> TaskRecordCodec.decode("[1]"))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
