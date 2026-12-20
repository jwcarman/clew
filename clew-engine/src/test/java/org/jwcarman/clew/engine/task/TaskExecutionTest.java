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
import java.util.concurrent.ThreadFactory;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.TakeoverPolicy;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class TaskExecutionTest {

  private static final Instant DEADLINE = T0.plus(Duration.ofHours(1));
  private static final Lease OWN = new Lease("node-a", T0.plus(Duration.ofSeconds(30)), "token");
  private static final Lease RENEWED =
      new Lease("node-a", T0.plus(Duration.ofSeconds(40)), "token");
  private static final Lease LAST = new Lease("node-a", T0.plus(Duration.ofSeconds(60)), "token");
  private static final Lease LATER = new Lease("node-a", T0.plus(Duration.ofSeconds(50)), "token");
  private static final Lease OTHER = new Lease("node-b", T0.plus(Duration.ofSeconds(30)), "token");

  private final TrackedThreads threads = new TrackedThreads();

  private TaskExecution execution() {
    return new TaskExecution(
        "task-1",
        DEADLINE,
        OWN,
        TakeoverPolicy.RESUME,
        threads,
        running -> {},
        (thread, thrown) -> {});
  }

  @Nested
  class Creation {

    @Test
    void a_thread_factory_that_makes_no_thread_is_refused() {
      ThreadFactory none = body -> null;

      assertThatThrownBy(() ->
              new TaskExecution(
                  "task-1",
                  DEADLINE,
                  OWN,
                  TakeoverPolicy.RESUME,
                  none,
                  running -> {},
                  (thread, thrown) -> {}))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("no thread");
    }
  }

  @Nested
  class Holding_a_lease {

    @Test
    void holds_its_own_lease_only() {
      TaskExecution execution = execution();

      assertThat(execution.leases()).containsExactly(OWN);
      assertThat(execution.lease()).isEqualTo(OWN);
    }

    @Test
    void accepts_the_lease_being_renewed_after_its_own() {
      TaskExecution execution = execution();

      execution.renewing(RENEWED, T0);

      assertThat(execution.leases()).containsExactly(OWN, RENEWED);
      assertThat(execution.leases()).doesNotContain(OTHER);
    }

    @Test
    void holds_only_the_renewed_lease_once_the_renewal_is_done() {
      TaskExecution execution = execution();
      execution.renewing(RENEWED, T0);

      execution.renewed(RENEWED);

      assertThat(execution.leases()).containsExactly(RENEWED);
      assertThat(execution.lease()).isEqualTo(RENEWED);
    }

    @Test
    void keeps_accepting_an_unconfirmed_renewal_alongside_a_later_one() {
      TaskExecution execution = execution();
      execution.renewing(RENEWED, T0);

      execution.renewing(LATER, T0);

      assertThat(execution.leases()).containsExactly(OWN, LATER, RENEWED);
    }

    @Test
    void drops_an_unconfirmed_renewal_that_has_expired_when_a_later_one_is_added() {
      TaskExecution execution = execution();
      execution.renewing(RENEWED, T0);
      execution.renewing(LATER, T0);

      execution.renewing(LAST, RENEWED.expiresAt());

      assertThat(execution.leases()).containsExactly(OWN, LAST, LATER);
      assertThat(execution.pendingLeases()).isEqualTo(2);
    }

    @Test
    void keeps_the_newest_unconfirmed_renewal_even_once_it_has_expired() {
      TaskExecution execution = execution();
      execution.renewing(RENEWED, T0);

      execution.renewing(LAST, LAST.expiresAt());

      assertThat(execution.leases()).containsExactly(OWN, LAST, RENEWED);
    }

    @Test
    void never_drops_its_own_lease_however_late() {
      TaskExecution execution = execution();

      execution.renewing(LAST, LAST.expiresAt());

      assertThat(execution.leases()).containsExactly(OWN, LAST);
    }

    @Test
    void drops_every_unconfirmed_renewal_once_a_later_one_is_confirmed() {
      TaskExecution execution = execution();
      execution.renewing(RENEWED, T0);
      execution.renewing(LATER, T0);

      execution.renewed(LATER);

      assertThat(execution.leases()).containsExactly(LATER);
    }
  }

  @Nested
  class Expiry {

    @Test
    void the_task_expires_at_its_deadline() {
      TaskExecution execution = execution();

      assertThat(execution.expired(DEADLINE.minusMillis(1))).isFalse();
      assertThat(execution.expired(DEADLINE)).isTrue();
    }
  }
}
