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
import java.util.List;
import java.util.Optional;
import org.jwcarman.clew.api.tool.TakeoverPolicy;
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
 * <p>Some guards compare a stored lease with a given one. Leases compare by content: owner,
 * deadline to the millisecond, and token. The {@code now} an operation is given is what it stamps
 * as the phase's {@code lastUpdatedAt} and, where the guard says so, what it judges expiry by: a
 * task has expired once {@code now} reaches its creation time plus its ttl ({@link
 * TaskRecord#expired}). The store keeps no clock of its own.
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
 * <p>Failure: an operation may throw any {@link RuntimeException} when its backend fails, and clew
 * then treats the operation's outcome as unknown. A write under the lease is retried while the
 * lease lasts; a claim, resume or lease renewal is read back to learn whether it applied; a status
 * report is dropped; anything else still unknown is left to the lease, which lapses into a
 * takeover. A failure where clew can do none of these, such as a {@link #get}, fails the request.
 *
 * <p>The names of {@link TaskState} and {@link TakeoverPolicy} are stored, so they are frozen: a
 * store may keep them as text.
 *
 * <p>Evolution: this interface gains no abstract method after 1.0. An operation added later arrives
 * as a {@code default} method that either keeps the behaviour stores have today or throws {@link
 * UnsupportedOperationException}, so a store written against an earlier version keeps compiling and
 * keeps working.
 *
 * <p>The wide records a store builds, {@link TaskRecord}, {@link TaskRequest}, {@link TaskPhase}
 * and {@link TaskInput}, are built through their builders ({@code TaskRecord.builder()} and the
 * rest), the stable construction path; each builder checks what its record's constructor checks.
 * Their canonical constructors are not part of this contract: after 1.0 such a record may gain a
 * component, which a store that decodes through the constructor would no longer compile against. A
 * component added then has a builder default (null or zero), so a store that never sets it keeps
 * compiling and building, and reads the default back for its tasks; data a store need not know
 * about can travel in the request's {@linkplain TaskRequest#attributes attributes} instead, which
 * every store keeps untouched. {@link Lease} and {@link ActiveCounts} are built through their
 * constructors.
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
   * Returns the task as stored, or empty if there is none. Expiry is not checked: a task past its
   * ttl is returned until the store deletes it, so the caller judges expiry ({@link
   * TaskRecord#expired}). A backend that expires keys by itself (Redis) may have deleted it
   * already. {@link #resume} and {@link #cancel} refuse an expired task by the {@code now} they are
   * given.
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
   * an expired lease (its execution crashed, outlived its lease, or was released: {@linkplain
   * #renewLease renewed} to a deadline of now), and stays as it is if it held none (it was parked
   * and never started, or resumed after an input round with no lease). The status message, journal
   * and input are kept. This is {@link TaskRecord#claim}.
   *
   * @param taskId the task
   * @param lease the new lease
   * @param now when the claim happens
   * @return the task after the claim, if the guard held
   */
  Optional<TaskRecord> claim(String taskId, Lease lease, Instant now);

  /**
   * Renews the lease of a running task.
   *
   * <p>Guard: the task is {@code WORKING} and its lease is {@code held}. Expiry is not checked.
   * Effect: the lease becomes {@code next}. Nothing else changes, not even {@code lastUpdatedAt}.
   *
   * <p>A node shutting down gracefully releases a lease by renewing it to the same owner and a
   * deadline of now: the lease has then expired, so any node {@linkplain #claim claims} the task at
   * once, and that claim, a takeover of an expired lease, counts an attempt.
   *
   * @param taskId the task
   * @param held the lease the caller runs under
   * @param next the renewed lease
   * @return whether the guard held and the lease was renewed
   */
  boolean renewLease(String taskId, Lease held, Lease next);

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

  /**
   * Finds abandoned tasks: those that {@link #claim} would accept at {@code now}, being {@code
   * WORKING}, not expired, and holding no lease or one that has expired. Every node asks regularly,
   * so that a task whose node was lost goes on though no client reads it. Which tasks are returned
   * when there are more than {@code limit} is up to the store. The answer is a snapshot, and may
   * name a task that another node claims first; nothing about any task changes.
   *
   * @param now the time to judge leases and expiry by
   * @param limit the most tasks to return; at least 1
   * @return the IDs of the abandoned tasks, at most {@code limit}; empty if there are none
   */
  List<String> abandoned(Instant now, int limit);
}
