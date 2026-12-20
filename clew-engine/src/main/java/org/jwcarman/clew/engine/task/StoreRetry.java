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
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Retries an execution's fenced store write whose outcome is unknown because the store threw, while
 * the execution still holds the task; and, in {@link #recover}, the one place the runner catches a
 * store failure.
 *
 * <p>A write is made at most three times, pausing 50 ms, then 200 ms, between attempts. A write the
 * store refused ({@code false}) is not retried: the lease was lost. The retries end early once the
 * execution is stopped (unless the write is the closing runner's own release), once the pause
 * before the next attempt would outlast the lease it holds, or once its thread is interrupted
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
   * Makes {@code call}; if it throws, returns what {@code onFailure} makes of the failure. The task
   * store is a plug-in, so the runner catches its failures here, and only where it acts on one:
   * retrying, failing or stopping, or reading back an outcome the failure left unknown.
   *
   * @param call the store call, or the step that makes it
   * @param onFailure what the caller does about a failure; it may rethrow
   * @return the call's result, or the failure's
   */
  static <T> T recover(Supplier<T> call, Function<RuntimeException, T> onFailure) {
    try {
      return call.get();
    } catch (RuntimeException e) {
      return onFailure.apply(e);
    }
  }

  /**
   * Makes the write, again after each failure while retries are left.
   *
   * @param execution the execution whose lease fences the write
   * @param write the fenced write; whether it applied
   * @return whether the write applied
   * @throws RuntimeException the last failure, if no attempt returned
   */
  boolean write(TaskExecution execution, BooleanSupplier write) {
    return write(execution, write, false);
  }

  /**
   * Makes a write for an execution the closing runner has stopped, such as releasing its lease,
   * again after each failure while retries are left and the lease lasts.
   *
   * @param execution the stopped execution whose lease fences the write
   * @param write the fenced write; whether it applied
   * @return whether the write applied
   * @throws RuntimeException the last failure, if no attempt returned
   */
  boolean writeAfterStop(TaskExecution execution, BooleanSupplier write) {
    return write(execution, write, true);
  }

  private boolean write(TaskExecution execution, BooleanSupplier write, boolean afterStop) {
    for (int attempt = 0; ; attempt++) {
      int made = attempt;
      Optional<Boolean> applied =
          recover(
              () -> Optional.of(write.getAsBoolean()),
              e -> {
                if (made == PAUSES.size() || !pause(execution, PAUSES.get(made), afterStop)) {
                  throw e;
                }
                return Optional.empty();
              });
      if (applied.isPresent()) {
        return applied.get();
      }
    }
  }

  /** Pauses before another attempt; whether one should be made. */
  private boolean pause(TaskExecution execution, Duration pause, boolean afterStop) {
    boolean ended = !afterStop && execution.stopped();
    if (ended || !clock.instant().plus(pause).isBefore(execution.lease().expiresAt())) {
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
}
