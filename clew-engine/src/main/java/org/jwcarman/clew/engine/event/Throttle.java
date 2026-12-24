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

import java.time.Duration;
import java.util.concurrent.Semaphore;

/**
 * Runs a task again and again on one thread of its own: whenever it is asked to, and also when that
 * has not happened for a given time. The starts of the runs are at least another given time apart.
 * Requests that come too soon after a start, or during a run, are answered by one more run
 * together.
 */
final class Throttle implements AutoCloseable {

  private final String thread;
  private final EventTime time;
  private final Duration apart;
  private final Duration idle;
  private final Runnable task;

  /** Has a permit for each request that no run has answered. */
  private final Semaphore requests = new Semaphore(0);

  private volatile boolean closed;

  /** When the last run started; null before the first. Only the thread uses it. */
  private Long started;

  /**
   * Creates a throttle that has no thread yet.
   *
   * @param thread the name of its thread
   * @param time the time to go by, which makes the thread
   * @param apart the least time from the start of one run to that of the next
   * @param idle the longest wait for a request; then the task runs without one
   * @param task may throw, and runs for later requests all the same
   */
  Throttle(String thread, EventTime time, Duration apart, Duration idle, Runnable task) {
    this.thread = thread;
    this.time = time;
    this.apart = apart;
    this.idle = idle;
    this.task = task;
  }

  /** Starts the thread, which runs the task until this is closed; called once. */
  void open() {
    time.after(thread, Duration.ZERO, this::run);
  }

  /** Has the task run soon; callable from any thread, and never waits. */
  void request() {
    requests.release();
  }

  /** Ends the thread, after the run it may be in; it is not interrupted. */
  @Override
  public void close() {
    closed = true;
    requests.release();
  }

  private void run() {
    boolean ended = false;
    try {
      serve();
      ended = true;
    } catch (InterruptedException _) {
      // Nothing interrupts this thread; if something does, it wants it to end.
      Thread.currentThread().interrupt();
      ended = true;
    } finally {
      if (!ended) {
        // The task threw, which ends this thread.
        open();
      }
    }
  }

  private void serve() throws InterruptedException {
    while (true) {
      time.tryAcquire(requests, idle);
      time.sleep(untilNextStart());
      // Before the run: a request that comes during it may be about something it has missed. And
      // before the look at closed: a permit taken here may be the one that tells of it.
      requests.drainPermits();
      if (closed) {
        return;
      }
      started = time.nanos();
      task.run();
    }
  }

  private Duration untilNextStart() {
    return started == null ? Duration.ZERO : apart.minusNanos(time.nanos() - started);
  }
}
