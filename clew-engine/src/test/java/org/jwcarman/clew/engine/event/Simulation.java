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
package org.jwcarman.clew.engine.event;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.Semaphore;
import org.jwcarman.clew.engine.event.EventBuffer.Tailer;

/**
 * A time that passes only while a stream waits, or when a test moves it. What is due runs in order
 * and one at a time, on threads of its own: whoever moves the time waits until such a thread has
 * ended or waits itself. So a watch and a stream take turns, and real time does not matter.
 */
final class Simulation extends Clock implements EventTime {

  static final Instant START = Instant.parse("2026-01-01T00:00:00Z");

  /** The worker whose thread this is. */
  private static final ThreadLocal<Worker> CURRENT = new ThreadLocal<>();

  /** A thread that goes on at a time, or before that once there is a permit. */
  private static final class Worker {

    private final Semaphore turn = new Semaphore(0);
    private final Semaphore paused = new Semaphore(0);
    private final Thread thread;
    private Throwable failure;
    private Duration due;

    /** When it began to wait. */
    private Duration since = Duration.ZERO;

    /** What it waits for; null if only for the time. */
    private Semaphore permits;

    private Worker(Duration due, Runnable work) {
      this.due = due;
      this.thread =
          Thread.ofVirtual()
              .uncaughtExceptionHandler(this::failed)
              .unstarted(() -> {
                CURRENT.set(this);
                work.run();
                paused.release();
              });
    }

    private void failed(Thread ended, Throwable thrown) {
      failure = thrown;
      paused.release();
    }

    /** When it goes on, as things are. */
    private Duration next() {
      return permits != null && permits.availablePermits() > 0 ? since : due;
    }

    /** Lets it go on, and returns when it waits again or has ended. */
    private void goOn() {
      if (thread.getState() == Thread.State.NEW) {
        thread.start();
      } else {
        turn.release();
      }
      paused.acquireUninterruptibly();
      switch (failure) {
        case null -> {
          // It has not failed.
        }
        case Error error -> throw error;
        case RuntimeException exception -> throw exception;
        default -> throw new IllegalStateException(failure);
      }
    }
  }

  private final List<Worker> waiting = new ArrayList<>();
  private Duration elapsed = Duration.ZERO;
  private Duration clockAhead = Duration.ZERO;

  /** Runs {@code work} once this many seconds have passed since the start. */
  void at(double seconds, Runnable work) {
    waiting.add(new Worker(Duration.ofMillis((long) (seconds * 1000)), work));
  }

  Duration elapsed() {
    return elapsed;
  }

  /** Whether no thread waits, for whatever it is. */
  boolean isOver() {
    return waiting.isEmpty();
  }

  /** Lets time pass, and what is due meanwhile happen. */
  void advance(Duration by) {
    Duration until = elapsed.plus(by);
    while (runNext(until)) {
      // Each round lets one thread go on.
    }
  }

  /** Lets time pass with nothing else happening. */
  void block(Duration by) {
    elapsed = elapsed.plus(by);
  }

  /** Sets the time of day forward, as a clock that is corrected does; no time passes. */
  void setClockForward(Duration by) {
    clockAhead = clockAhead.plus(by);
  }

  /** Lets the next thread go on, or moves the time to {@code until} if none is due by then. */
  private boolean runNext(Duration until) {
    Worker next = waiting.stream().min(Comparator.comparing(Worker::next)).orElse(null);
    if (next == null || next.next().compareTo(until) > 0) {
      passUntil(until);
      return false;
    }
    waiting.remove(next);
    passUntil(next.next());
    next.goOn();
    return true;
  }

  /** What has run may have moved the time further. */
  private void passUntil(Duration until) {
    elapsed = elapsed.compareTo(until) > 0 ? elapsed : until;
  }

  /** Runs a test's own work when this much time has passed. */
  void after(Duration delay, Runnable task) {
    after("test", delay, task);
  }

  @Override
  public void after(String thread, Duration delay, Runnable task) {
    waiting.add(new Worker(elapsed.plus(delay), task));
  }

  @Override
  public void sleep(Duration duration) {
    if (duration.isPositive()) {
      pause(elapsed.plus(duration), null);
    }
  }

  @Override
  public boolean tryAcquire(Semaphore permits, Duration atMost) {
    if (permits.tryAcquire()) {
      return true;
    }
    pause(elapsed.plus(atMost), permits);
    return permits.tryAcquire();
  }

  /** Has the calling worker wait. */
  private void pause(Duration due, Semaphore permits) {
    Worker self = CURRENT.get();
    self.due = due;
    self.since = elapsed;
    self.permits = permits;
    waiting.add(self);
    self.paused.release();
    self.turn.acquireUninterruptibly();
  }

  @Override
  public void await(Tailer tailer, Duration atMost) throws InterruptedException {
    Duration until = elapsed.plus(atMost);
    boolean waits = true;
    while (waits) {
      waits = !tailer.await(Duration.ZERO) && runNext(until);
    }
  }

  @Override
  public Instant now() {
    return instant();
  }

  @Override
  public long nanos() {
    return elapsed.toNanos();
  }

  @Override
  public Instant instant() {
    return START.plus(elapsed).plus(clockAhead);
  }

  @Override
  public ZoneId getZone() {
    return ZoneOffset.UTC;
  }

  @Override
  public Clock withZone(ZoneId zone) {
    throw new UnsupportedOperationException("withZone");
  }
}
