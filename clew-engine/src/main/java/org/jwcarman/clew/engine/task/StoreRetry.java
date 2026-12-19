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

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/**
 * Retries an execution's fenced store write whose outcome is unknown because the store threw, while
 * the execution still holds the task.
 *
 * <p>A write is made at most three times, pausing 50 ms, then 200 ms, between attempts. A write the
 * store refused ({@code false}) is not retried: the lease was lost. The retries end early once the
 * execution is stopped (unless the write is the closing runner's own release), once the pause
 * before the next attempt would outlast every lease it may hold, or once its thread is interrupted
 * during a pause; the last failure then escapes.
 */
final class StoreRetry {

  private static final List<Duration> PAUSES =
      List.of(Duration.ofMillis(50), Duration.ofMillis(200));

  /** Pauses the calling thread between attempts. */
  @FunctionalInterface
  interface Sleeper {

    /**
     * Pauses for {@code pause}.
     *
     * @throws InterruptedException if the thread is interrupted while it waits
     */
    void sleep(Duration pause) throws InterruptedException;
  }

  /** Really sleeps. */
  static final Sleeper REAL = Thread::sleep;

  private final Clock clock;
  private final Sleeper sleeper;

  StoreRetry(Clock clock, Sleeper sleeper) {
    this.clock = Objects.requireNonNull(clock, "clock");
    this.sleeper = Objects.requireNonNull(sleeper, "sleeper");
  }

  /**
   * Makes the write, again after each failure while retries are left.
   *
   * @param execution the execution whose leases fence the write
   * @param write the fenced write; whether it applied
   * @return whether the write applied
   * @throws RuntimeException the last failure, if no attempt returned
   */
  boolean write(TaskExecution execution, BooleanSupplier write) {
    return write(execution, write, false);
  }

  /**
   * Makes a write for an execution the closing runner has stopped, such as releasing its lease,
   * again after each failure while retries are left and the leases last.
   *
   * @param execution the stopped execution whose leases fence the write
   * @param write the fenced write; whether it applied
   * @return whether the write applied
   * @throws RuntimeException the last failure, if no attempt returned
   */
  boolean writeAfterStop(TaskExecution execution, BooleanSupplier write) {
    return write(execution, write, true);
  }

  private boolean write(TaskExecution execution, BooleanSupplier write, boolean afterStop) {
    int attempt = 0;
    while (true) {
      try {
        return write.getAsBoolean();
      } catch (RuntimeException e) {
        if (attempt == PAUSES.size() || !pause(execution, PAUSES.get(attempt), afterStop)) {
          throw e;
        }
        attempt++;
      }
    }
  }

  /** Pauses before another attempt; whether one should be made. */
  private boolean pause(TaskExecution execution, Duration pause, boolean afterStop) {
    boolean ended = !afterStop && execution.stopped();
    if (ended || !clock.instant().plus(pause).isBefore(leaseEnd(execution))) {
      return false;
    }
    try {
      sleeper.sleep(pause);
    } catch (InterruptedException _) {
      Thread.currentThread().interrupt();
      return false;
    }
    return afterStop || !execution.stopped();
  }

  /** When the latest lease the execution may hold ends. */
  private static Instant leaseEnd(TaskExecution execution) {
    return execution.leases().stream()
        .map(Lease::expiresAt)
        .max(Comparator.naturalOrder())
        .orElseThrow();
  }
}
