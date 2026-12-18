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

import java.util.Optional;
import java.util.function.UnaryOperator;

/**
 * Where tasks live. Implementations must make {@link #create} visible to the next {@link #get}, and
 * {@link #update} an atomic read-modify-write.
 */
public interface TaskStore {

  /**
   * Stores a new task and returns it.
   *
   * @throws IllegalStateException if a task with that ID already exists
   */
  TaskRecord create(TaskRecord initial);

  /** Returns the task, or empty if there is none. Expiry is the caller's concern. */
  Optional<TaskRecord> get(String taskId);

  /**
   * Atomically replaces the task with the mutation's result and returns that result, or returns
   * empty if there is no such task.
   *
   * <p>The mutation must be pure, because it may be called more than once. It must not mutate the
   * JSON trees of the record it receives, must keep that record's task ID, and must not call back
   * into the store. The returned record is the stored state, so compare content, never identity.
   */
  Optional<TaskRecord> update(String taskId, UnaryOperator<TaskRecord> mutation);
}
