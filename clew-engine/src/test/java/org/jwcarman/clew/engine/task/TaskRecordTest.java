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
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class TaskRecordTest {

  private static final JsonNodeFactory NODES = JsonNodeFactory.instance;
  private static final Instant NOW = T0.plusSeconds(5);
  private static final String HALFWAY = "halfway";
  private static final Lease LEASE = new Lease("node-a", T0.plusSeconds(30), "token");

  private static ObjectNode answers(String key) {
    ObjectNode responses = NODES.objectNode();
    responses.set(key, NODES.objectNode());
    return responses;
  }

  @Nested
  class Creation {

    @Test
    void a_new_record_is_working_at_its_creation_time_with_no_input_or_lease() {
      TaskRecord task = TaskFixtures.working("t1");

      assertThat(task.phase().state()).isEqualTo(TaskState.WORKING);
      assertThat(task.phase().lastUpdatedAt()).isEqualTo(T0);
      assertThat(task.phase().outcome()).isNull();
      assertThat(task.input()).isNull();
      assertThat(task.lease()).isNull();
      assertThat(task.attempts()).isZero();
    }

    @Test
    void attempts_are_never_negative() {
      TaskRecord task = TaskFixtures.working("t1");

      assertThatThrownBy(() -> task.withAttempts(-1))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("attempts must not be negative, but was -1");
    }

    @Test
    void an_outcome_is_required_when_completed() {
      assertThatThrownBy(() -> new TaskPhase(TaskState.COMPLETED, null, NOW, null))
          .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void an_outcome_is_rejected_when_working() {
      ObjectNode outcome = NODES.objectNode();

      assertThatThrownBy(() -> new TaskPhase(TaskState.WORKING, null, NOW, outcome))
          .isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Nested
  class Terminal_states {

    @Test
    void a_failed_status_is_the_errors_message_without_nul() {
      ObjectNode error = NODES.objectNode().put("code", -32603).put("message", "a\u0000b\u0000");

      assertThat(TaskRecord.failedStatus(error)).isEqualTo("ab");
      assertThat(TaskFixtures.working("t1").settle(TaskState.FAILED, error, NOW).phase())
          .extracting(TaskPhase::statusMessage, TaskPhase::outcome)
          .containsExactly("ab", error);
    }

    @ParameterizedTest
    @EnumSource(
        value = TaskState.class,
        names = {"COMPLETED", "FAILED", "CANCELLED"})
    void terminal_states_are_final(TaskState state) {
      JsonNode outcome = state == TaskState.CANCELLED ? null : NODES.objectNode();
      TaskRecord task =
          TaskFixtures.working("t1")
              .awaitInput("k", NODES.objectNode(), NODES.arrayNode(), NOW)
              .withPhase(new TaskPhase(state, null, NOW, outcome));
      ObjectNode responses = answers("k");
      assertThat(state.terminal()).isTrue();

      assertThat(task.settle(TaskState.COMPLETED, NODES.objectNode(), NOW)).isSameAs(task);
      assertThat(task.settle(TaskState.FAILED, NODES.objectNode(), NOW)).isSameAs(task);
      assertThat(task.cancel(NOW)).isSameAs(task);
      assertThat(task.awaitInput("k", NODES.objectNode(), NODES.arrayNode(), NOW)).isSameAs(task);
      assertThat(task.resume(responses, LEASE, NOW)).isSameAs(task);
      assertThat(task.claim(LEASE, NOW)).isSameAs(task);
    }

    @Test
    void settle_completes_with_the_result_and_releases_the_lease() {
      ObjectNode result = NODES.objectNode();

      TaskRecord settled =
          TaskFixtures.working("t1").withLease(LEASE).settle(TaskState.COMPLETED, result, NOW);

      assertThat(settled.phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(settled.phase().outcome()).isSameAs(result);
      assertThat(settled.phase().lastUpdatedAt()).isEqualTo(NOW);
      assertThat(settled.lease()).isNull();
    }

    @Test
    void a_failed_task_takes_its_errors_message_as_status() {
      TaskRecord halfway = halfway();
      ObjectNode error = NODES.objectNode().put("code", -32602).put("message", "bad answer");

      TaskRecord failed = halfway.settle(TaskState.FAILED, error, NOW);

      assertThat(failed.phase().statusMessage()).isEqualTo("bad answer");
    }

    @Test
    void a_failed_task_whose_error_has_no_message_has_no_status() {
      TaskRecord halfway = halfway();
      ObjectNode error = NODES.objectNode().put("code", -32603).put("message", 7);

      TaskRecord failed = halfway.settle(TaskState.FAILED, error, NOW);

      assertThat(failed.phase().statusMessage()).isNull();
    }

    @Test
    void a_completed_task_keeps_its_status() {
      TaskRecord completed = halfway().settle(TaskState.COMPLETED, NODES.objectNode(), NOW);

      assertThat(completed.phase().statusMessage()).isEqualTo(HALFWAY);
    }

    private TaskRecord halfway() {
      TaskRecord task = TaskFixtures.working("t1").withLease(LEASE);
      return task.withPhase(new TaskPhase(TaskState.WORKING, HALFWAY, NOW, null));
    }

    @Test
    void settle_refuses_a_state_that_is_not_an_ending() {
      TaskRecord task = TaskFixtures.working("t1");
      ObjectNode result = NODES.objectNode();

      assertThatThrownBy(() -> task.settle(TaskState.WORKING, result, NOW))
          .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void settle_needs_a_state() {
      TaskRecord task = TaskFixtures.working("t1");
      ObjectNode result = NODES.objectNode();

      assertThatThrownBy(() -> task.settle(null, result, NOW))
          .isInstanceOf(NullPointerException.class);
    }

    @Test
    void cancel_from_input_required_clears_the_input() {
      TaskRecord waiting =
          TaskFixtures.working("t1").awaitInput("k", NODES.objectNode(), NODES.arrayNode(), NOW);

      TaskRecord cancelled = waiting.cancel(NOW.plusSeconds(1));

      assertThat(cancelled.phase().state()).isEqualTo(TaskState.CANCELLED);
      assertThat(cancelled.input()).isNull();
    }

    @Test
    void cancel_ends_the_task_without_an_outcome() {
      TaskRecord cancelled = TaskFixtures.working("t1").withLease(LEASE).cancel(NOW);

      assertThat(cancelled.phase().state()).isEqualTo(TaskState.CANCELLED);
      assertThat(cancelled.phase().outcome()).isNull();
      assertThat(cancelled.lease()).isNull();
    }
  }

  @Nested
  class Input {

    private final TaskRecord waiting =
        TaskFixtures.working("t1")
            .withLease(LEASE)
            .awaitInput("name", NODES.objectNode(), NODES.arrayNode().add("entry"), NOW);

    @Test
    void awaiting_input_records_the_request_and_journal_and_releases_the_lease() {
      assertThat(waiting.phase().state()).isEqualTo(TaskState.INPUT_REQUIRED);
      assertThat(waiting.input().pendingKey()).isEqualTo("name");
      assertThat(waiting.input().inputResponses()).isNull();
      assertThat(waiting.journal()).hasSize(1);
      assertThat(waiting.lease()).isNull();
    }

    @Test
    void resume_needs_the_pending_key() {
      assertThat(waiting.resume(answers("other"), LEASE, NOW)).isSameAs(waiting);
      assertThat(waiting.resume(NODES.objectNode(), LEASE, NOW)).isSameAs(waiting);
      assertThat(waiting.resume(null, LEASE, NOW)).isSameAs(waiting);
    }

    @Test
    void resume_with_the_pending_key_works_under_the_new_lease() {
      ObjectNode responses = answers("name");

      TaskRecord resumed = waiting.resume(responses, LEASE, NOW.plusSeconds(1));

      assertThat(resumed.phase().state()).isEqualTo(TaskState.WORKING);
      assertThat(resumed.input().inputResponses()).isEqualTo(responses);
      assertThat(resumed.lease()).isEqualTo(LEASE);
    }

    @Test
    void resume_keeps_only_the_pending_keys_response() {
      ObjectNode responses = answers("name");
      responses.set("extra", NODES.objectNode());

      TaskRecord resumed = waiting.resume(responses, LEASE, NOW);

      assertThat(resumed.input().inputResponses().propertyNames()).containsExactly("name");
      assertThat(responses.propertyNames()).containsExactly("name", "extra");
    }

    @Test
    void resume_bumps_last_updated_at() {
      TaskRecord resumed = waiting.resume(answers("name"), LEASE, NOW.plusSeconds(7));

      assertThat(resumed.phase().lastUpdatedAt()).isEqualTo(NOW.plusSeconds(7));
    }

    @Test
    void resume_only_applies_to_a_task_waiting_for_input() {
      TaskRecord working = TaskFixtures.working("t1");

      assertThat(working.resume(answers("name"), LEASE, NOW)).isSameAs(working);
    }
  }

  @Nested
  class Claiming {

    @Test
    void claim_only_takes_a_free_or_expired_lease() {
      Lease other = new Lease("node-b", NOW.plusSeconds(60), "token");
      TaskRecord free = TaskFixtures.working("t1");
      TaskRecord live = free.withLease(LEASE);
      Lease lapsing = new Lease("node-c", NOW, "token");
      TaskRecord lapsed = free.withLease(lapsing);

      assertThat(free.claim(other, NOW).lease()).isEqualTo(other);
      assertThat(live.claim(other, NOW)).isSameAs(live);
      assertThat(lapsed.claim(other, NOW).lease()).isEqualTo(other);
    }

    @Test
    void a_claim_of_an_expired_lease_counts_one_more_attempt() {
      Lease expired = new Lease("node-b", NOW, "token");
      TaskRecord twice =
          TaskFixtures.working("t1").withAttempts(1).withLease(expired).claim(LEASE, NOW);

      assertThat(twice.attempts()).isEqualTo(2);
    }

    @Test
    void a_claim_of_a_task_with_no_lease_counts_no_attempt() {
      TaskRecord claimed = TaskFixtures.working("t1").withAttempts(1).claim(LEASE, NOW);

      assertThat(claimed.lease()).isEqualTo(LEASE);
      assertThat(claimed.attempts()).isOne();
    }

    @Test
    void every_other_transition_keeps_the_attempts() {
      TaskRecord task = TaskFixtures.working("t1").withAttempts(3).withLease(LEASE);
      TaskRecord waiting = task.awaitInput("k", NODES.objectNode(), NODES.arrayNode(), NOW);

      assertThat(waiting.attempts()).isEqualTo(3);
      assertThat(waiting.resume(answers("k"), LEASE, NOW).attempts()).isEqualTo(3);
      assertThat(task.settle(TaskState.COMPLETED, NODES.objectNode(), NOW).attempts()).isEqualTo(3);
      assertThat(task.cancel(NOW).attempts()).isEqualTo(3);
      assertThat(task.withPhase(task.phase()).attempts()).isEqualTo(3);
      assertThat(task.withJournal(NODES.arrayNode()).attempts()).isEqualTo(3);
      assertThat(task.withRequest(task.request()).attempts()).isEqualTo(3);
      assertThat(task.withLease(null).attempts()).isEqualTo(3);
    }

    @Test
    void claim_bumps_last_updated_at() {
      TaskRecord claimed = TaskFixtures.working("t1").claim(LEASE, NOW);

      assertThat(claimed.phase().lastUpdatedAt()).isEqualTo(NOW);
    }

    @Test
    void claim_does_not_apply_to_a_task_waiting_for_input() {
      TaskRecord waiting =
          TaskFixtures.working("t1").awaitInput("k", NODES.objectNode(), NODES.arrayNode(), NOW);

      assertThat(waiting.claim(LEASE, NOW)).isSameAs(waiting);
    }
  }

  @Nested
  class Expiry {

    @Test
    void expired_at_created_plus_ttl() {
      TaskRecord task = TaskFixtures.working("t1", Duration.ofMinutes(10));

      assertThat(task.expired(T0.plus(Duration.ofMinutes(10)).minusMillis(1))).isFalse();
      assertThat(task.expired(T0.plus(Duration.ofMinutes(10)))).isTrue();
    }

    @Test
    void a_lease_expires_at_its_deadline() {
      assertThat(LEASE.expired(T0.plusSeconds(29))).isFalse();
      assertThat(LEASE.expired(T0.plusSeconds(30))).isTrue();
    }
  }

  @Nested
  class States {

    @Test
    void wire_names_follow_the_spec() {
      assertThat(Stream.of(TaskState.values()).map(TaskState::wireName))
          .containsExactly("working", "input_required", "completed", "failed", "cancelled");
    }
  }

  @Nested
  class Resuming_without_responses {

    @Test
    void a_resume_with_no_responses_changes_nothing() {
      TaskRecord waiting =
          TaskFixtures.working("t1")
              .withLease(LEASE)
              .awaitInput("name", NODES.objectNode(), NODES.arrayNode(), NOW);

      assertThat(waiting.resume(null, LEASE, NOW)).isSameAs(waiting);
    }
  }
}
