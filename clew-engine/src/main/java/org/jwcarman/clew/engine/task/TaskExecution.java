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
import java.util.Objects;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import org.jwcarman.clew.api.tool.TakeoverPolicy;
import org.jwcarman.clew.engine.observe.ClewTaskObservationContext.Outcome;

/**
 * One task running on this node: its thread, the lease it runs under, and whether it has been told
 * to stop. A stopped execution settles nothing; another node, or the task's terminal state, has the
 * last word.
 *
 * <p>The lease fences the execution's writes: a write applies only while the stored lease is this
 * execution's own. The execution holds exactly one lease, and a lock serializes its renewal against
 * the execution's fenced writes, so a write is never made under a lease a renewal is replacing. A
 * renewal does not wait for an execution whose write is in flight: it is owed instead, and the
 * write's thread makes it before it releases the lock.
 *
 * <p>An interrupt waits for a write in the same way. A stop interrupts the thread to end the work,
 * but not a store call: an interrupt while a virtual thread waits on a socket closes the socket,
 * which would cost the store its connection.
 */
final class TaskExecution {

  private final String taskId;
  private final Instant deadline;
  private final Thread thread;
  private final TakeoverPolicy onTakeover;
  private final ReentrantLock lock = new ReentrantLock();
  private final AtomicReference<Instant> lastStatus = new AtomicReference<>();
  private final AtomicReference<Outcome> stopReason = new AtomicReference<>();
  private final AtomicReference<Runnable> owedRenewal = new AtomicReference<>();
  // Replaced only holding the lock; read without it.
  private final AtomicReference<Lease> lease = new AtomicReference<>();
  private volatile boolean stopped;

  private final ReentrantLock interruptLock = new ReentrantLock();
  // Both are read and written only holding interruptLock.
  private boolean writing;
  private boolean interruptOwed;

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
    this.lease.set(Objects.requireNonNull(lease, "lease"));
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

  /** The lease the execution runs under. */
  Lease lease() {
    return lease.get();
  }

  /** Whether the task's ttl has run out at {@code now}. */
  boolean expired(Instant now) {
    return !now.isBefore(deadline);
  }

  /**
   * Makes a write fenced by the lease, holding the lock, so no renewal replaces the lease while the
   * write is made. A renewal owed while the lock was held is made before the lock is released. On
   * the execution's own thread, an interrupt is held back until all of that is done.
   *
   * @param write the store write, given the lease; whether it applied
   * @return whether the write applied
   */
  boolean fenced(Predicate<Lease> write) {
    if (Thread.currentThread() != thread) {
      return holdingLock(write);
    }
    holdInterrupts();
    try {
      return holdingLock(write);
    } finally {
      passInterruptOn();
    }
  }

  private boolean holdingLock(Predicate<Lease> write) {
    lock.lock();
    try {
      return write.test(lease.get());
    } finally {
      try {
        Runnable owed = owedRenewal.getAndSet(null);
        if (owed != null) {
          owed.run();
        }
      } finally {
        lock.unlock();
      }
    }
  }

  /**
   * Renews the lease, holding the lock, so no fenced write is made while the lease is replaced. The
   * heartbeat does not wait on one execution's store call to renew the others: when a write holds
   * the lock, the renewal is owed instead, and {@code owed} runs on the write's thread before it
   * releases the lock, as a write that holds the lock on every heartbeat would otherwise never be
   * renewed. A renewal owed when the write had already checked for one is made by the next write or
   * the next heartbeat.
   *
   * @param renewal the store call, given the lease held; the lease the store now holds for this
   *     execution, or null if it holds none of this execution's; what it throws leaves the lease as
   *     it was
   * @param owed what renews the lease when a write holds the lock; it runs holding the lock, so it
   *     may call this method again, and what it throws reaches the write's caller
   * @return whether the execution still holds the task, as far as it knows: true, too, when the
   *     renewal was owed
   */
  boolean renew(UnaryOperator<Lease> renewal, Runnable owed) {
    if (!lock.tryLock()) {
      owedRenewal.set(owed);
      return true;
    }
    try {
      owedRenewal.set(null);
      Lease stored = renewal.apply(lease.get());
      if (stored == null) {
        return false;
      }
      lease.set(stored);
      return true;
    } finally {
      lock.unlock();
    }
  }

  /**
   * Whether a status reported at {@code now} is due: the first is, and after it one at least {@code
   * interval} after the last one attempted.
   */
  boolean statusDue(Instant now, Duration interval) {
    Instant last = lastStatus.get();
    return last == null || !now.isBefore(last.plus(interval));
  }

  /**
   * A status reported at {@code now} was attempted, whether it was written or failed; the next is
   * due an interval after it.
   */
  void statusAttempted(Instant now) {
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

  /**
   * Tells the execution to stop for {@code reason} and interrupts its thread, once a write the
   * thread is making is done.
   */
  void stop(Outcome reason) {
    stopReason.compareAndSet(null, reason);
    stopped = true;
    interruptLock.lock();
    try {
      if (writing) {
        interruptOwed = true;
      } else {
        thread.interrupt();
      }
    } finally {
      interruptLock.unlock();
    }
  }

  /** Holds interrupts back from this thread, one it already has included. */
  private void holdInterrupts() {
    interruptLock.lock();
    try {
      writing = true;
      interruptOwed = Thread.interrupted();
    } finally {
      interruptLock.unlock();
    }
  }

  /** Lets interrupts through again, and gives this thread the one held back, if any. */
  private void passInterruptOn() {
    interruptLock.lock();
    try {
      writing = false;
      if (interruptOwed) {
        thread.interrupt();
      }
    } finally {
      interruptLock.unlock();
    }
  }

  /** Marks the execution stopped without interrupting it: it is on its own thread. */
  void abandon() {
    stopReason.compareAndSet(null, Outcome.LEASE_LOST);
    stopped = true;
  }
}
