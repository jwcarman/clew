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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

/** Runs tasks later, each on a thread of its own. Tests move its time by hand. */
@FunctionalInterface
interface EventTimer {

  /** Runs a task once, when this much time has passed; at once for a delay of zero. */
  void after(Duration delay, Runnable task);

  /**
   * Returns a timer that runs each task on a new virtual thread, which has the context class loader
   * of the thread that calls this. A task's own would be the system's, which cannot see the
   * application's classes in an executable jar, and a store may load some by name.
   */
  static EventTimer onVirtualThreads() {
    ClassLoader application = Thread.currentThread().getContextClassLoader();
    Executor threads =
        task -> {
          Thread thread = Thread.ofVirtual().name("clew-event-watch").unstarted(task);
          thread.setContextClassLoader(application);
          thread.start();
        };
    return (delay, task) ->
        CompletableFuture.delayedExecutor(delay.toNanos(), TimeUnit.NANOSECONDS, threads)
            .execute(task);
  }
}
