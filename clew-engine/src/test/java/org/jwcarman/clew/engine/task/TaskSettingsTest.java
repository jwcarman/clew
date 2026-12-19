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

import java.time.Duration;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class TaskSettingsTest {

  private static final Duration HOUR = Duration.ofHours(1);
  private static final Duration SECOND = Duration.ofSeconds(1);
  private static final Duration LEASE = Duration.ofSeconds(30);
  private static final Duration BEAT = Duration.ofSeconds(10);
  private static final TaskSettings.Limits LIMITS =
      new TaskSettings.Limits(256, SECOND, 5, 10_000, 100);

  @Nested
  class Defaults {

    @Test
    void match_the_documented_values() {
      TaskSettings defaults = TaskSettings.defaults();

      assertThat(defaults.ttl()).isEqualTo(HOUR);
      assertThat(defaults.pollInterval()).isEqualTo(SECOND);
      assertThat(defaults.leaseDuration()).isEqualTo(LEASE);
      assertThat(defaults.heartbeatInterval()).isEqualTo(BEAT);
      assertThat(defaults.maxJournalBytes()).isEqualTo(1_048_576);
      assertThat(defaults.nodeId()).matches("[0-9a-f]{16}");
      assertThat(defaults.maxRunning()).isEqualTo(256);
      assertThat(defaults.statusInterval()).isEqualTo(SECOND);
      assertThat(defaults.maxAttempts()).isEqualTo(5);
      assertThat(defaults.maxActive()).isEqualTo(10_000);
      assertThat(defaults.maxActivePerOwner()).isEqualTo(100);
    }

    @Test
    void node_ids_are_random() {
      assertThat(TaskSettings.randomNodeId())
          .matches("[0-9a-f]{16}")
          .isNotEqualTo(TaskSettings.randomNodeId());
    }

    @Test
    void each_call_gets_its_own_node_id() {
      assertThat(TaskSettings.defaults().nodeId()).isNotEqualTo(TaskSettings.defaults().nodeId());
    }
  }

  @Nested
  class Validation {

    @Test
    void the_heartbeat_is_at_most_half_the_lease() {
      Duration justOverHalf = LEASE.dividedBy(2).plusNanos(1);

      assertThatThrownBy(
              () -> new TaskSettings(HOUR, SECOND, LEASE, justOverHalf, 1024, "n", LIMITS))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage(
              "clew.tasks.heartbeat-interval (PT15.000000001S) must be at most half of"
                  + " clew.tasks.lease-duration (PT30S)");
      assertThatThrownBy(() -> new TaskSettings(HOUR, SECOND, LEASE, LEASE, 1024, "n", LIMITS))
          .isInstanceOf(IllegalArgumentException.class);
      assertThat(
              new TaskSettings(HOUR, SECOND, LEASE, LEASE.dividedBy(2), 1024, "n", LIMITS)
                  .heartbeatInterval())
          .isEqualTo(Duration.ofSeconds(15));
    }

    @Test
    void durations_must_be_positive() {
      Duration negativeSecond = SECOND.negated();

      assertThatThrownBy(
              () -> new TaskSettings(Duration.ZERO, SECOND, LEASE, BEAT, 1024, "n", LIMITS))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("clew.tasks.ttl must be positive, but was PT0S");
      assertThatThrownBy(
              () -> new TaskSettings(HOUR, negativeSecond, LEASE, BEAT, 1024, "n", LIMITS))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("clew.tasks.poll-interval must be positive, but was PT-1S");
      assertThatThrownBy(
              () -> new TaskSettings(HOUR, SECOND, LEASE, Duration.ZERO, 1024, "n", LIMITS))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("clew.tasks.heartbeat-interval must be positive, but was PT0S");
    }

    @Test
    void the_ttl_is_at_most_a_year() {
      Duration tooLong = TaskRequest.MAX_TTL.plusSeconds(1);

      assertThatThrownBy(() -> new TaskSettings(tooLong, SECOND, LEASE, BEAT, 1024, "n", LIMITS))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("clew.tasks.ttl must be at most 365 days, but was " + tooLong);
    }

    @Test
    void the_journal_cap_must_be_positive() {
      assertThatThrownBy(() -> new TaskSettings(HOUR, SECOND, LEASE, BEAT, 0, "n", LIMITS))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("clew.tasks.max-journal-size must be positive, but was 0");
    }

    @Test
    void the_node_id_must_not_be_blank() {
      assertThatThrownBy(() -> new TaskSettings(HOUR, SECOND, LEASE, BEAT, 1024, " ", LIMITS))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("clew.tasks.node-id must not be blank");
    }

    @Test
    void the_node_id_fits_in_255_characters() {
      String longest = "n".repeat(255);
      String tooLong = "n".repeat(256);

      assertThat(new TaskSettings(HOUR, SECOND, LEASE, BEAT, 1024, longest, LIMITS).nodeId())
          .isEqualTo(longest);
      assertThatThrownBy(() -> new TaskSettings(HOUR, SECOND, LEASE, BEAT, 1024, tooLong, LIMITS))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("clew.tasks.node-id must be at most 255 characters, but is 256");
    }

    @Test
    void the_running_cap_must_be_at_least_one() {
      TaskSettings.Limits none = new TaskSettings.Limits(0, SECOND, 5, 10_000, 100);

      assertThatThrownBy(() -> new TaskSettings(HOUR, SECOND, LEASE, BEAT, 1024, "n", none))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("clew.tasks.max-running must be at least 1, but was 0");
    }

    @Test
    void the_attempt_limit_must_be_at_least_one() {
      TaskSettings.Limits none = new TaskSettings.Limits(1, SECOND, 0, 10_000, 100);

      assertThatThrownBy(() -> new TaskSettings(HOUR, SECOND, LEASE, BEAT, 1024, "n", none))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("clew.tasks.max-attempts must be at least 1, but was 0");
    }

    @Test
    void the_active_cap_must_be_at_least_one() {
      TaskSettings.Limits none = new TaskSettings.Limits(1, SECOND, 1, 0, 1);

      assertThatThrownBy(() -> new TaskSettings(HOUR, SECOND, LEASE, BEAT, 1024, "n", none))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("clew.tasks.max-active must be at least 1, but was 0");
    }

    @Test
    void the_per_owner_active_cap_must_be_at_least_one() {
      TaskSettings.Limits none = new TaskSettings.Limits(1, SECOND, 1, 1, 0);

      assertThatThrownBy(() -> new TaskSettings(HOUR, SECOND, LEASE, BEAT, 1024, "n", none))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("clew.tasks.max-active-per-owner must be at least 1, but was 0");
    }

    @Test
    void active_caps_of_one_are_allowed() {
      TaskSettings.Limits single = new TaskSettings.Limits(1, SECOND, 1, 1, 1);

      TaskSettings settings = new TaskSettings(HOUR, SECOND, LEASE, BEAT, 1024, "n", single);

      assertThat(settings.maxActive()).isEqualTo(1);
      assertThat(settings.maxActivePerOwner()).isEqualTo(1);
    }

    @Test
    void one_attempt_is_allowed() {
      TaskSettings.Limits once = new TaskSettings.Limits(1, SECOND, 1, 10_000, 100);

      assertThat(new TaskSettings(HOUR, SECOND, LEASE, BEAT, 1024, "n", once).maxAttempts())
          .isEqualTo(1);
    }

    @Test
    void the_status_interval_must_be_positive() {
      TaskSettings.Limits never = new TaskSettings.Limits(1, Duration.ZERO, 5, 10_000, 100);

      assertThatThrownBy(() -> new TaskSettings(HOUR, SECOND, LEASE, BEAT, 1024, "n", never))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("clew.tasks.status-interval must be positive, but was PT0S");
    }

    @Test
    void the_limits_are_required() {
      assertThatThrownBy(() -> new TaskSettings(HOUR, SECOND, LEASE, BEAT, 1024, "n", null))
          .isInstanceOf(NullPointerException.class)
          .hasMessage("limits");
    }

    @Test
    void every_value_is_required() {
      assertThatThrownBy(() -> new TaskSettings(HOUR, SECOND, LEASE, BEAT, 1024, null, LIMITS))
          .isInstanceOf(NullPointerException.class)
          .hasMessage("nodeId");
      assertThatThrownBy(() -> new TaskSettings(null, SECOND, LEASE, BEAT, 1024, "n", LIMITS))
          .isInstanceOf(NullPointerException.class)
          .hasMessage("ttl");
    }
  }
}
