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
import java.util.Optional;
import org.jwcarman.clew.api.TakeoverPolicy;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;

/**
 * Where tasks live. Every change is one typed operation with a guard: the store checks the guard
 * and applies the effect as one atomic step, or changes nothing. A backend can therefore implement
 * each operation as a single conditional write, with no read-modify-write loop.
 *
 * <p>Each operation names exactly the parts of the record it changes; every other part stays as
 * stored. An operation on a task the store does not hold changes nothing, and reports that, as a
 * failed guard does. {@link #create} must be visible to the next {@link #get}.
 *
 * <p>Some guards compare a stored lease with a given one. Leases compare by content, owner and
 * deadline, to the millisecond. The {@code now} an operation is given is what it stamps as the
 * phase's {@code lastUpdatedAt} and, where the guard says so, what it judges expiry by: a task has
 * expired once {@code now} reaches its creation time plus its ttl ({@link TaskRecord#expired}). The
 * store keeps no clock of its own for these.
 *
 * <p>The store never mutates a JSON tree it is given or hands back. A record it returns is the
 * stored state, so compare content, never identity: a durable store returns decoded trees. The
 * request's {@linkplain TaskRequest#attributes attributes} are stored and returned untouched; the
 * store never reads them. They hold caller data (the creator's identity, claims included, under
 * {@code identity}), so they sit in the store in plain text until the task expires.
 *
 * <p>A task's owner is an opaque key: a store compares it exactly, character for character (no case
 * folding, trimming or accent folding), and null, the anonymous owner, matches only null.
 *
 * <p>The names of {@link TaskState} and {@link TakeoverPolicy} are stored, so they are frozen: a
 * store may keep them as text.
 *
 * <p>Evolution: this interface gains no abstract method after 1.0. An operation added later arrives
 * as a {@code default} method that either keeps the behaviour stores have today or throws {@link
 * UnsupportedOperationException}, so a store written against an earlier version keeps compiling and
 * keeps working.
 *
 * <p>The records a store builds, {@link TaskRecord}, {@link TaskRequest}, {@link TaskPhase}, {@link
 * TaskInput}, {@link Lease} and {@link ActiveCounts}, are built through their builders ({@code
 * TaskRecord.builder()} and the rest), the stable construction path; each builder checks what its
 * record's constructor checks. The canonical constructors are not part of this contract: after 1.0
 * a record may gain a component, which a store that decodes through the constructor would no longer
 * compile against. A component added then has a builder default (null or zero), so a store that
 * never sets it keeps compiling and building, and reads the default back for its tasks; data a
 * store need not know about can travel in the request's {@linkplain TaskRequest#attributes
 * attributes} instead, which every store keeps untouched.
 */
public interface TaskStore {

  /**
   * Stores a new task and returns it.
   *
   * <p>Guard: no task with that ID exists. Effect: the task is stored as given.
   *
   * @param initial the task
   * @return the task as given
   * @throws IllegalStateException {@code "Task already exists: <short id>"} if a task with that ID
   *     exists; the message names the task by its {@linkplain TaskIds#shortId short ID} only, since
   *     the whole ID is the task's bearer capability
   */
  TaskRecord create(TaskRecord initial);

  /**
   * Returns the task, or empty if there is none. A task that has expired reads as absent: the store
   * judges that by the clock it was built with, the application's clock (this is the one read that
   * is given no {@code now}), so a task past its ttl is gone to every read whether or not it has
   * been deleted yet. {@link #resume} and {@link #cancel} refuse an expired task by the {@code now}
   * they are given.
   *
   * @param taskId the task
   * @return the stored task, if any
   */
  Optional<TaskRecord> get(String taskId);

  /**
   * Takes the lease of an abandoned task.
   *
   * <p>Guard: the task is {@code WORKING}, has not expired at {@code now}, and holds no lease or
   * one that has expired at {@code now}. Effect: the lease becomes {@code lease}, the phase's
   * {@code lastUpdatedAt} becomes {@code now}, and {@code attempts} grows by one if the task held
   * an expired lease (its execution crashed, outlived its lease, or was {@linkplain #releaseLease
   * released}), and stays as it is if it held none (it was parked and never started, or resumed
   * after an input round with no lease). The status message, journal and input are kept. This is
   * {@link TaskRecord#claim}.
   *
   * @param taskId the task
   * @param lease the new lease
   * @param now when the claim happens
   * @return the task after the claim, if the guard held
   */
  Optional<TaskRecord> claim(String taskId, Lease lease, Instant now);

  /**
   * Fails a task whose execution was lost.
   *
   * <p>Guard: the task is {@code WORKING}, has not expired at {@code now}, and holds a lease that
   * has expired at {@code now}. A task with no lease is waiting for a node to run it, not lost, so
   * it is not failed. Effect: the state becomes {@code FAILED} with {@code error} as the outcome
   * and {@code lastUpdatedAt} {@code now}; the status message becomes the error's message ({@link
   * TaskRecord#failedStatus}); the journal is kept, and the input and the lease are cleared. This
   * is {@link TaskRecord#settle} with {@code FAILED}.
   *
   * @param taskId the task
   * @param error the JSON-RPC error the task fails with
   * @param now when the task fails
   * @return the task after it failed, if the guard held
   */
  Optional<TaskRecord> failAbandoned(String taskId, JsonNode error, Instant now);

  /**
   * Renews the lease of a running task.
   *
   * <p>Guard: the task is {@code WORKING} and its lease is {@code held}. Expiry is not checked.
   * Effect: the lease becomes {@code next}. Nothing else changes, not even {@code lastUpdatedAt}.
   *
   * @param taskId the task
   * @param held the lease the caller runs under
   * @param next the renewed lease
   * @return whether the guard held and the lease was renewed
   */
  boolean renewLease(String taskId, Lease held, Lease next);

  /**
   * Releases the lease of a running task, so that any node may {@linkplain #claim claim} it at
   * once: a node shutting down gracefully hands its tasks over without waiting for the leases to
   * expire.
   *
   * <p>Guard: the task is {@code WORKING} and its lease is {@code held}. Expiry is not checked:
   * neither the lease's deadline nor the task's ttl. Effect: the lease's deadline becomes {@code
   * now}, its owner kept, so the lease has expired: any node claims the task at once, and that
   * claim, a takeover of an expired lease, counts an attempt. A task whose execution ends its node
   * gracefully, time after time, is therefore capped like one that crashes it. Nothing else
   * changes, not even {@code lastUpdatedAt}; a task past its ttl is released like any other, if the
   * store still holds it, and its ttl is not extended.
   *
   * @param taskId the task
   * @param held the lease the caller runs under
   * @param now when the release happens: the released lease's deadline
   * @return whether the guard held and the lease was released
   */
  boolean releaseLease(String taskId, Lease held, Instant now);

  /**
   * Records the journal of a running task.
   *
   * <p>Guard: the task is {@code WORKING} and its lease is {@code held}. Expiry is not checked.
   * Effect: the journal becomes {@code journal}. Nothing else changes.
   *
   * @param taskId the task
   * @param held the lease the caller runs under
   * @param journal the whole journal
   * @return whether the guard held and the journal was written
   */
  boolean recordJournal(String taskId, Lease held, ArrayNode journal);

  /**
   * Reports the status of a running task.
   *
   * <p>Guard: the task is {@code WORKING} and its lease is {@code held}. Expiry is not checked.
   * Effect: the status message becomes {@code message} (none if null), and {@code lastUpdatedAt}
   * becomes {@code now}. The state stays {@code WORKING}.
   *
   * @param taskId the task
   * @param held the lease the caller runs under
   * @param message the status message, or null for none
   * @param now when the status was reported
   * @return whether the guard held and the status was written
   */
  boolean reportStatus(String taskId, Lease held, String message, Instant now);

  /**
   * Settles a running task as completed or failed, and releases its lease.
   *
   * <p>Guard: the task is {@code WORKING} and its lease is {@code held}. Expiry is not checked.
   * Effect: the state becomes {@code state} with {@code outcome} and {@code lastUpdatedAt} {@code
   * now}; a completed task keeps its status message, and a failed one's becomes the error's message
   * ({@link TaskRecord#failedStatus}); the journal is kept, and the input and the lease are
   * cleared. This is {@link TaskRecord#settle}.
   *
   * @param taskId the task
   * @param held the lease the caller runs under
   * @param state {@code COMPLETED} or {@code FAILED}
   * @param outcome the tool result when completed, the JSON-RPC error when failed
   * @param now when the task settles
   * @return whether the guard held and the task settled
   * @throws IllegalArgumentException if {@code state} is neither {@code COMPLETED} nor {@code
   *     FAILED}, whatever the task's state
   */
  boolean settle(String taskId, Lease held, TaskState state, JsonNode outcome, Instant now);

  /**
   * Stops a running task to wait for input, and releases its lease.
   *
   * <p>Guard: the task is {@code WORKING} and its lease is {@code held}. Expiry is not checked.
   * Effect: the state becomes {@code INPUT_REQUIRED} with {@code lastUpdatedAt} {@code now}; the
   * status message is kept; the journal becomes {@code journal}; the input becomes {@code key} and
   * {@code pendingRequest} with no responses; the lease is cleared. This is {@link
   * TaskRecord#awaitInput}.
   *
   * @param taskId the task
   * @param held the lease the caller runs under
   * @param key the key the input is pending under
   * @param pendingRequest the request the client is asked to answer
   * @param journal the whole journal
   * @param now when the task stops
   * @return whether the guard held and the task now waits for input
   */
  boolean awaitInput(
      String taskId,
      Lease held,
      String key,
      JsonNode pendingRequest,
      ArrayNode journal,
      Instant now);

  /**
   * Resumes a task waiting for input with the client's answer, under a new lease or none.
   *
   * <p>Guard: the task is {@code INPUT_REQUIRED}, has an input pending, belongs to {@code owner}
   * (null matches only a task with no owner), has not expired at {@code now}, and {@code
   * inputResponses} has a member named by the pending key. Effect: the state becomes {@code
   * WORKING} with {@code lastUpdatedAt} {@code now}; the status message and journal are kept; the
   * input keeps its key and request, and its responses become an object holding only the pending
   * key's member; the lease becomes {@code lease}. This is {@link TaskRecord#resume}.
   *
   * @param taskId the task
   * @param owner the caller's owner key, or null for anonymous
   * @param inputResponses the client's {@code inputResponses} object
   * @param lease the new lease, or null for none: the task then waits for a node to claim it
   * @param now when the task resumes
   * @return the task after it resumed, if the guard held
   */
  Optional<TaskRecord> resume(
      String taskId, String owner, JsonNode inputResponses, Lease lease, Instant now);

  /**
   * Cancels a task.
   *
   * <p>Guard: the task is not terminal, belongs to {@code owner} (null matches only a task with no
   * owner), and has not expired at {@code now}. Effect: the state becomes {@code CANCELLED} with
   * {@code lastUpdatedAt} {@code now}; the status message and journal are kept; the input and the
   * lease are cleared. This is {@link TaskRecord#cancel}.
   *
   * @param taskId the task
   * @param owner the caller's owner key, or null for anonymous
   * @param now when the task is cancelled
   * @return whether the guard held and the task was cancelled
   */
  boolean cancel(String taskId, String owner, Instant now);

  /**
   * Counts the active tasks: those that are neither terminal ({@code WORKING} or {@code
   * INPUT_REQUIRED}) nor expired at {@code now}. The engine checks the active-task caps with it
   * before it creates a task.
   *
   * <p>The owner's count holds only the tasks whose owner is {@code owner}, compared exactly as
   * {@link #resume} and {@link #cancel} compare it (null counts the anonymous tasks, as one owner).
   * Both counts are read together, so the owner's never exceeds the total. The counts are a
   * snapshot: a create that races the count may or may not be in it. The engine adds the creates it
   * has in flight on this node to the counts, so only creates on other nodes can race it unseen.
   * The engine holds no lock across this call. Nothing about any task changes, though a store may
   * drop bookkeeping of tasks that have expired at {@code now}.
   *
   * @param owner the owner whose tasks are counted, or null for the anonymous ones
   * @param now the time to judge expiry by
   * @return the owner's and the total count of active tasks
   */
  ActiveCounts countActive(String owner, Instant now);
}
