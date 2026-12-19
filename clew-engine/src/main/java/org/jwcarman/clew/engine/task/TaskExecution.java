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
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.jwcarman.clew.api.TakeoverPolicy;
import org.jwcarman.clew.engine.observe.ClewTaskObservationContext.Outcome;

/**
 * One task running on this node: its thread, the lease it runs under, and whether it has been told
 * to stop. A stopped execution settles nothing; another node, or the task's terminal state, has the
 * last word.
 *
 * <p>The lease fences the execution's writes: a write applies only while the stored lease is this
 * execution's own. While the heartbeat renews it, the renewed lease is accepted as well, and a
 * write refused under the leases it read reads them again, so a write racing the renewal is not
 * refused. A renewal whose outcome is unknown, because the store threw, may have applied: its lease
 * stays accepted, alongside any later one, until a renewal is confirmed or it has expired and a
 * newer one has been minted. Every lease accepted is one this execution made.
 */
final class TaskExecution {

  private final String taskId;
  private final Instant deadline;
  private final Thread thread;
  private final AtomicReference<Lease> lease;
  private final TakeoverPolicy onTakeover;
  private final AtomicReference<List<Lease>> pending = new AtomicReference<>(List.of());
  private final AtomicReference<Instant> lastStatus = new AtomicReference<>();
  private final AtomicReference<Instant> lastStatusFailureLogged = new AtomicReference<>();
  private final AtomicReference<Outcome> stopReason = new AtomicReference<>();
  private volatile boolean stopped;

  /**
   * Makes the execution's thread, which runs {@code body} once started.
   *
   * @param taskId the task
   * @param deadline when the task's ttl runs out
   * @param lease the lease the execution starts under
   * @param onTakeover the task's takeover policy
   * @param threads makes the thread
   * @param body what the thread runs
   * @param uncaught receives what escapes the thread
   * @throws IllegalStateException if the factory makes no thread
   */
  TaskExecution(
      String taskId,
      Instant deadline,
      Lease lease,
      TakeoverPolicy onTakeover,
      ThreadFactory threads,
      Consumer<TaskExecution> body,
      Thread.UncaughtExceptionHandler uncaught) {
    this.taskId = Objects.requireNonNull(taskId, "taskId");
    this.deadline = Objects.requireNonNull(deadline, "deadline");
    this.lease = new AtomicReference<>(Objects.requireNonNull(lease, "lease"));
    this.onTakeover = Objects.requireNonNull(onTakeover, "onTakeover");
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

  /** The task's takeover policy. */
  TakeoverPolicy onTakeover() {
    return onTakeover;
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
   * The leases this execution's writes may be fenced by: its own, then each one a renewal not yet
   * confirmed may have stored, newest first. A write is tried under each in turn.
   */
  List<Lease> leases() {
    // The order is load-bearing: renewed() writes lease before it clears pending, so reading
    // pending first means a reader that finds it cleared reads the new lease after it. Reading
    // lease first could see the old lease, then a cleared pending, and refuse a valid write.
    List<Lease> unconfirmed = pending.get();
    Lease current = lease.get();
    List<Lease> all = new ArrayList<>(unconfirmed.size() + 1);
    all.add(current);
    for (Lease next : unconfirmed.reversed()) {
      if (!all.contains(next)) {
        all.add(next);
      }
    }
    return List.copyOf(all);
  }

  /**
   * Accepts {@code next} as well, from just before the store is asked to renew to it until a
   * renewal is confirmed.
   *
   * <p>Unconfirmed leases that have expired at {@code now} are dropped, except the newest: a lease
   * that has expired may be taken over by any node, so writing under it again could only fail or be
   * lost, and the worst a dropped one causes is a conservative stop. So while renewals keep
   * failing, at most one lease per heartbeat within a lease duration is kept, plus the newest.
   */
  void renewing(Lease next, Instant now) {
    Objects.requireNonNull(next, "next");
    Objects.requireNonNull(now, "now");
    pending.updateAndGet(leases -> {
      List<Lease> kept = new ArrayList<>(leases.size() + 1);
      int newest = leases.size() - 1;
      for (int i = 0; i < leases.size(); i++) {
        Lease unconfirmed = leases.get(i);
        if (i == newest || unconfirmed.expiresAt().isAfter(now)) {
          kept.add(unconfirmed);
        }
      }
      kept.add(next);
      return List.copyOf(kept);
    });
  }

  /** How many renewals are unconfirmed. */
  int pendingLeases() {
    return pending.get().size();
  }

  /** The store renewed the lease to {@code next}: no earlier renewal can be stored any more. */
  void renewed(Lease next) {
    lease.set(next);
    pending.set(List.of());
  }

  /**
   * Whether a status reported at {@code now} is due: the first is, and after it one at least {@code
   * interval} after the last one written.
   */
  boolean statusDue(Instant now, Duration interval) {
    Instant last = lastStatus.get();
    return last == null || !now.isBefore(last.plus(interval));
  }

  /** How a failed status write is logged. */
  enum StatusFailure {
    /** The first failure since a status was last written: logged in full. */
    FIRST,
    /** A failure at least the quiet period after the last one logged: logged briefly. */
    REPEAT,
    /** A failure within the quiet period of the last one logged: not logged. */
    QUIET
  }

  /**
   * A status write failed at {@code now}: how to log it, so that an outage logs its first failure
   * and then at most one per {@code quiet}.
   */
  StatusFailure statusFailed(Instant now, Duration quiet) {
    while (true) {
      Instant last = lastStatusFailureLogged.get();
      if (last != null && now.isBefore(last.plus(quiet))) {
        return StatusFailure.QUIET;
      }
      if (lastStatusFailureLogged.compareAndSet(last, now)) {
        return last == null ? StatusFailure.FIRST : StatusFailure.REPEAT;
      }
    }
  }

  /** A status reported at {@code now} was written; the next failure is a first one again. */
  void statusWritten(Instant now) {
    lastStatusFailureLogged.set(null);
    lastStatus.accumulateAndGet(
        now, (last, next) -> last == null || next.isAfter(last) ? next : last);
  }

  /** Whether the execution was told to stop: cancelled, its lease lost, or the node closing. */
  boolean stopped() {
    return stopped;
  }

  /**
   * Why the execution stopped, as its round's outcome; null while it has not. The first reason
   * given wins.
   */
  Outcome stopReason() {
    return stopReason.get();
  }

  /**
   * Tells the execution to stop, because it no longer holds the task, and interrupts its thread.
   */
  void stop() {
    stop(Outcome.LEASE_LOST);
  }

  /** Tells the execution to stop for {@code reason} and interrupts its thread. */
  void stop(Outcome reason) {
    stopReason.compareAndSet(null, reason);
    stopped = true;
    thread.interrupt();
  }

  /** Marks the execution stopped without interrupting it: it is on its own thread. */
  void abandon() {
    stopReason.compareAndSet(null, Outcome.LEASE_LOST);
    stopped = true;
  }
}
