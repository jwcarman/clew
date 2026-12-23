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
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.tool.TakeoverPolicy;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class StoreRetryTest {

  private static final Lease OWN = new Lease("node-a", T0.plus(Duration.ofSeconds(30)), "token");

  private final ManualClock clock = new ManualClock(T0);
  private final TrackedThreads threads = new TrackedThreads();
  private final TaskExecution execution =
      new TaskExecution(
          "task-1",
          T0.plus(Duration.ofHours(1)),
          OWN,
          TakeoverPolicy.RESUME,
          threads,
          running -> {},
          (thread, thrown) -> {});
  private final List<Duration> sleeps = new CopyOnWriteArrayList<>();
  private final AtomicInteger calls = new AtomicInteger();

  @AfterEach
  void clear_interrupt() {
    // A test that interrupts its own thread must not leave the flag for the next one.
    Thread.interrupted();
  }

  private boolean failing() {
    calls.incrementAndGet();
    throw new IllegalStateException("store down " + calls.get());
  }

  @Test
  void a_write_that_applies_is_made_once() {
    StoreRetry retry = new StoreRetry(clock, sleeps::add);

    assertThat(retry.write(execution, () -> calls.incrementAndGet() > 0)).isTrue();
    assertThat(calls).hasValue(1);
    assertThat(sleeps).isEmpty();
  }

  @Test
  void a_refused_write_is_not_retried() {
    StoreRetry retry = new StoreRetry(clock, sleeps::add);

    assertThat(retry.write(execution, () -> calls.incrementAndGet() < 0)).isFalse();
    assertThat(calls).hasValue(1);
    assertThat(sleeps).isEmpty();
  }

  @Test
  void a_write_that_keeps_throwing_is_tried_three_times_and_the_last_failure_escapes() {
    StoreRetry retry = new StoreRetry(clock, sleeps::add);

    assertThatThrownBy(() -> retry.write(execution, this::failing))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("store down 3");
    assertThat(sleeps).containsExactly(Duration.ofMillis(50), Duration.ofMillis(200));
  }

  @Test
  void an_interrupted_pause_gives_up_and_keeps_the_interrupt() {
    StoreRetry retry =
        new StoreRetry(
            clock,
            pause -> {
              throw new InterruptedException("stop");
            });

    assertThatThrownBy(() -> retry.write(execution, this::failing))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("store down 1");
    assertThat(Thread.currentThread().isInterrupted()).isTrue();
  }

  @Test
  void a_stopped_execution_is_not_retried() {
    StoreRetry retry = new StoreRetry(clock, sleeps::add);
    execution.abandon();

    assertThatThrownBy(() -> retry.write(execution, this::failing))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("store down 1");
    assertThat(sleeps).isEmpty();
  }

  @Test
  void a_write_after_the_stop_is_retried_though_the_execution_is_stopped() {
    StoreRetry retry = new StoreRetry(clock, sleeps::add);
    execution.abandon();

    assertThatThrownBy(() -> retry.writeAfterStop(execution, this::failing))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("store down 3");
    assertThat(sleeps).containsExactly(Duration.ofMillis(50), Duration.ofMillis(200));
  }

  @Test
  void a_write_after_the_stop_that_applies_on_a_retry_returns_true() {
    StoreRetry retry = new StoreRetry(clock, sleeps::add);
    execution.abandon();

    assertThat(retry.writeAfterStop(execution, () -> calls.incrementAndGet() > 1 || failing()))
        .isTrue();
    assertThat(sleeps).containsExactly(Duration.ofMillis(50));
  }

  @Test
  void the_lease_bounds_the_retries() {
    StoreRetry retry = new StoreRetry(clock, sleeps::add);
    // The lease has 100 ms left: room for the first pause, not the second.
    clock.advance(Duration.ofSeconds(30).minus(Duration.ofMillis(100)));

    assertThatThrownBy(() -> retry.write(execution, this::failing))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("store down 2");
    assertThat(sleeps).containsExactly(Duration.ofMillis(50));
  }

  @Test
  void a_refused_write_after_stop_reports_the_refusal() {
    StoreRetry retry = new StoreRetry(clock, sleeps::add);

    assertThat(retry.writeAfterStop(execution, () -> calls.incrementAndGet() < 0)).isFalse();
    assertThat(calls).hasValue(1);
  }
}
