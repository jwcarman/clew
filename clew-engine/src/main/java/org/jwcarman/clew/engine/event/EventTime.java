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
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.jwcarman.clew.engine.event.EventBuffer.Tailer;

/** The time as push delivery sees it. Tests move it by hand. */
interface EventTime {

  /** Returns the time of day. */
  Instant now();

  /** Returns a time in nanoseconds that only its differences give a meaning. */
  long nanos();

  /** Waits until the tailer is woken, or for {@code atMost}. */
  void await(Tailer tailer, Duration atMost) throws InterruptedException;

  /**
   * Waits until there is a permit, and takes it, or for {@code atMost}.
   *
   * @return whether it took one
   */
  boolean tryAcquire(Semaphore permits, Duration atMost) throws InterruptedException;

  /** Waits this long, or not at all if it is not positive. */
  void sleep(Duration duration) throws InterruptedException;

  /**
   * Runs a task once, on a thread of its own, when this much time has passed; at once for a delay
   * of zero.
   *
   * @param thread the thread's name
   */
  void after(String thread, Duration delay, Runnable task);

  /**
   * Returns the real time, with the time of day from {@code clock}. It runs each task on a new
   * virtual thread, which also waits for its time: a shared timer thread would keep the class
   * loader of the request that happened to start it, which Tomcat warns of when the application
   * stops. The virtual thread has the context class loader of the thread that calls this. Its own
   * would be the system's, which cannot see the application's classes in an executable jar, and a
   * store may load some by name.
   */
  static EventTime of(Clock clock) {
    ClassLoader application = Thread.currentThread().getContextClassLoader();
    return new EventTime() {
      @Override
      public Instant now() {
        return clock.instant();
      }

      @Override
      public long nanos() {
        return System.nanoTime();
      }

      @Override
      public void await(Tailer tailer, Duration atMost) throws InterruptedException {
        tailer.await(atMost);
      }

      @Override
      public boolean tryAcquire(Semaphore permits, Duration atMost) throws InterruptedException {
        return permits.tryAcquire(atMost.toNanos(), TimeUnit.NANOSECONDS);
      }

      @Override
      public void sleep(Duration duration) throws InterruptedException {
        Thread.sleep(duration);
      }

      @Override
      public void after(String name, Duration delay, Runnable task) {
        Thread thread = Thread.ofVirtual().name(name).unstarted(() -> runAfter(delay, task));
        thread.setContextClassLoader(application);
        thread.start();
      }
    };
  }

  private static void runAfter(Duration delay, Runnable task) {
    try {
      Thread.sleep(delay);
    } catch (InterruptedException _) {
      // Nothing interrupts this thread; if something does, it wants it to end.
      Thread.currentThread().interrupt();
      return;
    }
    task.run();
  }
}
