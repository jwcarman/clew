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
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import org.jwcarman.clew.api.TakeoverPolicy;
import org.jwcarman.clew.engine.handler.internal.HandlerContext;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.replay.Round;
import org.jwcarman.clew.engine.replay.Round.PendingInput;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Runs this node's task executions, each on its own thread, under a lease that one shared heartbeat
 * renews.
 *
 * <p>An execution runs its {@link TaskWork} in a task {@link Round}, which records the journal into
 * the store each time it grows. When the work ends, the execution settles the task with one store
 * update that also releases the lease: {@code completed} with the tool result, {@code failed} with
 * a protocol error (or {@code -32603} for anything unexpected, logged at WARN), or {@code
 * input_required} for an unanswered elicit. An {@link Error} also fails the task, and is then
 * rethrown; what escapes an execution's thread is logged at ERROR.
 *
 * <p>Every store write of an execution is fenced by its own lease: it applies only while the task
 * is working and the stored lease is the one this execution runs under. A cancelled task, one
 * another node took over, or one a later execution on this node claimed is never written. The
 * heartbeat renews each lease; one that finds the task terminal, gone, or under another lease stops
 * that execution and interrupts its thread. A stopped execution settles nothing and discards
 * whatever its work returns.
 *
 * <p>A task whose lease expired is taken over lazily, when a read finds it ({@link
 * #takeOverIfAbandoned}). Closing the runner stops every local execution without settling it; its
 * lease expires, and the next read on any node takes it over.
 */
public final class TaskRunner implements AutoCloseable {

  private static final Logger LOG = LoggerFactory.getLogger(TaskRunner.class);
  private static final String LOST = "Task execution was lost";
  private static final String CAP = "clew.tasks.max-journal-size";
  private static final String OVER_CAP = "The journal is over " + CAP;

  private final TaskStore store;
  private final TaskSettings settings;
  private final Round.Services services;
  private final Clock clock;
  private final ThreadFactory threads;
  private final ScheduledFuture<?> heartbeat;
  private final ConcurrentHashMap<String, TaskExecution> executions = new ConcurrentHashMap<>();
  private final AtomicReference<Instant> lastLeaseEnd = new AtomicReference<>(Instant.MIN);
  private volatile boolean closed;

  /**
   * Creates the runner and schedules its heartbeat every {@link TaskSettings#heartbeatInterval()}.
   *
   * @param store where tasks live
   * @param settings this node's ID, the lease timings and the journal cap
   * @param services what each task's round needs
   * @param clock the time leases and states are stamped with
   * @param threads makes each execution's thread; virtual threads are expected
   * @param heartbeat runs the heartbeat; the runner cancels its job on close, but never shuts it
   *     down
   */
  public TaskRunner(
      TaskStore store,
      TaskSettings settings,
      Round.Services services,
      Clock clock,
      ThreadFactory threads,
      ScheduledExecutorService heartbeat) {
    this.store = Objects.requireNonNull(store, "store");
    this.settings = Objects.requireNonNull(settings, "settings");
    this.services = Objects.requireNonNull(services, "services");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.threads = Objects.requireNonNull(threads, "threads");
    long period = settings.heartbeatInterval().toNanos();
    this.heartbeat =
        Objects.requireNonNull(heartbeat, "heartbeat")
            .scheduleWithFixedDelay(this::beat, period, period, TimeUnit.NANOSECONDS);
  }

  /**
   * Starts running a task on a new thread, under the lease the record holds.
   *
   * @param claimed the task, working and already holding this node's lease
   * @param work what the task runs
   * @throws IllegalArgumentException if the task is not working under this node's lease
   * @throws IllegalStateException if the runner is closed or the task is already running here
   */
  public void start(TaskRecord claimed, TaskWork work) {
    Objects.requireNonNull(claimed, "claimed");
    Objects.requireNonNull(work, "work");
    requireOpen();
    String taskId = claimed.taskId();
    Lease lease = claimed.lease();
    if (claimed.phase().state() != TaskState.WORKING
        || lease == null
        || !settings.nodeId().equals(lease.owner())) {
      throw new IllegalArgumentException(
          "Task " + taskId + " is not held by node " + settings.nodeId());
    }
    TaskExecution execution =
        new TaskExecution(
            taskId, lease, threads, running -> run(running, claimed, work), this::uncaught);
    if (executions.putIfAbsent(taskId, execution) != null) {
      throw new IllegalStateException("Task " + taskId + " is already running on this node");
    }
    if (closed) {
      executions.remove(taskId, execution);
      requireOpen();
    }
    execution.start();
  }

  /**
   * Resumes a task waiting for input, when the caller owns it and the responses answer its pending
   * key: atomically moves it to working under a new lease of this node and starts it. Of concurrent
   * resumes, on any nodes, one wins. While an earlier execution of the task still runs on this
   * node, nothing is resumed.
   *
   * @param taskId the task
   * @param principal the caller's principal, compared with the task's own inside the atomic update;
   *     null for anonymous
   * @param inputResponses the client's {@code inputResponses} object
   * @param workFor the work of a tool, by name; null if the tool is gone, which fails the task
   * @return the resumed task, if this call resumed it
   * @throws IllegalArgumentException if the responses are not an object
   * @throws IllegalStateException if the runner is closed
   */
  public Optional<TaskRecord> resume(
      String taskId,
      String principal,
      JsonNode inputResponses,
      Function<String, TaskWork> workFor) {
    Objects.requireNonNull(taskId, "taskId");
    Objects.requireNonNull(inputResponses, "inputResponses");
    Objects.requireNonNull(workFor, "workFor");
    if (!inputResponses.isObject()) {
      throw new IllegalArgumentException("inputResponses must be an object");
    }
    requireOpen();
    if (executions.containsKey(taskId)) {
      return Optional.empty();
    }
    Instant now = clock.instant();
    Lease lease = newLease(now);
    Optional<TaskRecord> updated =
        store.update(
            taskId,
            current ->
                !Objects.equals(current.request().principal(), principal) || current.expired(now)
                    ? current
                    : current.resume(inputResponses, lease, now));
    return launch(updated.orElse(null), lease, workFor);
  }

  /**
   * Takes over a working task whose lease has expired. With {@link TakeoverPolicy#RESUME} this node
   * claims the lease atomically and runs the task again, replaying its journal; with {@link
   * TakeoverPolicy#FAIL} the task fails with {@code -32603 "Task execution was lost"}. A task with
   * a live lease, one not working, one already running here, or one claimed first by another node
   * is left alone.
   *
   * @param read the task as the caller read it
   * @param workFor the work of a tool, by name; null if the tool is gone, which fails the task
   * @return the task as this call left it, if this call took it over
   */
  public Optional<TaskRecord> takeOverIfAbandoned(
      TaskRecord read, Function<String, TaskWork> workFor) {
    Objects.requireNonNull(read, "read");
    Objects.requireNonNull(workFor, "workFor");
    Instant now = clock.instant();
    String taskId = read.taskId();
    if (closed || !abandoned(read, now) || executions.containsKey(taskId)) {
      return Optional.empty();
    }
    if (read.request().onTakeover() == TakeoverPolicy.FAIL) {
      JsonNode lost = lost();
      Optional<TaskRecord> failed =
          store.update(
              taskId,
              current ->
                  abandoned(current, now) ? current.settle(TaskState.FAILED, lost, now) : current);
      return failed.filter(task -> settled(task, read.executionId(), TaskState.FAILED, now));
    }
    Lease lease = newLease(now);
    Optional<TaskRecord> claimed =
        store.update(
            taskId, current -> abandoned(current, now) ? current.claim(lease, now) : current);
    return launch(claimed.orElse(null), lease, workFor);
  }

  /**
   * Stops every local execution without settling it, and cancels the heartbeat. Their leases
   * expire, and the tasks are taken over by the next read on any node.
   */
  @Override
  public void close() {
    closed = true;
    heartbeat.cancel(false);
    executions.values().forEach(TaskExecution::stop);
  }

  /** Whether the task is running on this node. */
  boolean isRunning(String taskId) {
    return executions.containsKey(taskId);
  }

  private void requireOpen() {
    if (closed) {
      throw new IllegalStateException("The task runner is closed");
    }
  }

  /**
   * Starts the task if {@code record}, the store's answer to a claim, holds the lease the claim
   * made.
   */
  private Optional<TaskRecord> launch(
      TaskRecord task, Lease lease, Function<String, TaskWork> workFor) {
    if (task == null || !lease.equals(task.lease())) {
      return Optional.empty();
    }
    String tool = task.request().toolName();
    TaskWork work = workFor.apply(tool);
    if (work == null) {
      Instant now = clock.instant();
      JsonNode lost = lost();
      Optional<TaskRecord> failed =
          store.update(
              task.taskId(),
              current ->
                  current.phase().state() == TaskState.WORKING && lease.equals(current.lease())
                      ? current.settle(TaskState.FAILED, lost, now)
                      : current);
      failed = failed.filter(after -> settled(after, task.executionId(), TaskState.FAILED, now));
      if (failed.isPresent()) {
        LOG.warn(
            "Task {} cannot run: its tool '{}' is not registered on node {}; the task failed with"
                + " \"{}\"",
            task.taskId(),
            tool,
            settings.nodeId(),
            LOST);
      }
      return failed;
    }
    start(task, work);
    return Optional.of(task);
  }

  /**
   * Whether {@code task} shows the settle of this execution into this state, made at {@code at}.
   * The outcome tree is not compared: a durable store hands back a decoded tree, whose number nodes
   * may differ in kind from the ones written.
   */
  private static boolean settled(TaskRecord task, String executionId, TaskState state, Instant at) {
    return executionId.equals(task.executionId())
        && task.phase().state() == state
        && at.equals(task.phase().lastUpdatedAt());
  }

  /** A working task whose lease has run out, or that has none, and whose ttl has not. */
  private static boolean abandoned(TaskRecord task, Instant now) {
    Lease lease = task.lease();
    return task.phase().state() == TaskState.WORKING
        && !task.expired(now)
        && (lease == null || lease.expired(now));
  }

  /**
   * A new lease for this node. Each one ends strictly later than the last, so a lease names the
   * claim that made it and comparing content tells which claim won.
   */
  private Lease newLease(Instant now) {
    Instant end =
        lastLeaseEnd.accumulateAndGet(
            now.plus(settings.leaseDuration()).truncatedTo(ChronoUnit.MILLIS),
            (last, next) -> next.isAfter(last) ? next : last.plusMillis(1));
    return new Lease(settings.nodeId(), end);
  }

  /** Whether the task is working under one of the execution's leases. */
  private static boolean fencedBy(TaskExecution execution, TaskRecord task) {
    return task.phase().state() == TaskState.WORKING && execution.holds(task.lease());
  }

  /** Applies {@code change} only while the task is working under the execution's own lease. */
  private Optional<TaskRecord> fenced(TaskExecution execution, UnaryOperator<TaskRecord> change) {
    return store.update(
        execution.taskId(),
        current -> fencedBy(execution, current) ? change.apply(current) : current);
  }

  private void beat() {
    for (TaskExecution execution : executions.values()) {
      if (!execution.stopped()) {
        try {
          renew(execution);
        } catch (RuntimeException e) {
          LOG.warn(
              "Renewing the lease of task {} failed; the next heartbeat tries again",
              execution.taskId(),
              e);
        }
      }
    }
  }

  private void renew(TaskExecution execution) {
    Instant now = clock.instant();
    Lease renewed = newLease(now);
    execution.renewing(renewed);
    // If the store applies the renewal and then throws, renewing stays set, so this execution's
    // writes still pass; the next beat renews from a lease it cannot match and stops the
    // execution, conservatively.
    Optional<TaskRecord> after = fenced(execution, current -> current.withLease(renewed));
    if (after.isPresent() && !after.get().expired(now) && renewed.equals(after.get().lease())) {
      execution.renewed(renewed);
      return;
    }
    LOG.debug(
        "Task {} is cancelled, expired or under another lease; stopping it here",
        execution.taskId());
    execution.stop();
  }

  private void uncaught(Thread thread, Throwable thrown) {
    LOG.error(
        "Task thread {} ended with {}", thread.getName(), thrown.getClass().getName(), thrown);
  }

  private void run(TaskExecution execution, TaskRecord claimed, TaskWork work) {
    try {
      if (!execution.stopped()) {
        runAndSettle(execution, claimed, work);
      }
    } finally {
      executions.remove(claimed.taskId(), execution);
    }
  }

  private void runAndSettle(TaskExecution execution, TaskRecord claimed, TaskWork work) {
    String taskId = claimed.taskId();
    String tool = claimed.request().toolName();
    Round round = null;
    JsonNode result = null;
    RuntimeException thrown = null;
    // Set once the work has returned or a RuntimeException has been taken as its failure. Left
    // unset, an Error is leaving the work: the finally below settles the task for it, and the
    // Error goes on propagating, never downgraded.
    boolean handled = false;
    try {
      round =
          Round.forTask(
              services,
              inputs(claimed),
              settings.maxJournalBytes(),
              journal -> recordJournal(execution, journal));
      TaskSink sink =
          new TaskSink(message -> statusMessage(execution, message), execution::stopped);
      // The task ID stands in for a progress token, so every report reaches the sink.
      HandlerContext ctx =
          new HandlerContext(
              JsonNodeFactory.instance.stringNode(taskId),
              sink,
              "Tool '" + tool + "'",
              services.wire(),
              round);
      result = work.run(claimed, ctx);
      handled = true;
    } catch (RuntimeException e) {
      thrown = e;
      handled = true;
    } finally {
      if (!handled) {
        Round escaped = round;
        conclude(
            execution,
            claimed,
            () -> {
              Instant now = clock.instant();
              return fromRound(taskId, tool, escaped, now)
                  .orElseGet(() -> abnormal(taskId, tool, now));
            });
      }
    }
    Round ran = round;
    JsonNode returned = result;
    RuntimeException failure = thrown;
    conclude(execution, claimed, () -> outcome(taskId, tool, ran, returned, failure));
  }

  /** Takes the execution off the map, then settles the task unless the execution was stopped. */
  private void conclude(TaskExecution execution, TaskRecord claimed, Supplier<Settlement> outcome) {
    String taskId = claimed.taskId();
    // Leaving the map before settling: a resume on this node is refused while the execution is
    // mapped, and only this settle can make the task waiting for input again, so a resume right
    // after it finds the map free.
    executions.remove(taskId, execution);
    if (execution.stopped()) {
      LOG.debug("Task {} was stopped on this node; its outcome was discarded", taskId);
    } else {
      // A work that left its thread interrupted must not fail the store call.
      Thread.interrupted();
      settle(execution, claimed.executionId(), outcome);
    }
  }

  /** Settles the task; a store failure is logged, and the lease lapses into a takeover. */
  private void settle(TaskExecution execution, String executionId, Supplier<Settlement> outcome) {
    try {
      // Building the outcome writes trees (the pending request, the journal), so it fails here too.
      Settlement settlement = outcome.get();
      Optional<TaskRecord> after = fenced(execution, settlement.change());
      if (settlement.warning() != null
          && after.filter(task -> settlement.tookEffect(task, executionId)).isPresent()) {
        settlement.warning().run();
      }
    } catch (RuntimeException e) {
      LOG.warn(
          "Settling task {} failed; its lease lapses and the next read takes it over",
          execution.taskId(),
          e);
    }
  }

  private static Round.TaskInputs inputs(TaskRecord claimed) {
    TaskInput input = claimed.input();
    return new Round.TaskInputs(
        claimed.executionId(),
        claimed.journal(),
        input == null ? null : input.inputResponses(),
        claimed.request().clientCapabilities(),
        claimed.request().arguments());
  }

  /** Writes the round's journal; if the execution no longer holds the task, stops it. */
  private void recordJournal(TaskExecution execution, ArrayNode journal) {
    if (!execution.stopped()) {
      Optional<TaskRecord> after = fenced(execution, current -> current.withJournal(journal));
      // The stored journal itself confirms the write; the fence could read differently now.
      if (after.isPresent() && journal.equals(after.get().journal())) {
        return;
      }
      execution.abandon();
    }
    throw new IllegalStateException(
        "Task " + execution.taskId() + " is no longer held by this execution");
  }

  private void statusMessage(TaskExecution execution, String message) {
    if (execution.stopped()) {
      return;
    }
    Instant now = clock.instant();
    fenced(
        execution,
        current -> current.withPhase(new TaskPhase(TaskState.WORKING, message, now, null)));
  }

  /**
   * How a settle changes the task, and the WARN to log only if that change took effect.
   *
   * @param change the change
   * @param state the state it settles into
   * @param at when it settles
   * @param warning the WARN, or null for none
   */
  private record Settlement(
      UnaryOperator<TaskRecord> change, TaskState state, Instant at, Runnable warning) {

    boolean tookEffect(TaskRecord after, String executionId) {
      return settled(after, executionId, state, at);
    }
  }

  /** The settle, in the order a plain round settles. */
  private Settlement outcome(
      String taskId, String tool, Round round, JsonNode result, Throwable thrown) {
    Instant now = clock.instant();
    if (round == null) {
      return unexpected(taskId, tool, thrown, now);
    }
    Optional<Settlement> fromRound = fromRound(taskId, tool, round, now);
    if (fromRound.isPresent()) {
      return fromRound.get();
    }
    if (thrown instanceof JsonRpcException protocol) {
      return failed(error(protocol), now, null);
    }
    if (thrown != null) {
      return unexpected(taskId, tool, thrown, now);
    }
    try {
      round.requireFullyReplayed();
    } catch (JsonRpcException diverged) {
      return failed(error(diverged), now, null);
    } catch (RuntimeException e) {
      return unexpected(taskId, tool, e, now);
    }
    if (result == null) {
      return unexpected(
          taskId, tool, new IllegalStateException("The task's work returned null"), now);
    }
    return new Settlement(
        current -> current.settle(TaskState.COMPLETED, result, now),
        TaskState.COMPLETED,
        now,
        null);
  }

  /**
   * What the round itself decided, whatever else ended the work: a latched failure, an over-cap
   * journal, or a suspension for input. Empty for no round, or a round that decided nothing.
   */
  private Optional<Settlement> fromRound(String taskId, String tool, Round round, Instant now) {
    if (round == null) {
      return Optional.empty();
    }
    Optional<JsonRpcException> failure = round.failure();
    if (failure.isPresent()) {
      return Optional.of(failed(error(failure.get()), now, null));
    }
    if (round.overCap().isPresent()) {
      int size = round.overCap().getAsInt();
      return Optional.of(
          failed(
              error(ErrorCodes.INTERNAL_ERROR, OVER_CAP, null),
              now,
              () ->
                  LOG.warn(
                      "The journal of task {} (tool '{}') is {} bytes, over {} ({} bytes); record"
                          + " smaller step results",
                      taskId,
                      tool,
                      size,
                      CAP,
                      settings.maxJournalBytes())));
    }
    if (round.suspended()) {
      PendingInput pending = round.pendingInput().orElseThrow();
      JsonNode request = services.wire().valueToTree(pending.request());
      ArrayNode journal = round.journalJson();
      return Optional.of(
          new Settlement(
              current -> current.awaitInput(pending.key(), request, journal, now),
              TaskState.INPUT_REQUIRED,
              now,
              null));
    }
    return Optional.empty();
  }

  private static Settlement failed(JsonNode error, Instant now, Runnable warning) {
    return new Settlement(
        current -> current.settle(TaskState.FAILED, error, now), TaskState.FAILED, now, warning);
  }

  private Settlement unexpected(String taskId, String tool, Throwable thrown, Instant now) {
    return failed(
        error(ErrorCodes.INTERNAL_ERROR, ErrorCodes.INTERNAL_ERROR_MESSAGE, null),
        now,
        () ->
            LOG.warn(
                "Task {} (tool '{}') failed with {}; the task failed with \"{}\"",
                taskId,
                tool,
                thrown.getClass().getName(),
                ErrorCodes.INTERNAL_ERROR_MESSAGE,
                thrown));
  }

  /**
   * The settle for anything that is not a RuntimeException escaping the work (an Error or another
   * Throwable) when the round had decided nothing; the Throwable itself propagates to the thread.
   */
  private Settlement abnormal(String taskId, String tool, Instant now) {
    return failed(
        error(ErrorCodes.INTERNAL_ERROR, ErrorCodes.INTERNAL_ERROR_MESSAGE, null),
        now,
        () ->
            LOG.warn(
                "Task {} (tool '{}') ended abruptly with an Error or other Throwable; the task failed"
                    + " with \"{}\"",
                taskId,
                tool,
                ErrorCodes.INTERNAL_ERROR_MESSAGE));
  }

  private JsonNode lost() {
    return error(ErrorCodes.INTERNAL_ERROR, LOST, null);
  }

  private JsonNode error(JsonRpcException e) {
    return error(e.code(), e.getMessage(), e.data());
  }

  /** A JSON-RPC error object; the data tree is shared, never changed. */
  private JsonNode error(int code, String message, JsonNode data) {
    ObjectNode error = services.wire().createObjectNode();
    error.put("code", code);
    error.put("message", message);
    if (data != null) {
      error.set("data", data);
    }
    return error;
  }
}
