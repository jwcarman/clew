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
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.tool.TakeoverPolicy;
import org.jwcarman.clew.engine.observe.ClewTaskObservationContext.Outcome;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class TaskExecutionTest {

  private static final Instant DEADLINE = T0.plus(Duration.ofHours(1));
  private static final Lease OWN = new Lease("node-a", T0.plus(Duration.ofSeconds(30)), "token");
  private static final Lease RENEWED =
      new Lease("node-a", T0.plus(Duration.ofSeconds(40)), "token");

  private static final Runnable NOT_OWED =
      () -> {
        throw new AssertionError("the renewal was owed");
      };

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

      assertThat(execution.renew(held -> RENEWED, NOT_OWED)).isTrue();

      assertThat(execution.lease()).isEqualTo(RENEWED);
      List<Lease> seen = new ArrayList<>();
      execution.fenced(seen::add);
      assertThat(seen).containsExactly(RENEWED);
    }

    @Test
    void a_renewal_is_made_from_the_lease_held() {
      TaskExecution execution = execution();
      List<Lease> held = new ArrayList<>();

      execution.renew(
          lease -> {
            held.add(lease);
            return RENEWED;
          },
          NOT_OWED);

      assertThat(held).containsExactly(OWN);
    }

    @Test
    void a_renewal_that_finds_no_lease_of_its_own_keeps_the_lease_and_reports_the_loss() {
      TaskExecution execution = execution();

      assertThat(execution.renew(held -> null, NOT_OWED)).isFalse();

      assertThat(execution.lease()).isEqualTo(OWN);
    }

    @Test
    void
        a_renewal_while_a_write_is_in_flight_is_owed_and_made_before_the_write_releases_the_lock() {
      TaskExecution execution = execution();
      AtomicBoolean renewedByHeartbeat = new AtomicBoolean();
      AtomicBoolean held = new AtomicBoolean();
      List<String> events = new CopyOnWriteArrayList<>();

      execution.fenced(lease -> {
        Thread renewer =
            Thread.ofVirtual()
                .start(() ->
                    held.set(
                        execution.renew(
                            next -> {
                              renewedByHeartbeat.set(true);
                              return RENEWED;
                            },
                            () -> events.add("owed renewal"))));
        awaitEnd(renewer);
        events.add("write");
        return true;
      });
      events.add("lock released");

      // The heartbeat did not wait for the write; the write's thread renewed before releasing.
      assertThat(held).isTrue();
      assertThat(renewedByHeartbeat).isFalse();
      assertThat(events).containsExactly("write", "owed renewal", "lock released");
    }

    @Test
    void an_owed_renewal_runs_once_on_the_writes_thread_holding_the_lock() {
      TaskExecution execution = execution();
      List<Thread> payers = new ArrayList<>();
      List<Lease> renewedFrom = new ArrayList<>();
      Thread writer = Thread.currentThread();
      Runnable owed =
          () -> {
            payers.add(Thread.currentThread());
            execution.renew(
                lease -> {
                  renewedFrom.add(lease);
                  return RENEWED;
                },
                () -> {});
          };

      execution.fenced(lease -> {
        Thread renewer = Thread.ofVirtual().start(() -> execution.renew(next -> RENEWED, owed));
        awaitEnd(renewer);
        return true;
      });
      execution.fenced(lease -> true);

      assertThat(payers).containsExactly(writer);
      assertThat(renewedFrom).containsExactly(OWN);
      assertThat(execution.lease()).isEqualTo(RENEWED);
    }

    @Test
    void an_owed_renewal_that_throws_still_releases_the_lock() {
      TaskExecution execution = execution();
      Runnable owed =
          () -> {
            throw new IllegalStateException("store down");
          };

      assertThatThrownBy(() ->
              execution.fenced(lease -> {
                Thread renewer =
                    Thread.ofVirtual().start(() -> execution.renew(next -> RENEWED, owed));
                awaitEnd(renewer);
                return true;
              }))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("store down");

      AtomicBoolean renewed = new AtomicBoolean();
      Thread other =
          Thread.ofVirtual()
              .start(() ->
                  execution.renew(
                      held -> {
                        renewed.set(true);
                        return RENEWED;
                      },
                      NOT_OWED));
      awaitEnd(other);
      assertThat(renewed).isTrue();
    }

    @Test
    void a_renewal_that_throws_keeps_the_lease() {
      TaskExecution execution = execution();
      UnaryOperator<Lease> failing =
          held -> {
            throw new IllegalStateException("store down");
          };

      assertThatThrownBy(() -> execution.renew(failing, NOT_OWED))
          .isInstanceOf(IllegalStateException.class);

      assertThat(execution.lease()).isEqualTo(OWN);
      assertThat(execution.fenced(held -> true)).isTrue();
    }
  }

  @Nested
  class Stopping {

    private final CountDownLatch inside = new CountDownLatch(1);
    private final CountDownLatch goOn = new CountDownLatch(1);
    private final AtomicBoolean cutShort = new AtomicBoolean();
    private final AtomicBoolean interruptedAfterwards = new AtomicBoolean();

    private TaskExecution running(Consumer<TaskExecution> body) {
      return new TaskExecution(
          "task-1", DEADLINE, OWN, TakeoverPolicy.RESUME, threads, body, (thread, thrown) -> {});
    }

    /** Waits where a store would wait for its database; an interrupt cuts it short. */
    private boolean waitInside() {
      inside.countDown();
      try {
        goOn.await();
      } catch (InterruptedException _) {
        cutShort.set(true);
      }
      return true;
    }

    @Test
    void a_stop_during_a_write_interrupts_the_thread_once_the_write_is_done()
        throws InterruptedException {
      TaskExecution execution =
          running(self -> {
            self.fenced(held -> waitInside());
            interruptedAfterwards.set(Thread.interrupted());
          });
      execution.start();
      inside.await();

      execution.stop(Outcome.CANCELLED);
      goOn.countDown();
      threads.joinAll();

      assertThat(cutShort).isFalse();
      assertThat(interruptedAfterwards).isTrue();
    }

    @Test
    void an_interrupt_from_before_a_write_waits_until_the_write_is_done()
        throws InterruptedException {
      goOn.countDown();
      TaskExecution execution =
          running(self -> {
            Thread.currentThread().interrupt();
            self.fenced(held -> waitInside());
            interruptedAfterwards.set(Thread.interrupted());
          });

      execution.start();
      threads.joinAll();

      assertThat(cutShort).isFalse();
      assertThat(interruptedAfterwards).isTrue();
    }

    @Test
    void a_write_that_throws_still_passes_the_interrupt_on() throws InterruptedException {
      TaskExecution execution =
          running(self -> {
            try {
              self.fenced(held -> {
                waitInside();
                throw new IllegalStateException("the store is down");
              });
            } catch (IllegalStateException _) {
              interruptedAfterwards.set(Thread.interrupted());
            }
          });
      execution.start();
      inside.await();

      execution.stop(Outcome.CANCELLED);
      goOn.countDown();
      threads.joinAll();

      assertThat(cutShort).isFalse();
      assertThat(interruptedAfterwards).isTrue();
    }

    @Test
    void a_stop_between_writes_interrupts_the_thread_at_once() throws InterruptedException {
      TaskExecution execution =
          running(self -> {
            self.fenced(held -> true);
            waitInside();
          });
      execution.start();
      inside.await();

      execution.stop(Outcome.CANCELLED);
      threads.joinAll();

      assertThat(cutShort).isTrue();
    }

    @Test
    void a_stop_during_another_threads_write_interrupts_the_thread_at_once()
        throws InterruptedException {
      TaskExecution execution = running(self -> waitInside());
      execution.start();
      inside.await();

      execution.fenced(held -> {
        execution.stop(Outcome.HANDED_OFF);
        return true;
      });
      threads.joinAll();

      assertThat(cutShort).isTrue();
      assertThat(Thread.currentThread().isInterrupted()).isFalse();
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
