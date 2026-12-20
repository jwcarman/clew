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
import static org.jwcarman.clew.engine.task.TaskRunnerTest.awaitEnd;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.UnaryOperator;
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
    void a_write_is_made_under_its_own_lease() {
      TaskExecution execution = execution();
      List<Lease> seen = new ArrayList<>();

      assertThat(execution.fenced(seen::add)).isTrue();
      assertThat(seen).containsExactly(OWN);
      assertThat(execution.lease()).isEqualTo(OWN);
    }

    @Test
    void a_renewal_the_store_holds_replaces_the_lease() {
      TaskExecution execution = execution();

      assertThat(execution.renew(held -> RENEWED)).isTrue();

      assertThat(execution.lease()).isEqualTo(RENEWED);
      List<Lease> seen = new ArrayList<>();
      execution.fenced(seen::add);
      assertThat(seen).containsExactly(RENEWED);
    }

    @Test
    void a_renewal_is_made_from_the_lease_held() {
      TaskExecution execution = execution();
      List<Lease> held = new ArrayList<>();

      execution.renew(lease -> {
        held.add(lease);
        return RENEWED;
      });

      assertThat(held).containsExactly(OWN);
    }

    @Test
    void a_renewal_that_finds_no_lease_of_its_own_keeps_the_lease_and_reports_the_loss() {
      TaskExecution execution = execution();

      assertThat(execution.renew(held -> null)).isFalse();

      assertThat(execution.lease()).isEqualTo(OWN);
    }

    @Test
    void a_renewal_while_a_write_is_in_flight_is_skipped() {
      TaskExecution execution = execution();
      AtomicBoolean renewed = new AtomicBoolean();
      AtomicBoolean held = new AtomicBoolean();

      execution.fenced(lease -> {
        Thread renewer =
            Thread.ofVirtual()
                .start(() ->
                    held.set(
                        execution.renew(next -> {
                          renewed.set(true);
                          return RENEWED;
                        })));
        awaitEnd(renewer);
        return true;
      });

      assertThat(held).isTrue();
      assertThat(renewed).isFalse();
      assertThat(execution.lease()).isEqualTo(OWN);
    }

    @Test
    void a_renewal_that_throws_keeps_the_lease() {
      TaskExecution execution = execution();
      UnaryOperator<Lease> failing =
          held -> {
            throw new IllegalStateException("store down");
          };

      assertThatThrownBy(() -> execution.renew(failing)).isInstanceOf(IllegalStateException.class);

      assertThat(execution.lease()).isEqualTo(OWN);
      assertThat(execution.fenced(held -> true)).isTrue();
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
