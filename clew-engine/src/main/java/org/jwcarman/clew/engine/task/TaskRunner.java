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
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.tool.TakeoverPolicy;
import org.jwcarman.clew.engine.handler.internal.HandlerContext;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.observe.ClewMdc;
import org.jwcarman.clew.engine.observe.ClewObservations;
import org.jwcarman.clew.engine.observe.ClewTaskObservationContext;
import org.jwcarman.clew.engine.observe.ClewTaskObservationContext.Kind;
import org.jwcarman.clew.engine.observe.ClewTaskObservationContext.Outcome;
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
 * write that also releases the lease: {@code completed} with the tool result, {@code failed} with a
 * protocol error (or {@code -32603} for anything unexpected, logged at WARN), or {@code
 * input_required} for an unanswered elicit. An {@link Error} settles nothing: it ends the thread,
 * logged at ERROR, and the task stays working until its lease expires. The next read then takes it
 * over, so a task that ends in an {@code Error} every time is failed in the end: as lost under the
 * FAIL policy, otherwise at its attempt limit.
 *
 * <p>Every store write of an execution is fenced by its own lease: it applies only while the task
 * is working and the stored lease is the one this execution runs under. A cancelled task, one
 * another node took over, or one a later execution on this node claimed is never written. The
 * heartbeat renews each lease; one that finds the task terminal, gone, or under another lease stops
 * that execution and interrupts its thread. A stopped execution settles nothing and discards
 * whatever its work returns.
 *
 * <p>A fenced write the store throws on has an unknown outcome, so it is retried while the lease
 * lasts. A journal write that keeps failing stops the execution without settling, and a settle that
 * keeps failing is logged; either way the lease lapses into a takeover. A status write that fails
 * is logged at WARN and dropped, and the task goes on.
 *
 * <p>A read of a task is a client's, through a {@code tasks/*} method, or this runner's own: once
 * {@link #takeOverAbandoned} is called, it looks for abandoned tasks every heartbeat interval.
 *
 * <p>A task whose lease expired is taken over when a read finds it ({@link #takeOverIfAbandoned});
 * the takeover is logged at INFO, and a task its policy fails instead at WARN. A node whose
 * registry lacks the task's tool runs nothing of it: it stores an answer to the task with no lease,
 * as a full node does, and claims nothing, so a node of an older version in a rolling deploy
 * neither ends nor loses a task a newer node can run. A task whose lease expired under the FAIL
 * policy is failed by any node, with the tool or without it and full or not: its execution is lost
 * whichever node notices, so the node claims it, on no slot, and fails it under that claim.
 *
 * <p>A task is started at most {@link TaskSettings#maxAttempts()} times: its first execution
 * counts, and so does each start after it had run, which the store counts in {@link
 * TaskRecord#attempts()}: a takeover of a lease a crash left to expire, and a takeover of a lease a
 * node shutting down released, alike. A start past the limit fails the task with {@code -32603
 * "Task exceeded its attempts"}, under the lease it just took, instead of running it, logged at
 * WARN; a step that kills its node, ends it gracefully, or always outlives its lease is not
 * replayed forever. Resuming after an input round, and the first claim of a task parked before it
 * ever ran, count no attempt.
 *
 * <p>Closing the runner stops every local execution without settling it, and releases the lease of
 * each task its policy lets be replayed, so the next read on any node takes it over at once; that
 * takeover counts an attempt, like any other start after the task ran. A FAIL-policy task keeps its
 * lease: once the lease expires, a read fails it as lost, as its policy asks, rather than claiming
 * it as a task that never ran. A release that fails is logged at WARN, and that lease simply
 * expires.
 *
 * <p>Logs name a task by its {@linkplain TaskIds#shortId short ID}, never its whole ID, which is
 * the task's bearer capability.
 *
 * <p>Each execution round is observed as {@code clew.task.round.duration}, on its own thread with
 * the task's tool, short ID and execution ID in the MDC, and records how it ended; so is each
 * failure of a task this node does not run (a creation that could not start, a takeover past the
 * attempt limit or of a lost FAIL-policy task). A store write that moved a task to working, the
 * creation of a task or its resume, is recorded on the request that made it. A claim is not a state
 * change.
 *
 * <p>A node runs at most {@link TaskSettings#maxRunning()} executions at once. Its back-pressure is
 * the lease: a handoff or resume on a full node stores the task working with no lease and runs
 * nothing, so the next read on any node with room claims it, whatever its takeover policy, since
 * nothing ran that could have been lost; a full node claims nothing. An execution writes a progress
 * status at most once per {@link TaskSettings#statusInterval()}; a report within the interval is
 * dropped, as a later one replaces it.
 *
 * <p>The {@link Heartbeat} owns the heartbeat's thread: whatever escapes a tick is its to log, and
 * the next tick runs as scheduled. The renewal failures of one tick are logged once, at WARN.
 */
public final class TaskRunner implements AutoCloseable {

  private static final Logger LOG = LoggerFactory.getLogger(TaskRunner.class);
  private static final String LOST = "Task execution was lost";
  private static final String CAP = "clew.tasks.max-journal-size";
  private static final String OVER_CAP = "The journal is over " + CAP;
  private static final String MAX_RUNNING = "clew.tasks.max-running";
  private static final String MAX_ATTEMPTS = "clew.tasks.max-attempts";
  private static final String EXHAUSTED = "Task exceeded its attempts";
  private static final String WORK_FOR = "workFor";

  private final TaskStore store;
  private final TaskSettings settings;
  private final Round.Services services;
  private final Clock clock;
  private final ThreadFactory threads;
  private final StoreRetry retry;
  private final Heartbeat heartbeat;
  private final Heartbeat.Handle renewals;
  private final AtomicReference<Heartbeat.Handle> search = new AtomicReference<>();
  private final ConcurrentHashMap<String, TaskExecution> executions = new ConcurrentHashMap<>();
  private final AtomicInteger running = new AtomicInteger();
  private final AtomicBoolean closed = new AtomicBoolean();

  /**
   * Creates the runner and schedules its heartbeat every {@link TaskSettings#heartbeatInterval()}.
   *
   * @param store where tasks live
   * @param settings this node's ID, the lease timings, the journal cap and the limits
   * @param services what each task's round needs
   * @param clock the time leases and states are stamped with
   * @param threads makes each execution's thread; virtual threads are expected
   * @param heartbeat runs the heartbeat, one tick at a time; the runner closes its handle on close,
   *     but never shuts down what runs it
   */
  public TaskRunner(
      TaskStore store,
      TaskSettings settings,
      Round.Services services,
      Clock clock,
      ThreadFactory threads,
      Heartbeat heartbeat) {
    this(store, settings, services, clock, threads, heartbeat, StoreRetry.REAL);
  }

  /** As the public constructor, pausing between store retries with {@code sleeper}. */
  TaskRunner(
      TaskStore store,
      TaskSettings settings,
      Round.Services services,
      Clock clock,
      ThreadFactory threads,
      Heartbeat heartbeat,
      StoreRetry.Sleeper sleeper) {
    this.store = Objects.requireNonNull(store, "store");
    this.settings = Objects.requireNonNull(settings, "settings");
    this.services = Objects.requireNonNull(services, "services");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.threads = Objects.requireNonNull(threads, "threads");
    this.retry = new StoreRetry(this.clock, sleeper);
    this.heartbeat = Objects.requireNonNull(heartbeat, "heartbeat");
    this.renewals = heartbeat.every(settings.heartbeatInterval(), this::beat);
  }

  /**
   * Starts running a task on a new thread, under the lease the record holds.
   *
   * @param claimed the task, working and already holding this node's lease
   * @param work what the task runs
   * @throws IllegalArgumentException if the task is not working under this node's lease
   * @throws IllegalStateException if the runner is closed, the task is already running here, or
   *     this node already runs as many executions as it may
   */
  public void start(TaskRecord claimed, TaskWork work) {
    Objects.requireNonNull(claimed, "claimed");
    Objects.requireNonNull(work, "work");
    requireOpen();
    Lease lease = claimed.lease();
    if (claimed.phase().state() != TaskState.WORKING
        || lease == null
        || !settings.nodeId().equals(lease.owner())) {
      throw new IllegalArgumentException(
          "Task "
              + TaskIds.shortId(claimed.taskId())
              + " is not held by node "
              + settings.nodeId());
    }
    if (!reserve()) {
      throw new IllegalStateException(
          "Node "
              + settings.nodeId()
              + " already runs as many tasks as "
              + MAX_RUNNING
              + " allows");
    }
    begin(claimed, work, false);
  }

  /**
   * Stores a new task and runs it on this node. With room for another execution, the task is stored
   * under a new lease of this node and started. On a node at its cap it is stored with no lease,
   * and nothing runs here: the next read on any node with room claims it. Either way the first
   * execution counts no attempt; only a takeover of an expired lease does.
   *
   * <p>If the task is stored but cannot start (the runner closed in between), it fails with {@code
   * -32603}, logged at WARN, rather than wait for a takeover.
   *
   * @param initial the new task, working, with no lease
   * @param work what the task runs
   * @return the task as this call left it
   * @throws IllegalStateException if the runner is closed, or the store refuses the task
   */
  public TaskRecord handOff(TaskRecord initial, TaskWork work) {
    Objects.requireNonNull(initial, "initial");
    Objects.requireNonNull(work, "work");
    requireOpen();
    Instant now = clock.instant();
    String taskId = initial.taskId();
    if (!reserve()) {
      if (LOG.isDebugEnabled()) {
        LOG.debug(
            "Node {} is at {}; task {} waits for a takeover",
            settings.nodeId(),
            MAX_RUNNING,
            TaskIds.shortId(taskId));
      }
      return working(store.create(initial.withLease(null)));
    }
    TaskRecord created;
    boolean stored = false;
    try {
      created = working(store.create(initial.withLease(newLease(now))));
      stored = true;
    } finally {
      if (!stored) {
        release();
      }
    }
    return StoreRetry.recover(
        () -> {
          begin(created, work, false);
          return created;
        },
        e -> orphaned(created, e));
  }

  /**
   * Resumes a task waiting for input, when the caller owns it and the responses answer its pending
   * key: atomically moves it to working under a new lease of this node and starts it. Of concurrent
   * resumes, on any nodes, one wins. An earlier execution of the task still on this node's map does
   * not hold the resume back: if the store resumes the task, that execution was fenced out (it lost
   * its lease, or it settled), so it is stopped and the new one replaces it. On a node at its cap,
   * or without the task's tool, the task resumes with the answer and no lease, and nothing runs
   * here: the next read on a node with room and the tool claims it.
   *
   * @param read the task as the caller read it, which names its tool
   * @param owner the caller's owner key, compared exactly with the task's own inside the atomic
   *     resume; null for anonymous
   * @param inputResponses the client's {@code inputResponses} object
   * @param workFor the work of a tool, by name; null if the tool is not registered here, which
   *     stores the answer and runs nothing here
   * @return the resumed task, if this call resumed it, running here or waiting for a takeover
   * @throws IllegalArgumentException if the responses are not an object
   * @throws IllegalStateException if the runner is closed
   */
  public Optional<TaskRecord> resume(
      TaskRecord read, String owner, JsonNode inputResponses, Function<String, TaskWork> workFor) {
    Objects.requireNonNull(read, "read");
    Objects.requireNonNull(inputResponses, "inputResponses");
    Objects.requireNonNull(workFor, WORK_FOR);
    if (!inputResponses.isObject()) {
      throw new IllegalArgumentException("inputResponses must be an object");
    }
    requireOpen();
    String taskId = read.taskId();
    TaskWork work = workOf(read, workFor);
    Instant now = clock.instant();
    if (work == null) {
      return store.resume(taskId, owner, inputResponses, null, now).map(this::working);
    }
    if (!reserve()) {
      if (LOG.isDebugEnabled()) {
        LOG.debug(
            "Node {} is at {}; task {} waits for a takeover",
            settings.nodeId(),
            MAX_RUNNING,
            TaskIds.shortId(taskId));
      }
      return store.resume(taskId, owner, inputResponses, null, now).map(this::working);
    }
    Lease lease = newLease(now);
    return launch(
        read,
        () -> store.resume(taskId, owner, inputResponses, lease, now),
        lease,
        task -> false,
        work,
        task -> {
          working(task);
          LOG.debug("Task {} resumes on node {}", TaskIds.shortId(taskId), settings.nodeId());
        });
  }

  /**
   * Takes over a working task whose lease has expired. With {@link TakeoverPolicy#RESUME} this node
   * claims the lease atomically and runs the task again, replaying its journal; with {@link
   * TakeoverPolicy#FAIL} it claims the lease the same way, on no slot and with no tool, and then
   * fails the task under it with {@code -32603 "Task execution was lost"}, whether or not this node
   * is full or has the tool. A failure the store refuses or throws on leaves the task to the
   * claimed lease: once that expires, the next read claims it again and fails it as lost. A working
   * task with no lease was never started, so nothing was lost: it is claimed and run whatever its
   * policy. A task with a live lease, one not working, one running here, or one claimed first by
   * another node is left alone, and so is a task to run while this node is at its cap or lacks the
   * task's tool. A takeover is logged at INFO and a failure by policy at WARN, each naming the
   * previous lease's owner and how long ago it expired. A takeover of an expired lease past {@link
   * TaskSettings#maxAttempts()} fails the task instead of running it, logged at WARN.
   *
   * <p>The read may be stale: since it, another node may have claimed the task, run it and been
   * lost. Whether this node's claim took over an expired lease is therefore decided by the store's
   * answer, the attempts it counted ({@code attempts} above the read's), not by the read's lease. A
   * claim that took over a FAIL-policy task fails it as lost, under the lease just claimed, instead
   * of running it a second time; and the attempt limit applies to every claim that took over.
   *
   * @param read the task as the caller read it
   * @param workFor the work of a tool, by name; null if the tool is not registered here, which
   *     leaves the task alone
   * @return the task as this call left it, if this call took it over
   */
  public Optional<TaskRecord> takeOverIfAbandoned(
      TaskRecord read, Function<String, TaskWork> workFor) {
    Objects.requireNonNull(read, "read");
    Objects.requireNonNull(workFor, WORK_FOR);
    Instant now = clock.instant();
    String taskId = read.taskId();
    if (closed.get() || !abandoned(read, now) || runsHere(taskId)) {
      return Optional.empty();
    }
    // FAIL applies only to a lease that expired: an execution existed and was lost, whichever node
    // notices, so failing it needs neither a slot nor the tool. A task with no lease is waiting for
    // room, so it is claimed like any other whatever its policy.
    if (read.lease() != null && read.request().onTakeover() == TakeoverPolicy.FAIL) {
      return failLost(read, workFor, now);
    }
    TaskWork work = workOf(read, workFor);
    if (work == null) {
      return Optional.empty();
    }
    if (!reserve()) {
      if (LOG.isDebugEnabled()) {
        LOG.debug(
            "Node {} is at {}; task {} is left to another node",
            settings.nodeId(),
            MAX_RUNNING,
            TaskIds.shortId(taskId));
      }
      return Optional.empty();
    }
    Lease lease = newLease(now);
    // Whether the claim replaced an expired lease is what the store answers, not what the read
    // showed: another node may have claimed the task, run it and been lost since the read. The
    // store counts an attempt exactly then.
    Predicate<TaskRecord> tookOver = task -> task.attempts() > read.attempts();
    return launch(
        read,
        () -> store.claim(taskId, lease, now),
        lease,
        tookOver,
        work,
        task -> claimed(read, tookOver.test(task), now));
  }

  /**
   * Takes over a FAIL-policy task whose lease the read showed expired, and fails it as lost under
   * the lease just claimed. The claim takes no slot and asks for no tool, so any node fails the
   * task, full or without the tool, and its running count is left as it was. A claim that took over
   * nothing (since the read, the task was resumed with no lease, waiting for room) runs the task
   * like any claim if this node has the tool and room; otherwise the lease just claimed lapses,
   * logged at WARN, and the next claim, finding it expired, fails the task as lost.
   */
  private Optional<TaskRecord> failLost(
      TaskRecord read, Function<String, TaskWork> workFor, Instant now) {
    String taskId = read.taskId();
    Lease lease = newLease(now);
    TaskRecord task = acquired(taskId, () -> store.claim(taskId, lease, now), lease).orElse(null);
    if (task == null) {
      return Optional.empty();
    }
    if (task.attempts() > read.attempts()) {
      return Optional.of(lostOnClaim(read, task));
    }
    TaskWork work = workOf(read, workFor);
    if (work == null || !reserve()) {
      if (LOG.isWarnEnabled()) {
        LOG.warn(
            "Task {} (tool '{}') was resumed with no lease since it was read, and node {} claimed it"
                + " without the room or the tool to run it; its lease lapses, and the next claim"
                + " fails it as lost",
            TaskIds.shortId(taskId),
            read.request().toolName(),
            settings.nodeId());
      }
      return Optional.of(task);
    }
    return launch(
        read,
        () -> Optional.of(task),
        lease,
        claimed -> false,
        work,
        claimed -> claimed(read, false, now));
  }

  /**
   * Starts looking for abandoned tasks, every {@link TaskSettings#heartbeatInterval()} until the
   * runner closes, so that a task goes on without a client reading it: one whose node was lost, one
   * a node released as it shut down, and one that was waiting for room. A node with room asks the
   * store for up to {@link TaskSettings#maxRunning()} tasks, however little room it has, since it
   * may be unable to run some of them, and gives each to {@link #takeOverIfAbandoned} until it is
   * full. The searches run apart from the lease renewals, which a slow one therefore cannot delay.
   *
   * @param workFor the work of a tool, by name; null if the tool is not registered here
   * @throws IllegalStateException if the runner is closed or already looks
   */
  public void takeOverAbandoned(Function<String, TaskWork> workFor) {
    Objects.requireNonNull(workFor, WORK_FOR);
    requireOpen();
    Heartbeat.Handle started =
        heartbeat.every(settings.heartbeatInterval(), () -> searchForAbandoned(workFor));
    if (!search.compareAndSet(null, started)) {
      started.close();
      throw new IllegalStateException("The task runner already looks for abandoned tasks");
    }
  }

  /**
   * One search. A failure to list the tasks is logged at WARN, as is the first failure to take one
   * over, which does not keep the others from being taken; the next search tries again.
   */
  private void searchForAbandoned(Function<String, TaskWork> workFor) {
    if (closed.get() || isFull()) {
      return;
    }
    List<String> found =
        StoreRetry.recover(
            () -> store.abandoned(clock.instant(), settings.maxRunning()),
            e -> {
              LOG.warn("Looking for abandoned tasks failed; the next search tries again", e);
              return List.of();
            });
    boolean failed = false;
    for (String taskId : found) {
      if (isFull()) {
        return;
      }
      RuntimeException failure =
          StoreRetry.recover(
              () -> {
                store.get(taskId).ifPresent(read -> takeOverIfAbandoned(read, workFor));
                return null;
              },
              e -> e);
      if (failure != null && !failed && LOG.isWarnEnabled()) {
        LOG.warn(
            "Taking over task {} failed; the next search tries again",
            TaskIds.shortId(taskId),
            failure);
      }
      failed |= failure != null;
    }
  }

  private boolean isFull() {
    return running.get() >= settings.maxRunning();
  }

  /**
   * The task was cancelled: stops its execution on this node, if one runs here, without waiting for
   * the heartbeat. The execution settles nothing.
   *
   * @param taskId the task
   */
  public void cancelled(String taskId) {
    Objects.requireNonNull(taskId, "taskId");
    TaskExecution execution = executions.get(taskId);
    if (execution != null) {
      if (LOG.isDebugEnabled()) {
        LOG.debug(
            "Task {} was cancelled; its execution on node {} stops",
            TaskIds.shortId(taskId),
            settings.nodeId());
      }
      execution.stop(Outcome.CANCELLED);
    }
  }

  /**
   * The observations this runner's rounds and steps report to; the task methods report a cancel to
   * the same registry.
   */
  public ClewObservations observations() {
    return services.observations();
  }

  /**
   * Stops every local execution without settling it, and cancels the heartbeat and the search. The
   * lease of each task that may be replayed is released (it expires now), so the next read on any
   * node takes it over at once, and that takeover counts an attempt; a FAIL-policy task keeps its
   * lease until it expires, and is then failed as lost. A release the store throws on is retried
   * while the lease lasts; one that still fails is logged at WARN, and that lease expires instead.
   * A release waits for a store call its execution is already making, a write or a renewal, which
   * the store's driver and client timeouts bound. Closing a closed runner does nothing.
   */
  @Override
  public void close() {
    if (closed.getAndSet(true)) {
      return;
    }
    renewals.close();
    Heartbeat.Handle searching = search.get();
    if (searching != null) {
      searching.close();
    }
    executions.values().forEach(this::stopAndRelease);
  }

  /**
   * Stops an execution as the runner closes and, unless its task's policy is FAIL, releases its
   * lease. A release that fails is logged at WARN, and the lease expires instead.
   */
  private void stopAndRelease(TaskExecution execution) {
    if (execution.onTakeover() == TakeoverPolicy.FAIL) {
      // The lease is kept until it expires, and the task is then failed as lost.
      execution.stop(Outcome.LEASE_LOST);
      return;
    }
    execution.stop(Outcome.HANDED_OFF);
    String taskId = execution.taskId();
    // A release that still fails must not keep the other executions from being released.
    boolean released =
        StoreRetry.recover(
            () ->
                retry.writeAfterStop(
                    execution,
                    () ->
                        execution.fenced(held -> store.renewLease(taskId, held, releaseOf(held)))),
            e -> {
              if (LOG.isWarnEnabled()) {
                LOG.warn(
                    "Releasing the lease of task {} as node {} closed failed; the lease expires"
                        + " instead",
                    TaskIds.shortId(taskId),
                    settings.nodeId(),
                    e);
              }
              return false;
            });
    if (released && LOG.isDebugEnabled()) {
      LOG.debug(
          "Node {} closed and released the lease of task {}",
          settings.nodeId(),
          TaskIds.shortId(taskId));
    }
  }

  /** Whether an execution of the task is on this node's map, stopped or not. */
  boolean isRunning(String taskId) {
    return executions.containsKey(taskId);
  }

  private void requireOpen() {
    if (closed.get()) {
      throw new IllegalStateException("The task runner is closed");
    }
  }

  /**
   * Whether an execution of the task runs here and was not told to stop. A stopped one may still be
   * on the map while its thread ends; it writes nothing, so it does not hold the task.
   */
  private boolean runsHere(String taskId) {
    TaskExecution execution = executions.get(taskId);
    return execution != null && !execution.stopped();
  }

  /** The work of the task's tool on this node; null, logged at DEBUG, if it is not registered. */
  private TaskWork workOf(TaskRecord read, Function<String, TaskWork> workFor) {
    String tool = read.request().toolName();
    TaskWork work = workFor.apply(tool);
    if (work == null && LOG.isDebugEnabled()) {
      LOG.debug(
          "Task {} runs tool '{}', which is not registered on node {}; nothing of it runs here,"
              + " and a node that has the tool claims it",
          TaskIds.shortId(read.taskId()),
          tool,
          settings.nodeId());
    }
    return work;
  }

  /**
   * Logs a claim of the task: a takeover at INFO, a task waiting for room at DEBUG. A takeover of a
   * lease taken since the read names no previous owner, since the read did not see it.
   */
  private void claimed(TaskRecord read, boolean tookOver, Instant now) {
    String shortId = TaskIds.shortId(read.taskId());
    String tool = read.request().toolName();
    Lease previous = read.lease();
    if (!tookOver) {
      LOG.debug(
          "Task {} (tool '{}') was waiting for room; node {} claimed it",
          shortId,
          tool,
          settings.nodeId());
      return;
    }
    if (previous == null) {
      LOG.info(
          "Task {} (tool '{}') is taken over by node {}: a lease taken since it was read had"
              + " expired",
          shortId,
          tool,
          settings.nodeId());
      return;
    }
    LOG.info(
        "Task {} (tool '{}') is taken over by node {}: the lease of node {} expired {} ms ago",
        shortId,
        tool,
        settings.nodeId(),
        previous.owner(),
        Duration.between(previous.expiresAt(), now).toMillis());
  }

  /**
   * Starts the task a claim or resume made {@code lease} for, on a slot already reserved. {@code
   * read} is the task as the caller read it, and {@code acquire} is that store call; empty if it
   * did not apply. {@code tookOver} tells, from the task the call left, whether it took over an
   * expired lease. {@code onAcquired} runs once the call applied, before the task starts. A
   * takeover of a FAIL-policy task fails it as lost, and one that leaves the task past its attempt
   * limit fails it, instead of starting it. The slot is freed unless an execution takes it.
   */
  private Optional<TaskRecord> launch(
      TaskRecord read,
      Supplier<Optional<TaskRecord>> acquire,
      Lease lease,
      Predicate<TaskRecord> tookOver,
      TaskWork work,
      Consumer<TaskRecord> onAcquired) {
    String taskId = read.taskId();
    boolean handed = false;
    try {
      TaskRecord task = acquired(taskId, acquire, lease).orElse(null);
      if (task == null) {
        return Optional.empty();
      }
      if (tookOver.test(task)) {
        // An execution existed and was lost: a FAIL-policy task does not run again.
        if (task.request().onTakeover() == TakeoverPolicy.FAIL) {
          return Optional.of(lostOnClaim(read, task));
        }
        // Only a takeover of an expired (or released) lease counts an attempt, so only one is
        // checked: a task started without a lease, parked or resumed after input, is never failed
        // by the limit, even one lowered since. The first execution is a start no claim counts,
        // hence the >=.
        if (task.attempts() >= settings.maxAttempts()) {
          return Optional.of(exhausted(task));
        }
      }
      onAcquired.accept(task);
      handed = true;
      // The store applied a lease minted just now, so an execution of the task still mapped here
      // is fenced out: it is replaced.
      begin(task, work, true);
      return Optional.of(task);
    } finally {
      if (!handed) {
        release();
      }
    }
  }

  /**
   * Makes the claim or resume. One that throws may still have applied, its reply lost: the task is
   * read back, and if it is working under {@code lease}, the lease just minted for this call, the
   * call applied and the task is this node's to run. Otherwise the failure escapes and the task is
   * left as it is.
   */
  private Optional<TaskRecord> acquired(
      String taskId, Supplier<Optional<TaskRecord>> acquire, Lease lease) {
    return StoreRetry.recover(
        acquire,
        e -> {
          Optional<TaskRecord> stored =
              StoreRetry.recover(
                  () -> store.get(taskId),
                  readFailure -> {
                    e.addSuppressed(readFailure);
                    throw e;
                  });
          TaskRecord task =
              stored
                  .filter(read -> read.phase().state() == TaskState.WORKING)
                  .filter(read -> lease.equals(read.lease()))
                  .orElseThrow(() -> e);
          if (LOG.isDebugEnabled()) {
            LOG.debug(
                "The claim or resume of task {} threw after the store applied it; it runs on node"
                    + " {}",
                TaskIds.shortId(taskId),
                settings.nodeId());
          }
          return Optional.of(task);
        });
  }

  /**
   * Runs the task on a new thread, on a slot already reserved: the execution frees the slot when it
   * ends, and a start that fails frees it at once.
   *
   * <p>An execution of the task that was told to stop, but whose thread has not ended yet, is
   * replaced on the map; it writes nothing, and its end leaves the new one mapped. With {@code
   * supersede}, set when the store has just applied this execution's fresh lease, any execution of
   * the task on the map is fenced out: it is stopped and replaced.
   *
   * @throws IllegalStateException if the runner is closed or the task is already running here
   */
  private void begin(TaskRecord claimed, TaskWork work, boolean supersede) {
    String taskId = claimed.taskId();
    TaskExecution mapped = null;
    boolean started = false;
    try {
      TaskExecution execution =
          new TaskExecution(
              taskId,
              claimed.request().createdAt().plus(claimed.request().ttl()),
              claimed.lease(),
              claimed.request().onTakeover(),
              threads,
              body -> run(body, claimed, work),
              this::uncaught);
      AtomicReference<TaskExecution> replaced = new AtomicReference<>();
      TaskExecution current =
          executions.compute(
              taskId,
              (id, earlier) -> {
                if (earlier == null || earlier.stopped() || supersede) {
                  replaced.set(earlier);
                  return execution;
                }
                return earlier;
              });
      if (current != execution) {
        throw new IllegalStateException(
            "Task " + TaskIds.shortId(taskId) + " is already running on this node");
      }
      mapped = execution;
      stopReplaced(replaced.get());
      requireOpen();
      execution.start();
      started = true;
    } finally {
      if (!started) {
        if (mapped != null) {
          executions.remove(taskId, mapped);
        }
        release();
      }
    }
  }

  /** Stops an execution of a task that a new one replaced on the map, unless it already stopped. */
  private void stopReplaced(TaskExecution earlier) {
    if (earlier != null && !earlier.stopped()) {
      if (LOG.isDebugEnabled()) {
        LOG.debug(
            "Task {} moved on under a new lease; its earlier execution on node {} stops",
            TaskIds.shortId(earlier.taskId()),
            settings.nodeId());
      }
      earlier.stop();
    }
  }

  /**
   * Fails a task that was stored under this node's lease but could not start, so that it does not
   * wait for a takeover; returns the task as this call left it.
   */
  private TaskRecord orphaned(TaskRecord created, RuntimeException cause) {
    return failClaimed(
        created,
        ErrorCodes.INTERNAL_ERROR_MESSAGE,
        "orphaned",
        () ->
            LOG.warn(
                "Task {} (tool '{}') was created but could not start on node {}; the task failed"
                    + " with \"{}\"",
                TaskIds.shortId(created.taskId()),
                created.request().toolName(),
                settings.nodeId(),
                ErrorCodes.INTERNAL_ERROR_MESSAGE,
                cause));
  }

  /**
   * Fails a task this node has just taken over past {@link TaskSettings#maxAttempts()}, under the
   * claimed lease, instead of running it; returns the task as this call left it. A failure that the
   * store refuses or throws on leaves the task to its lease: once that expires, the next claim
   * finds it past the limit again.
   */
  private TaskRecord exhausted(TaskRecord claimed) {
    return failClaimed(
        claimed,
        EXHAUSTED,
        "past " + MAX_ATTEMPTS,
        () ->
            LOG.warn(
                "Task {} (tool '{}') was taken over for start {}, over {} ({}); the task failed"
                    + " with \"{}\"",
                TaskIds.shortId(claimed.taskId()),
                claimed.request().toolName(),
                claimed.attempts() + 1,
                MAX_ATTEMPTS,
                settings.maxAttempts(),
                EXHAUSTED));
  }

  /**
   * Fails a FAIL-policy task whose claim took over an expired lease: its execution was lost, so it
   * fails as lost under the claimed lease instead of running a second time; returns the task as
   * this call left it. The WARN names the lease the caller's read showed, if it showed one; a lease
   * taken since the read is not named, since the read did not see it. A failure that the store
   * refuses or throws on leaves the task to its lease: once that expires, a read claims it again
   * and fails it as lost.
   */
  private TaskRecord lostOnClaim(TaskRecord read, TaskRecord claimed) {
    Lease previous = read.lease();
    String shortId = TaskIds.shortId(claimed.taskId());
    String tool = claimed.request().toolName();
    return failClaimed(
        claimed,
        LOST,
        "lost",
        () -> {
          // With no lease read, or one claimed and lost again since the read, the lease taken over
          // is not the read's.
          if (previous == null || claimed.attempts() > read.attempts() + 1) {
            LOG.warn(
                "Task {} (tool '{}') was lost: node {} took over a lease taken since it was read,"
                    + " and its takeover policy is FAIL; the task failed with \"{}\"",
                shortId,
                tool,
                settings.nodeId(),
                LOST);
            return;
          }
          LOG.warn(
              "Task {} (tool '{}') was lost: the lease of node {} expired {} ms ago and its"
                  + " takeover policy is FAIL; node {} failed the task with \"{}\"",
              shortId,
              tool,
              previous.owner(),
              Duration.between(previous.expiresAt(), clock.instant()).toMillis(),
              settings.nodeId(),
              LOST);
        });
  }

  /**
   * Fails a task under the lease this node has just claimed, with {@code -32603} and {@code
   * message}, instead of running it; returns the task as this call left it. {@code onFailed} logs a
   * failure that applied; one the store refuses leaves the task as stored, and one it throws on is
   * logged at WARN, naming {@code why}, and leaves the task to its lease.
   */
  private TaskRecord failClaimed(
      TaskRecord claimed, String message, String why, Runnable onFailed) {
    return observeRound(claimed, round -> failClaimed(claimed, message, why, onFailed, round));
  }

  private TaskRecord failClaimed(
      TaskRecord claimed,
      String message,
      String why,
      Runnable onFailed,
      ClewTaskObservationContext round) {
    round.setOutcome(Outcome.LEASE_LOST);
    Instant now = clock.instant();
    String taskId = claimed.taskId();
    JsonNode error = error(ErrorCodes.INTERNAL_ERROR, message, null);
    // Empty once the failure applied; else the task as this call leaves it, to its lease.
    Optional<TaskRecord> notFailed =
        StoreRetry.recover(
            () ->
                store.settle(taskId, claimed.lease(), TaskState.FAILED, error, now)
                    ? Optional.empty()
                    : Optional.of(store.get(taskId).orElse(claimed)),
            e -> {
              if (LOG.isWarnEnabled()) {
                LOG.warn(
                    "Failing task {}, {}, failed; once its lease expires a read takes it over",
                    TaskIds.shortId(taskId),
                    why,
                    e);
              }
              return Optional.of(claimed);
            });
    if (notFailed.isPresent()) {
      return notFailed.get();
    }
    round.setOutcome(Outcome.FAILED);
    onFailed.run();
    // Only this lease could have changed the task since the claim, so this is what is stored.
    return claimed.settle(TaskState.FAILED, error, now);
  }

  /** Takes a slot for one more execution, if this node is under its cap. */
  private boolean reserve() {
    int max = settings.maxRunning();
    return running.getAndUpdate(count -> count < max ? count + 1 : count) < max;
  }

  /** Frees the slot an execution held. */
  private void release() {
    running.decrementAndGet();
  }

  /** A working task whose lease has run out, or that has none, and whose ttl has not. */
  private static boolean abandoned(TaskRecord task, Instant now) {
    Lease lease = task.lease();
    return task.phase().state() == TaskState.WORKING
        && !task.expired(now)
        && (lease == null || lease.expired(now));
  }

  /**
   * A new lease of this node, for a claim, a resume or a create: it ends a lease duration from
   * {@code now}, and its new token tells it from every other claim's lease, this node's in the same
   * millisecond included.
   */
  private Lease newLease(Instant now) {
    return new Lease(settings.nodeId(), now.plus(settings.leaseDuration()), TaskIds.newId());
  }

  /**
   * The renewal of {@code held}: it ends a lease duration from {@code now}, and keeps the token.
   */
  private Lease renewalOf(Lease held, Instant now) {
    return new Lease(held.owner(), now.plus(settings.leaseDuration()), held.token());
  }

  /** The release of {@code held}: it ends now, so it has expired, and it keeps the token. */
  private Lease releaseOf(Lease held) {
    return new Lease(held.owner(), clock.instant(), held.token());
  }

  /** Renews every lease; the failures of one tick are logged once, at WARN. */
  private void beat() {
    int failures = 0;
    TaskExecution firstTask = null;
    RuntimeException firstFailure = null;
    for (TaskExecution execution : executions.values()) {
      if (!execution.stopped()) {
        // One renewal's failure must not keep the other leases from being renewed.
        RuntimeException failure =
            StoreRetry.recover(
                () -> {
                  renew(execution);
                  return null;
                },
                e -> e);
        if (failure != null) {
          failures++;
          if (firstFailure == null) {
            firstTask = execution;
            firstFailure = failure;
          }
        }
      }
    }
    if (firstFailure != null && LOG.isWarnEnabled()) {
      LOG.warn(
          "Renewing the lease of task {} failed ({} failed in this heartbeat); {}",
          TaskIds.shortId(firstTask.taskId()),
          failures,
          afterFailedRenewal(firstTask),
          firstFailure);
    }
  }

  /**
   * Renews the execution's lease; one that finds the task cancelled, expired or under another lease
   * stops the execution. While a write of the execution is in flight the renewal is owed, and the
   * write's thread makes it, by {@link #renewOwed}, before it releases the lock. A renewal whose
   * outcome the store leaves unknown is resolved by {@link #renewed}.
   */
  private void renew(TaskExecution execution) {
    Instant now = clock.instant();
    if (execution.renew(
            held -> renewed(execution, held, renewalOf(held, now)), () -> renewOwed(execution))
        && !execution.expired(now)) {
      return;
    }
    if (LOG.isDebugEnabled()) {
      LOG.debug(
          "Task {} is cancelled, expired or under another lease; stopping it on node {}",
          TaskIds.shortId(execution.taskId()),
          settings.nodeId());
    }
    execution.stop();
  }

  /**
   * Makes a renewal the heartbeat owed an execution whose write held the lock, on the write's
   * thread, as the heartbeat would have: a failure is logged at WARN and the next heartbeat tries
   * again. An execution stopped, or off the map because it is settling, is not renewed.
   */
  private void renewOwed(TaskExecution execution) {
    if (execution.stopped() || executions.get(execution.taskId()) != execution) {
      return;
    }
    // The write this renewal follows applied; a renewal failure is not the write's, so it is left
    // to the next heartbeat, and not thrown into the write.
    StoreRetry.recover(
        () -> {
          renew(execution);
          return null;
        },
        e -> {
          if (LOG.isWarnEnabled()) {
            LOG.warn(
                "Renewing the lease of task {} failed; {}",
                TaskIds.shortId(execution.taskId()),
                afterFailedRenewal(execution),
                e);
          }
          return null;
        });
  }

  /**
   * What follows a renewal that failed: the execution stops if the failure left it unsure whether
   * it still holds the task, and otherwise the next heartbeat tries again.
   */
  private String afterFailedRenewal(TaskExecution execution) {
    return execution.stopped()
        ? "whether it still holds the task could not be confirmed, so it stops on node "
            + settings.nodeId()
        : "the next heartbeat tries again";
  }

  /**
   * Renews {@code held} to {@code next}: {@code next} if the store holds it now, null if the task
   * is no longer this execution's. A renewal that throws may have applied before its reply was
   * lost, so the task is read back: if it is working under {@code held}, the renewal did not apply,
   * and the failure escapes, the lease kept for the next heartbeat; under {@code next}, it applied;
   * under neither, the task is no longer this execution's. A read back that throws too stops the
   * execution, as a refused write does, and the renewal's failure escapes. A renewal that lands
   * after a read back that saw {@code held} leaves the store holding a lease the execution does not
   * know: its next renewal and writes are refused, and it stops, as it would on a lost lease.
   */
  private Lease renewed(TaskExecution execution, Lease held, Lease next) {
    String taskId = execution.taskId();
    return StoreRetry.recover(
        () -> store.renewLease(taskId, held, next) ? next : null,
        e -> readBack(execution, held, next, e));
  }

  /** Resolves a renewal that threw by reading the task back, as {@link #renewed} describes. */
  private Lease readBack(TaskExecution execution, Lease held, Lease next, RuntimeException e) {
    String taskId = execution.taskId();
    Lease stored =
        StoreRetry.recover(
            () ->
                store
                    .get(taskId)
                    .filter(task -> task.phase().state() == TaskState.WORKING)
                    .map(TaskRecord::lease)
                    .orElse(null),
            readFailure -> {
              e.addSuppressed(readFailure);
              execution.stop();
              throw e;
            });
    // Checked first: when the renewal would not move the deadline, held and next are equal, and
    // the store's failure is still reported.
    if (held.equals(stored)) {
      throw e;
    }
    if (next.equals(stored)) {
      if (LOG.isDebugEnabled()) {
        LOG.debug(
            "The renewal of task {} threw after the store applied it", TaskIds.shortId(taskId));
      }
      return next;
    }
    return null;
  }

  private void uncaught(Thread thread, Throwable thrown) {
    LOG.error(
        "Task thread {} ended with {}", thread.getName(), thrown.getClass().getName(), thrown);
  }

  private void run(TaskExecution execution, TaskRecord claimed, TaskWork work) {
    String tool = claimed.request().toolName();
    try (var _ = ClewMdc.forTask(tool, TaskIds.shortId(claimed.taskId()), claimed.executionId())) {
      observeRound(
          claimed,
          round -> {
            if (execution.stopped()) {
              round.setOutcome(execution.stopReason());
            } else {
              runAndSettle(execution, claimed, work, round);
            }
            return null;
          });
    } finally {
      executions.remove(claimed.taskId(), execution);
      release();
    }
  }

  private void runAndSettle(
      TaskExecution execution,
      TaskRecord claimed,
      TaskWork work,
      ClewTaskObservationContext observed) {
    String taskId = claimed.taskId();
    String tool = claimed.request().toolName();
    Round round = null;
    JsonNode result = null;
    RuntimeException thrown = null;
    // An Error leaving the work ends the thread without a settle: run's finally frees the slot and
    // the map entry, and the lease lapses into whatever the task's takeover policy decides.
    try {
      Round created =
          Round.forTask(
              services,
              inputs(claimed),
              settings.maxJournalBytes(),
              journal -> recordJournal(execution, journal));
      round = created;
      // A replay's progress is older than the status already stored, so it is not written.
      TaskSink sink =
          new TaskSink(
              message -> statusMessage(execution, message), execution::stopped, created::replaying);
      // The task ID stands in for a progress token, so every report reaches the sink.
      HandlerContext ctx =
          new HandlerContext(
              TaskIdentity.of(claimed.request()),
              JsonNodeFactory.instance.stringNode(taskId),
              sink,
              "Tool '" + tool + "'",
              services.wire(),
              round,
              true);
      result = work.run(claimed, ctx);
    } catch (RuntimeException e) {
      thrown = e;
    }
    Round ran = round;
    JsonNode returned = result;
    RuntimeException failure = thrown;
    conclude(execution, claimed, () -> outcome(taskId, tool, ran, returned, failure), observed);
  }

  /**
   * Takes the execution off the map, then settles the task unless the execution was stopped, and
   * records how the round ended on {@code observed}.
   */
  private void conclude(
      TaskExecution execution,
      TaskRecord claimed,
      Supplier<Settlement> outcome,
      ClewTaskObservationContext observed) {
    String taskId = claimed.taskId();
    // Leaving the map before settling: only this settle can make the task waiting for input again,
    // so a resume right after it finds the map free, rather than this ending execution to
    // supersede under its fresh lease.
    executions.remove(taskId, execution);
    if (execution.stopped()) {
      if (LOG.isDebugEnabled()) {
        LOG.debug(
            "Task {} was stopped on node {}; its outcome was discarded",
            TaskIds.shortId(taskId),
            settings.nodeId());
      }
      observed.setOutcome(execution.stopReason());
    } else {
      // A work that left its thread interrupted must not fail the store call.
      Thread.interrupted();
      observed.setOutcome(settle(execution, outcome));
    }
  }

  /**
   * Settles the task, retrying a settle the store threw on while the lease lasts; a failure that
   * outlasts the retries is logged, and the lease lapses into a takeover.
   *
   * @return how the round ended: the settled state if the write applied, otherwise why it did not
   */
  private Outcome settle(TaskExecution execution, Supplier<Settlement> outcome) {
    return StoreRetry.recover(
        () -> {
          // Building the outcome writes trees (the pending request, the journal), so it fails here
          // too.
          Settlement settlement = outcome.get();
          boolean applied = retry.write(execution, () -> execution.fenced(settlement.write()));
          return applied ? settlement.outcome() : notSettled(execution);
        },
        e -> {
          if (LOG.isWarnEnabled()) {
            LOG.warn(
                "Settling task {} failed; its lease lapses and the next read takes it over",
                TaskIds.shortId(execution.taskId()),
                e);
          }
          return notSettled(execution);
        });
  }

  /** Why a settle did not apply: the reason the execution stopped, else a lost lease. */
  private static Outcome notSettled(TaskExecution execution) {
    Outcome reason = execution.stopReason();
    return reason == null ? Outcome.LEASE_LOST : reason;
  }

  /** Records, on the request this thread handles, that it moved the task to working. */
  private TaskRecord working(TaskRecord task) {
    services.observations().taskChanged(TaskIds.shortId(task.taskId()));
    return task;
  }

  /**
   * Runs {@code body} inside a {@code clew.task.round.duration} observation of {@code task}; the
   * body records the round's outcome on the context it is given.
   */
  private <T> T observeRound(TaskRecord task, Function<ClewTaskObservationContext, T> body) {
    ClewTaskObservationContext round =
        new ClewTaskObservationContext(
            Kind.ROUND,
            task.request().toolName(),
            TaskIds.shortId(task.taskId()),
            ownerOf(task),
            null);
    return services.observations().task(round).observe(() -> body.apply(round));
  }

  /**
   * The task's owner for its round's observation; null when its stored identity is malformed or is
   * not its owner's, which fails the task before it runs (a store written by something other than
   * clew), so the observation names no one rather than fail the round.
   */
  private static ClewIdentity ownerOf(TaskRecord task) {
    try {
      return TaskIdentity.of(task.request());
    } catch (IllegalStateException _) {
      return null;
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

  /**
   * Writes the round's journal; if the execution no longer holds the task, stops it. A write the
   * store keeps throwing on has an unknown outcome: the execution stops without settling, logged
   * once at WARN, and its lease lapses into a takeover that replays the journal the store holds.
   */
  private void recordJournal(TaskExecution execution, ArrayNode journal) {
    String taskId = execution.taskId();
    String shortId = TaskIds.shortId(taskId);
    if (!execution.stopped()) {
      boolean recorded =
          StoreRetry.recover(
              () ->
                  retry.write(
                      execution,
                      () -> execution.fenced(held -> store.recordJournal(taskId, held, journal))),
              e -> {
                if (execution.stopped()) {
                  // Cancelled, or the lease was lost, while the write was retried: nothing to warn
                  // about.
                  LOG.debug("Task {} stopped while its journal write was retried", shortId);
                } else {
                  execution.abandon();
                  if (LOG.isWarnEnabled()) {
                    LOG.warn(
                        "Recording the journal of task {} failed; it stops on node {}, and once its"
                            + " lease lapses the next read takes it over",
                        shortId,
                        settings.nodeId(),
                        e);
                  }
                }
                throw new IllegalStateException(
                    "Task " + shortId + " could not record its journal", e);
              });
      if (recorded) {
        return;
      }
      execution.abandon();
    }
    throw new IllegalStateException("Task " + shortId + " is no longer held by this execution");
  }

  /**
   * Writes a progress status, without NUL ({@link TaskRecord#storableStatus}), at most once per
   * {@link TaskSettings#statusInterval()}. A store failure drops the update, is logged at WARN, and
   * the task goes on; the failed write counts toward the interval, so an outage is not retried on
   * every report. A refused write does not count: the next report is tried.
   */
  private void statusMessage(TaskExecution execution, String progress) {
    if (execution.stopped()) {
      return;
    }
    String message = TaskRecord.storableStatus(progress);
    Instant now = clock.instant();
    if (!execution.statusDue(now, settings.statusInterval())) {
      return;
    }
    boolean attempted =
        StoreRetry.recover(
            () ->
                execution.fenced(
                    held -> store.reportStatus(execution.taskId(), held, message, now)),
            e -> {
              if (LOG.isWarnEnabled()) {
                LOG.warn(
                    "Writing the status of task {} failed; the report was dropped and the task goes"
                        + " on",
                    TaskIds.shortId(execution.taskId()),
                    e);
              }
              return true;
            });
    if (attempted) {
      execution.statusAttempted(now);
    }
  }

  /**
   * How a settle writes the task.
   *
   * @param write the store write, fenced by the lease it is given
   * @param outcome the round's outcome if the write applies
   */
  private record Settlement(Predicate<Lease> write, Outcome outcome) {}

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
      return failed(taskId, error(protocol), now);
    }
    if (thrown != null) {
      return unexpected(taskId, tool, thrown, now);
    }
    try {
      round.requireFullyReplayed();
    } catch (JsonRpcException diverged) {
      return failed(taskId, error(diverged), now);
    } catch (RuntimeException e) {
      return unexpected(taskId, tool, e, now);
    }
    if (result == null) {
      return unexpected(
          taskId, tool, new IllegalStateException("The task's work returned null"), now);
    }
    return new Settlement(
        held -> store.settle(taskId, held, TaskState.COMPLETED, result, now), Outcome.COMPLETED);
  }

  /**
   * What the round itself decided, whatever else ended the work: a latched failure, an over-cap
   * journal, or a suspension for input. Empty for a round that decided nothing.
   */
  private Optional<Settlement> fromRound(String taskId, String tool, Round round, Instant now) {
    Optional<JsonRpcException> failure = round.failure();
    if (failure.isPresent()) {
      return Optional.of(failed(taskId, error(failure.get()), now));
    }
    if (round.overCap().isPresent()) {
      if (LOG.isWarnEnabled()) {
        LOG.warn(
            "The journal of task {} (tool '{}') is {} bytes, over {} ({} bytes); record smaller"
                + " step results",
            TaskIds.shortId(taskId),
            tool,
            round.overCap().getAsInt(),
            CAP,
            settings.maxJournalBytes());
      }
      return Optional.of(failed(taskId, error(ErrorCodes.INTERNAL_ERROR, OVER_CAP, null), now));
    }
    if (round.suspended()) {
      PendingInput pending = round.pendingInput().orElseThrow();
      JsonNode request = services.wire().valueToTree(pending.request());
      ArrayNode journal = round.journalJson();
      return Optional.of(
          new Settlement(
              held -> store.awaitInput(taskId, held, pending.key(), request, journal, now),
              Outcome.INPUT_REQUIRED));
    }
    return Optional.empty();
  }

  private Settlement failed(String taskId, JsonNode error, Instant now) {
    return new Settlement(
        held -> store.settle(taskId, held, TaskState.FAILED, error, now), Outcome.FAILED);
  }

  private Settlement unexpected(String taskId, String tool, Throwable thrown, Instant now) {
    if (LOG.isWarnEnabled()) {
      LOG.warn(
          "Task {} (tool '{}') failed with {}; the task failed with \"{}\"",
          TaskIds.shortId(taskId),
          tool,
          thrown.getClass().getName(),
          ErrorCodes.INTERNAL_ERROR_MESSAGE,
          thrown);
    }
    return failed(
        taskId, error(ErrorCodes.INTERNAL_ERROR, ErrorCodes.INTERNAL_ERROR_MESSAGE, null), now);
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
