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

import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;

/** An in-memory store that runs a test's hook on each write's thread before the write. */
final class HookedStore extends ForwardingTaskStore {

  /** The message of what a failing write throws. */
  static final String STORE_DOWN = "store down";

  /** A write a test can make throw. */
  enum Write {
    RECORD_JOURNAL,
    REPORT_STATUS,
    SETTLE,
    AWAIT_INPUT,
    CLAIM,
    RESUME,
    RELEASE_LEASE
  }

  private final Map<Write, AtomicInteger> failures = counters();
  private final Map<Write, AtomicInteger> lostReplies = counters();
  private final Map<Write, AtomicInteger> attempts = counters();
  private final AtomicReference<Consumer<String>> beforeUpdate =
      new AtomicReference<>(taskId -> {});
  private final AtomicReference<Consumer<String>> beforeCreate =
      new AtomicReference<>(taskId -> {});
  private final AtomicReference<Runnable> afterRenewal = new AtomicReference<>(() -> {});
  private final AtomicInteger statusWrites = new AtomicInteger();
  private final AtomicInteger readFailures = new AtomicInteger();
  private final List<Lease> claimLeases = new CopyOnWriteArrayList<>();
  private final List<Lease> settleLeases = new CopyOnWriteArrayList<>();
  private final List<Write> calls = new CopyOnWriteArrayList<>();
  private volatile boolean ignoreMutations;

  HookedStore(InMemoryTaskStore delegate) {
    super(delegate);
  }

  /** Runs {@code hook} before every later write, with the task ID. */
  void beforeUpdate(Consumer<String> hook) {
    beforeUpdate.set(hook);
  }

  /** Runs {@code hook} before every later create, with the task ID. */
  void beforeCreate(Consumer<String> hook) {
    beforeCreate.set(hook);
  }

  /**
   * Runs {@code hook} after every later lease renewal the store applied, as a reply lost after the
   * write would: what it throws reaches the caller, and the renewal stays applied.
   */
  void afterRenewal(Runnable hook) {
    afterRenewal.set(hook);
  }

  /** How many status reports reached the store. */
  int statusWrites() {
    return statusWrites.get();
  }

  /** The lease of every claim made so far, in order, whether or not it applied. */
  List<Lease> claimLeases() {
    return List.copyOf(claimLeases);
  }

  /** The lease of every settle made so far, in order, whether or not it applied. */
  List<Lease> settleLeases() {
    return List.copyOf(settleLeases);
  }

  /** Every call of a write a test can make throw, in order, the failed ones included. */
  List<Write> calls() {
    return List.copyOf(calls);
  }

  /**
   * Makes the next {@code times} calls of {@code write} throw before they reach the store, as a
   * store whose connection dropped would; the calls after them go through. Zero stops the failures.
   */
  void failNext(Write write, int times) {
    failures.get(write).set(times);
  }

  /**
   * Makes the next {@code times} calls of {@code write} reach the store and then throw, as a reply
   * lost after the store applied the write would; the calls after them return normally.
   */
  void applyThenThrowNext(Write write, int times) {
    lostReplies.get(write).set(times);
  }

  /** Makes the next {@code times} reads throw, as a store whose connection dropped would. */
  void failNextReads(int times) {
    readFailures.set(times);
  }

  /** Makes every later call of {@code write} throw before it reaches the store. */
  void failAlways(Write write) {
    failNext(write, Integer.MAX_VALUE);
  }

  /** How many calls of {@code write} were made, the failed ones included. */
  int attempts(Write write) {
    return attempts.get(write).get();
  }

  /** From now on, writes change nothing and report so, as a store that lost the write would. */
  void ignoreMutations(boolean ignore) {
    this.ignoreMutations = ignore;
  }

  /**
   * Moves the working task to {@code other}, as another node or execution taking it would; runs no
   * hook.
   */
  void moveLease(String taskId, Lease other) {
    Lease current = get(taskId).orElseThrow().lease();
    if (!super.renewLease(taskId, current, other)) {
      throw new IllegalStateException("Task " + taskId + " is not working under a lease");
    }
  }

  @Override
  public TaskRecord create(TaskRecord initial) {
    beforeCreate.get().accept(initial.taskId());
    return super.create(initial);
  }

  @Override
  public Optional<TaskRecord> get(String taskId) {
    if (readFailures.getAndUpdate(n -> n > 0 ? n - 1 : 0) > 0) {
      throw new IllegalStateException(STORE_DOWN);
    }
    return super.get(taskId);
  }

  @Override
  public Optional<TaskRecord> claim(String taskId, Lease lease, Instant now) {
    claimLeases.add(lease);
    return attempt(
        Write.CLAIM, () -> writes(taskId) ? super.claim(taskId, lease, now) : Optional.empty());
  }

  @Override
  public boolean renewLease(String taskId, Lease held, Lease next) {
    if (next.expiresAt().isBefore(held.expiresAt())) {
      // A renewal that brings the deadline forward is a release, as a closing node makes it.
      return attempt(
          Write.RELEASE_LEASE, () -> writes(taskId) && super.renewLease(taskId, held, next));
    }
    boolean renewed = writes(taskId) && super.renewLease(taskId, held, next);
    if (renewed) {
      afterRenewal.get().run();
    }
    return renewed;
  }

  @Override
  public boolean recordJournal(String taskId, Lease held, ArrayNode journal) {
    return attempt(
        Write.RECORD_JOURNAL, () -> writes(taskId) && super.recordJournal(taskId, held, journal));
  }

  @Override
  public boolean reportStatus(String taskId, Lease held, String message, Instant now) {
    statusWrites.incrementAndGet();
    return attempt(
        Write.REPORT_STATUS,
        () -> writes(taskId) && super.reportStatus(taskId, held, message, now));
  }

  @Override
  public boolean settle(String taskId, Lease held, TaskState state, JsonNode outcome, Instant now) {
    settleLeases.add(held);
    return attempt(
        Write.SETTLE, () -> writes(taskId) && super.settle(taskId, held, state, outcome, now));
  }

  @Override
  public boolean awaitInput(
      String taskId,
      Lease held,
      String key,
      JsonNode pendingRequest,
      ArrayNode journal,
      Instant now) {
    return attempt(
        Write.AWAIT_INPUT,
        () -> writes(taskId) && super.awaitInput(taskId, held, key, pendingRequest, journal, now));
  }

  @Override
  public Optional<TaskRecord> resume(
      String taskId, String owner, JsonNode inputResponses, Lease lease, Instant now) {
    return attempt(
        Write.RESUME,
        () ->
            writes(taskId)
                ? super.resume(taskId, owner, inputResponses, lease, now)
                : Optional.empty());
  }

  @Override
  public boolean cancel(String taskId, String owner, Instant now) {
    return writes(taskId) && super.cancel(taskId, owner, now);
  }

  /**
   * Counts a call of {@code write} and makes it, throwing before or after it reaches the store if
   * the call is to fail.
   */
  private <T> T attempt(Write write, Supplier<T> call) {
    attempts.get(write).incrementAndGet();
    calls.add(write);
    if (take(failures, write)) {
      throw new IllegalStateException(STORE_DOWN);
    }
    T result = call.get();
    if (take(lostReplies, write)) {
      throw new IllegalStateException(STORE_DOWN);
    }
    return result;
  }

  /** Uses up one of the failures left for {@code write}; whether there was one. */
  private static boolean take(Map<Write, AtomicInteger> left, Write write) {
    return left.get(write).getAndUpdate(n -> n > 0 ? n - 1 : 0) > 0;
  }

  private static Map<Write, AtomicInteger> counters() {
    Map<Write, AtomicInteger> counters = new EnumMap<>(Write.class);
    for (Write write : Write.values()) {
      counters.put(write, new AtomicInteger());
    }
    return counters;
  }

  /** Runs the hook; whether the write should go on to the store. */
  private boolean writes(String taskId) {
    beforeUpdate.get().accept(taskId);
    return !ignoreMutations;
  }
}
