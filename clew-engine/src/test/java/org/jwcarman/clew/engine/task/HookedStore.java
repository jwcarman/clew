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
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/** An in-memory store that runs a test's hook on each update's thread before the update. */
final class HookedStore implements TaskStore {

  private final InMemoryTaskStore delegate;
  private volatile Consumer<String> beforeUpdate = taskId -> {};
  private volatile boolean ignoreMutations;

  HookedStore(InMemoryTaskStore delegate) {
    this.delegate = delegate;
  }

  /** Runs {@code hook} before every later update, with the task ID. */
  void beforeUpdate(Consumer<String> hook) {
    this.beforeUpdate = hook;
  }

  /** From now on, updates leave the record as it is, as a store that lost the write would. */
  void ignoreMutations(boolean ignore) {
    this.ignoreMutations = ignore;
  }

  @Override
  public TaskRecord create(TaskRecord initial) {
    return delegate.create(initial);
  }

  @Override
  public Optional<TaskRecord> get(String taskId) {
    return delegate.get(taskId);
  }

  @Override
  public Optional<TaskRecord> update(String taskId, UnaryOperator<TaskRecord> mutation) {
    beforeUpdate.accept(taskId);
    if (ignoreMutations) {
      return delegate.get(taskId);
    }
    return delegate.update(taskId, mutation);
  }
}
