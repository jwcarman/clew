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

import java.util.Objects;
import java.util.concurrent.ThreadFactory;
import java.util.function.Consumer;

/**
 * One task running on this node: its thread, and whether it has been told to stop. A stopped
 * execution settles nothing; another node, or the task's terminal state, has the last word.
 */
final class TaskExecution {

  private final String taskId;
  private final Thread thread;
  private volatile boolean stopped;

  /**
   * Makes the execution's thread, which runs {@code body} once started.
   *
   * @throws IllegalStateException if the factory makes no thread
   */
  TaskExecution(String taskId, ThreadFactory threads, Consumer<TaskExecution> body) {
    this.taskId = Objects.requireNonNull(taskId, "taskId");
    Thread made = threads.newThread(() -> body.accept(this));
    if (made == null) {
      throw new IllegalStateException("The task thread factory made no thread");
    }
    this.thread = made;
  }

  String taskId() {
    return taskId;
  }

  void start() {
    thread.start();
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
