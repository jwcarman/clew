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

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;

/**
 * A {@link TaskStore} in this JVM's memory. Expired records are swept out during {@link #create},
 * at most once a minute.
 */
public final class InMemoryTaskStore implements TaskStore {

  private static final Duration SWEEP_INTERVAL = Duration.ofMinutes(1);

  private final ConcurrentHashMap<String, TaskRecord> tasks = new ConcurrentHashMap<>();
  private final Clock clock;
  private final AtomicReference<Instant> lastSweep;

  /** Creates an empty store that reads time from the given clock. */
  public InMemoryTaskStore(Clock clock) {
    this.clock = Objects.requireNonNull(clock, "clock");
    this.lastSweep = new AtomicReference<>(clock.instant());
  }

  @Override
  public TaskRecord create(TaskRecord initial) {
    sweepIfDue();
    if (tasks.putIfAbsent(initial.taskId(), initial) != null) {
      throw new IllegalStateException("Task already exists: " + initial.taskId());
    }
    return initial;
  }

  @Override
  public Optional<TaskRecord> get(String taskId) {
    Objects.requireNonNull(taskId, "taskId");
    return Optional.ofNullable(tasks.get(taskId));
  }

  @Override
  public Optional<TaskRecord> update(String taskId, UnaryOperator<TaskRecord> mutation) {
    Objects.requireNonNull(taskId, "taskId");
    Objects.requireNonNull(mutation, "mutation");
    return Optional.ofNullable(
        tasks.computeIfPresent(
            taskId,
            (id, current) -> Objects.requireNonNull(mutation.apply(current), "mutation result")));
  }

  private void sweepIfDue() {
    Instant now = clock.instant();
    Instant last = lastSweep.get();
    if (now.isBefore(last.plus(SWEEP_INTERVAL)) || !lastSweep.compareAndSet(last, now)) {
      return;
    }
    tasks.values().removeIf(record -> record.expired(now));
  }
}
