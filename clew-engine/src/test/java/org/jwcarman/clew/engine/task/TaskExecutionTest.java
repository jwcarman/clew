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
import java.util.concurrent.ThreadFactory;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class TaskExecutionTest {

  private static final Lease OWN = new Lease("node-a", T0.plus(Duration.ofSeconds(30)));
  private static final Lease RENEWED = new Lease("node-a", T0.plus(Duration.ofSeconds(40)));
  private static final Lease OTHER = new Lease("node-b", T0.plus(Duration.ofSeconds(30)));

  private final TrackedThreads threads = new TrackedThreads();

  private TaskExecution execution() {
    return new TaskExecution("task-1", OWN, threads, running -> {}, (thread, thrown) -> {});
  }

  @Nested
  class Creation {

    @Test
    void a_thread_factory_that_makes_no_thread_is_refused() {
      ThreadFactory none = body -> null;

      assertThatThrownBy(
              () -> new TaskExecution("task-1", OWN, none, running -> {}, (thread, thrown) -> {}))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("no thread");
    }
  }

  @Nested
  class Holding_a_lease {

    @Test
    void holds_its_own_lease_and_no_other() {
      TaskExecution execution = execution();

      assertThat(execution.holds(OWN)).isTrue();
      assertThat(execution.holds(OTHER)).isFalse();
      assertThat(execution.holds(null)).isFalse();
    }

    @Test
    void accepts_the_lease_being_renewed_as_well_as_its_own() {
      TaskExecution execution = execution();

      execution.renewing(RENEWED);

      assertThat(execution.holds(RENEWED)).isTrue();
      assertThat(execution.holds(OWN)).isTrue();
    }

    @Test
    void holds_only_the_renewed_lease_once_the_renewal_is_done() {
      TaskExecution execution = execution();
      execution.renewing(RENEWED);

      execution.renewed(RENEWED);

      assertThat(execution.holds(RENEWED)).isTrue();
      assertThat(execution.holds(OWN)).isFalse();
    }
  }
}
