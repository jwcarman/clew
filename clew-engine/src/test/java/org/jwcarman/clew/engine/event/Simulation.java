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
import org.jwcarman.clew.engine.event.EventTail.Listener;

/**
 * A time that passes only while a stream waits, or when a test moves it. What is due runs on the
 * test's thread, in order, so that a watch and a stream take turns.
 */
final class Simulation extends Clock implements EventTimer, StreamTime {

  static final Instant START = Instant.parse("2026-01-01T00:00:00Z");

  private record Task(Duration due, Runnable work) {}

  private final List<Task> tasks = new ArrayList<>();
  private Duration elapsed = Duration.ZERO;
  private Duration clockAhead = Duration.ZERO;

  /** Runs {@code work} once this many seconds have passed since the start. */
  void at(double seconds, Runnable work) {
    tasks.add(new Task(Duration.ofMillis((long) (seconds * 1000)), work));
  }

  Duration elapsed() {
    return elapsed;
  }

  /** Lets time pass, and what is due meanwhile happen. */
  void advance(Duration by) {
    Duration until = elapsed.plus(by);
    while (runNext(until)) {
      // Each round runs one task.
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

  /** Runs the next task, or moves the time to {@code until} if none is due by then. */
  private boolean runNext(Duration until) {
    Task next = tasks.stream().min(Comparator.comparing(Task::due)).orElse(null);
    if (next == null || next.due().compareTo(until) > 0) {
      elapsed = until;
      return false;
    }
    tasks.remove(next);
    elapsed = elapsed.compareTo(next.due()) > 0 ? elapsed : next.due();
    next.work().run();
    return true;
  }

  @Override
  public void after(Duration delay, Runnable task) {
    tasks.add(new Task(elapsed.plus(delay), task));
  }

  @Override
  public void await(Listener listener, Duration atMost) throws InterruptedException {
    Duration until = elapsed.plus(atMost);
    boolean waiting = true;
    while (waiting) {
      waiting = !listener.await(Duration.ZERO) && runNext(until);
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
