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
import static org.jwcarman.clew.engine.task.TaskFixtures.T0;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.TakeoverPolicy;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/** The builders stores construct the SPI records with: they build what the constructors build. */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class TaskBuildersTest {

  private static final JsonNodeFactory NODES = JsonNodeFactory.instance;
  private static final ObjectNode ARGUMENTS = NODES.objectNode().put("city", "Paris");
  private static final ObjectNode CAPABILITIES = NODES.objectNode().put("elicitation", true);
  private static final ObjectNode ATTRIBUTES = NODES.objectNode().put("tenant", "acme");
  private static final ObjectNode OUTCOME = NODES.objectNode().put("code", -32603);
  private static final ObjectNode PENDING = NODES.objectNode().put("mode", "form");
  private static final ObjectNode RESPONSES = NODES.objectNode().put("name", "Ada");
  private static final Duration TTL = Duration.ofHours(1);
  private static final Lease LEASE = new Lease("node-a", T0.plusSeconds(30));

  private static TaskRequest request() {
    return new TaskRequest(
        "slow", ARGUMENTS, CAPABILITIES, "alice", ATTRIBUTES, TakeoverPolicy.FAIL, T0, TTL);
  }

  private static TaskRequest.Builder requestBuilder() {
    return TaskRequest.builder()
        .toolName("slow")
        .arguments(ARGUMENTS)
        .clientCapabilities(CAPABILITIES)
        .owner("alice")
        .attributes(ATTRIBUTES)
        .onTakeover(TakeoverPolicy.FAIL)
        .createdAt(T0)
        .ttl(TTL);
  }

  @Nested
  class Task_request {

    @Test
    void builds_what_the_constructor_builds() {
      assertThat(requestBuilder().build()).isEqualTo(request());
    }

    @Test
    void leaves_the_optional_parts_null() {
      TaskRequest bare =
          TaskRequest.builder()
              .toolName("slow")
              .attributes(ATTRIBUTES)
              .onTakeover(TakeoverPolicy.RESUME)
              .createdAt(T0)
              .ttl(TTL)
              .build();

      assertThat(bare.arguments()).isNull();
      assertThat(bare.clientCapabilities()).isNull();
      assertThat(bare.owner()).isNull();
    }

    @Test
    void validates_as_the_constructor_does() {
      TaskRequest.Builder noAttributes = requestBuilder().attributes(null);
      TaskRequest.Builder noTtl = requestBuilder().ttl(Duration.ZERO);

      assertThatThrownBy(noAttributes::build)
          .isInstanceOf(NullPointerException.class)
          .hasMessage("attributes");
      assertThatThrownBy(noTtl::build).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void to_builder_copies_every_part() {
      TaskRequest request = request();

      assertThat(request.toBuilder().build()).isEqualTo(request);
      assertThat(request.toBuilder().ttl(Duration.ofMinutes(1)).build().ttl())
          .isEqualTo(Duration.ofMinutes(1));
    }
  }

  @Nested
  class Task_record {

    private final TaskPhase phase = new TaskPhase(TaskState.FAILED, "lost", T0, OUTCOME);
    private final ArrayNode journal = NODES.arrayNode().add("step");
    private final TaskInput input = new TaskInput("name", PENDING, RESPONSES);

    private TaskRecord.Builder recordBuilder() {
      return TaskRecord.builder()
          .taskId("task-1")
          .executionId("exec-1")
          .request(request())
          .phase(phase)
          .journal(journal)
          .input(input)
          .lease(LEASE)
          .attempts(2);
    }

    @Test
    void builds_what_the_constructor_builds() {
      assertThat(recordBuilder().build())
          .isEqualTo(
              new TaskRecord("task-1", "exec-1", request(), phase, journal, input, LEASE, 2));
    }

    @Test
    void leaves_the_input_and_lease_null_and_the_attempts_zero() {
      TaskRecord bare =
          TaskRecord.builder()
              .taskId("task-1")
              .executionId("exec-1")
              .request(request())
              .phase(phase)
              .journal(journal)
              .build();

      assertThat(bare.input()).isNull();
      assertThat(bare.lease()).isNull();
      assertThat(bare.attempts()).isZero();
    }

    @Test
    void validates_as_the_constructor_does() {
      TaskRecord.Builder noJournal = recordBuilder().journal(null);
      TaskRecord.Builder negative = recordBuilder().attempts(-1);

      assertThatThrownBy(noJournal::build)
          .isInstanceOf(NullPointerException.class)
          .hasMessage("journal");
      assertThatThrownBy(negative::build).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void to_builder_copies_every_part() {
      TaskRecord task = recordBuilder().build();

      assertThat(task.toBuilder().build()).isEqualTo(task);
      assertThat(task.toBuilder().attempts(3).build().attempts()).isEqualTo(3);
    }
  }

  @Nested
  class Task_phase {

    @Test
    void builds_what_the_constructor_builds() {
      TaskPhase built =
          TaskPhase.builder()
              .state(TaskState.FAILED)
              .statusMessage("lost")
              .lastUpdatedAt(T0)
              .outcome(OUTCOME)
              .build();

      assertThat(built).isEqualTo(new TaskPhase(TaskState.FAILED, "lost", T0, OUTCOME));
    }

    @Test
    void validates_as_the_constructor_does() {
      TaskPhase.Builder noOutcome =
          TaskPhase.builder().state(TaskState.COMPLETED).lastUpdatedAt(T0);

      assertThatThrownBy(noOutcome::build).isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Nested
  class Task_input {

    @Test
    void builds_what_the_constructor_builds() {
      TaskInput built =
          TaskInput.builder()
              .pendingKey("name")
              .pendingRequest(PENDING)
              .inputResponses(RESPONSES)
              .build();

      assertThat(built).isEqualTo(new TaskInput("name", PENDING, RESPONSES));
    }

    @Test
    void validates_as_the_constructor_does() {
      TaskInput.Builder noKey = TaskInput.builder().pendingRequest(PENDING);

      assertThatThrownBy(noKey::build)
          .isInstanceOf(NullPointerException.class)
          .hasMessage("pendingKey");
    }
  }

  @Nested
  class Lease_builder {

    @Test
    void builds_what_the_constructor_builds() {
      Instant end = T0.plusSeconds(30);

      assertThat(Lease.builder().owner("node-a").expiresAt(end).build()).isEqualTo(LEASE);
    }

    @Test
    void validates_as_the_constructor_does() {
      Lease.Builder noOwner = Lease.builder().expiresAt(T0);

      assertThatThrownBy(noOwner::build)
          .isInstanceOf(NullPointerException.class)
          .hasMessage("owner");
    }
  }

  @Nested
  class Active_counts {

    @Test
    void builds_what_the_constructor_builds() {
      assertThat(ActiveCounts.builder().owner(2).total(5).build())
          .isEqualTo(new ActiveCounts(2, 5));
    }

    @Test
    void validates_as_the_constructor_does() {
      ActiveCounts.Builder overTotal = ActiveCounts.builder().owner(6).total(5);

      assertThatThrownBy(overTotal::build).isInstanceOf(IllegalArgumentException.class);
    }
  }
}
