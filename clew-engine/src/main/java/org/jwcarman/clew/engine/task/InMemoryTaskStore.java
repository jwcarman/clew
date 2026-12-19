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
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;

/**
 * A {@link TaskStore} in this JVM's memory. A task whose ttl is up by the store's clock reads as
 * absent; expired records are swept out during {@link #create}, at most once a minute.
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
      throw new IllegalStateException("Task already exists: " + TaskIds.shortId(initial.taskId()));
    }
    return initial;
  }

  @Override
  public Optional<TaskRecord> get(String taskId) {
    Objects.requireNonNull(taskId, "taskId");
    Instant now = clock.instant();
    return Optional.ofNullable(tasks.get(taskId)).filter(task -> !task.expired(now));
  }

  @Override
  public Optional<TaskRecord> claim(String taskId, Lease lease, Instant now) {
    Objects.requireNonNull(lease, "lease");
    Objects.requireNonNull(now, "now");
    return apply(taskId, current -> abandoned(current, now), current -> current.claim(lease, now));
  }

  @Override
  public Optional<TaskRecord> failAbandoned(String taskId, JsonNode error, Instant now) {
    Objects.requireNonNull(error, "error");
    Objects.requireNonNull(now, "now");
    return apply(
        taskId,
        current -> lost(current, now),
        current -> current.settle(TaskState.FAILED, error, now));
  }

  @Override
  public boolean renewLease(String taskId, Lease held, Lease next) {
    Objects.requireNonNull(next, "next");
    return fenced(taskId, held, current -> current.withLease(next));
  }

  @Override
  public boolean releaseLease(String taskId, Lease held, Instant now) {
    Objects.requireNonNull(now, "now");
    return fenced(
        taskId,
        held,
        current -> current.withLease(Lease.builder().owner(held.owner()).expiresAt(now).build()));
  }

  @Override
  public boolean recordJournal(String taskId, Lease held, ArrayNode journal) {
    Objects.requireNonNull(journal, "journal");
    return fenced(taskId, held, current -> current.withJournal(journal));
  }

  @Override
  public boolean reportStatus(String taskId, Lease held, String message, Instant now) {
    TaskPhase reported =
        TaskPhase.builder()
            .state(TaskState.WORKING)
            .statusMessage(message)
            .lastUpdatedAt(now)
            .build();
    return fenced(taskId, held, current -> current.withPhase(reported));
  }

  @Override
  public boolean settle(String taskId, Lease held, TaskState state, JsonNode outcome, Instant now) {
    Objects.requireNonNull(state, "state");
    if (state != TaskState.COMPLETED && state != TaskState.FAILED) {
      throw new IllegalArgumentException("Cannot settle as " + state.wireName());
    }
    Objects.requireNonNull(outcome, "outcome");
    Objects.requireNonNull(now, "now");
    return fenced(taskId, held, current -> current.settle(state, outcome, now));
  }

  @Override
  public boolean awaitInput(
      String taskId,
      Lease held,
      String key,
      JsonNode pendingRequest,
      ArrayNode journal,
      Instant now) {
    Objects.requireNonNull(key, "key");
    Objects.requireNonNull(pendingRequest, "pendingRequest");
    Objects.requireNonNull(journal, "journal");
    Objects.requireNonNull(now, "now");
    return fenced(taskId, held, current -> current.awaitInput(key, pendingRequest, journal, now));
  }

  @Override
  public Optional<TaskRecord> resume(
      String taskId, String owner, JsonNode inputResponses, Lease lease, Instant now) {
    Objects.requireNonNull(inputResponses, "inputResponses");
    Objects.requireNonNull(now, "now");
    return apply(
        taskId,
        current ->
            current.phase().state() == TaskState.INPUT_REQUIRED
                && current.input() != null
                && owns(current, owner)
                && !current.expired(now)
                && inputResponses.has(current.input().pendingKey()),
        current -> current.resume(inputResponses, lease, now));
  }

  @Override
  public boolean cancel(String taskId, String owner, Instant now) {
    Objects.requireNonNull(now, "now");
    return apply(
            taskId,
            current ->
                !current.phase().state().terminal()
                    && owns(current, owner)
                    && !current.expired(now),
            current -> current.cancel(now))
        .isPresent();
  }

  /**
   * {@inheritDoc}
   *
   * <p>One scan over every stored task, counting both at once.
   */
  @Override
  public ActiveCounts countActive(String owner, Instant now) {
    Objects.requireNonNull(now, "now");
    long owned = 0;
    long total = 0;
    for (TaskRecord task : tasks.values()) {
      if (!task.phase().state().terminal() && !task.expired(now)) {
        total++;
        if (owns(task, owner)) {
          owned++;
        }
      }
    }
    return ActiveCounts.builder().owner(owned).total(total).build();
  }

  /**
   * Applies {@code effect} to the stored task as one atomic step if {@code guard} holds for it.
   *
   * @return the task after the effect, or empty if there is no such task or the guard failed
   */
  private Optional<TaskRecord> apply(
      String taskId, Predicate<TaskRecord> guard, UnaryOperator<TaskRecord> effect) {
    Objects.requireNonNull(taskId, "taskId");
    AtomicReference<TaskRecord> applied = new AtomicReference<>();
    tasks.computeIfPresent(
        taskId,
        (id, current) -> {
          if (!guard.test(current)) {
            return current;
          }
          TaskRecord after = effect.apply(current);
          applied.set(after);
          return after;
        });
    return Optional.ofNullable(applied.get());
  }

  /** Applies {@code effect} if the task is working under {@code held}. */
  private boolean fenced(String taskId, Lease held, UnaryOperator<TaskRecord> effect) {
    Objects.requireNonNull(held, "held");
    return apply(
            taskId,
            current -> current.phase().state() == TaskState.WORKING && held.equals(current.lease()),
            effect)
        .isPresent();
  }

  /** A working task, not expired at {@code now}, with no lease or an expired one. */
  private static boolean abandoned(TaskRecord task, Instant now) {
    Lease lease = task.lease();
    return task.phase().state() == TaskState.WORKING
        && !task.expired(now)
        && (lease == null || lease.expired(now));
  }

  /** A working, live task whose lease has expired: its execution was lost. */
  private static boolean lost(TaskRecord task, Instant now) {
    return task.lease() != null && abandoned(task, now);
  }

  private static boolean owns(TaskRecord task, String owner) {
    return Objects.equals(task.request().owner(), owner);
  }

  private void sweepIfDue() {
    Instant now = clock.instant();
    Instant last = lastSweep.get();
    if (now.isBefore(last.plus(SWEEP_INTERVAL)) || !lastSweep.compareAndSet(last, now)) {
      return;
    }
    tasks.values().removeIf(task -> task.expired(now));
  }
}
