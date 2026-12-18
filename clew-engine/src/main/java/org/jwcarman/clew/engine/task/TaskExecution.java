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

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * One task running on this node: its thread, the lease it runs under, and whether it has been told
 * to stop. A stopped execution settles nothing; another node, or the task's terminal state, has the
 * last word.
 *
 * <p>The lease fences the execution's writes: a write applies only while the stored lease is this
 * execution's own. While the heartbeat renews it, the renewed lease is accepted as well, and a
 * write refused under the leases it read reads them again, so a write racing the renewal is not
 * refused.
 */
final class TaskExecution {

  private final String taskId;
  private final Instant deadline;
  private final Thread thread;
  private final AtomicReference<Lease> lease;
  private final AtomicReference<Lease> renewing = new AtomicReference<>();
  private final AtomicReference<Instant> lastStatus = new AtomicReference<>();
  private volatile boolean stopped;

  /**
   * Makes the execution's thread, which runs {@code body} once started.
   *
   * @param taskId the task
   * @param deadline when the task's ttl runs out
   * @param lease the lease the execution starts under
   * @param threads makes the thread
   * @param body what the thread runs
   * @param uncaught receives what escapes the thread
   * @throws IllegalStateException if the factory makes no thread
   */
  TaskExecution(
      String taskId,
      Instant deadline,
      Lease lease,
      ThreadFactory threads,
      Consumer<TaskExecution> body,
      Thread.UncaughtExceptionHandler uncaught) {
    this.taskId = Objects.requireNonNull(taskId, "taskId");
    this.deadline = Objects.requireNonNull(deadline, "deadline");
    this.lease = new AtomicReference<>(Objects.requireNonNull(lease, "lease"));
    Thread made = threads.newThread(() -> body.accept(this));
    if (made == null) {
      throw new IllegalStateException("The task thread factory made no thread");
    }
    made.setUncaughtExceptionHandler(uncaught);
    this.thread = made;
  }

  String taskId() {
    return taskId;
  }

  void start() {
    thread.start();
  }

  /** The lease the execution runs under, not counting one it is being renewed to. */
  Lease lease() {
    return lease.get();
  }

  /** Whether the task's ttl has run out at {@code now}. */
  boolean expired(Instant now) {
    return !now.isBefore(deadline);
  }

  /**
   * The leases this execution's writes may be fenced by: its own, then the one it is being renewed
   * to, if a renewal is under way. A write is tried under each in turn.
   */
  List<Lease> leases() {
    // The order is load-bearing: renewed() writes lease before it clears renewing, so reading
    // renewing first means a reader that finds it cleared reads the new lease after it. Reading
    // lease first could see the old lease, then a cleared renewing, and refuse a valid write.
    Lease next = renewing.get();
    Lease current = lease.get();
    return next == null || next.equals(current) ? List.of(current) : List.of(current, next);
  }

  /** Accepts {@code next} as well, from just before the store is asked to renew to it. */
  void renewing(Lease next) {
    renewing.set(next);
  }

  /** The store renewed the lease to {@code next}. */
  void renewed(Lease next) {
    lease.set(next);
    renewing.set(null);
  }

  /**
   * Whether a status reported at {@code now} is due: the first is, and after it one at least {@code
   * interval} after the last one written.
   */
  boolean statusDue(Instant now, Duration interval) {
    Instant last = lastStatus.get();
    return last == null || !now.isBefore(last.plus(interval));
  }

  /** A status reported at {@code now} was written. */
  void statusWritten(Instant now) {
    lastStatus.accumulateAndGet(
        now, (last, next) -> last == null || next.isAfter(last) ? next : last);
  }

  /** Whether the execution was told to stop: cancelled, its lease lost, or the node closing. */
  boolean stopped() {
    return stopped;
  }

  /** Tells the execution to stop and interrupts its thread. */
  void stop() {
    stopped = true;
    thread.interrupt();
  }

  /** Marks the execution stopped without interrupting it: it is on its own thread. */
  void abandon() {
    stopped = true;
  }
}
