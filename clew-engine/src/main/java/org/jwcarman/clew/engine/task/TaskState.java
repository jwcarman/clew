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

/**
 * The lifecycle state of a task.
 *
 * <p>Task stores persist each state by its {@link #name()}, so the names are frozen: a constant is
 * never renamed or removed, or tasks already stored could not be read back.
 */
public enum TaskState {
  /** The task is running, or waiting to be taken over. */
  WORKING("working", false),
  /** The task is waiting for the client to answer a request. */
  INPUT_REQUIRED("input_required", false),
  /** The task finished and holds a tool result. */
  COMPLETED("completed", true),
  /** The task finished and holds a JSON-RPC error. */
  FAILED("failed", true),
  /** The task was cancelled. */
  CANCELLED("cancelled", true);

  private final String wireName;
  private final boolean terminal;

  TaskState(String wireName, boolean terminal) {
    this.wireName = wireName;
    this.terminal = terminal;
  }

  /** Returns true if no further transition is possible from this state. */
  public boolean terminal() {
    return terminal;
  }

  /** Returns the name this state has on the wire. */
  public String wireName() {
    return wireName;
  }
}
