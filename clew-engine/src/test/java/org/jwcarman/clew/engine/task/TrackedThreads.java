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
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadFactory;

/** A virtual-thread factory that remembers its threads, so a test can wait for them to end. */
final class TrackedThreads implements ThreadFactory {

  private static final Duration JOIN_LIMIT = Duration.ofSeconds(10);

  private final ThreadFactory virtual = Thread.ofVirtual().name("task-test-", 0).factory();
  private final List<Thread> threads = new CopyOnWriteArrayList<>();

  @Override
  public Thread newThread(Runnable task) {
    Thread thread = virtual.newThread(task);
    threads.add(thread);
    return thread;
  }

  /** The threads made so far. */
  List<Thread> threads() {
    return List.copyOf(threads);
  }

  /**
   * Waits for every thread made so far to end; fails if one is still running after the limit. A
   * thread that was made but never started (a refused start) has nothing to wait for.
   */
  void joinAll() throws InterruptedException {
    for (Thread thread : threads) {
      if (thread.getState() == Thread.State.NEW) {
        continue;
      }
      if (!thread.join(JOIN_LIMIT)) {
        throw new AssertionError(thread.getName() + " is still running");
      }
    }
  }
}
