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
import java.util.Objects;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * The durable state of one task. Immutable: every change returns a copy, and a transition that does
 * not apply returns the same instance.
 *
 * <p>The JSON trees it holds (arguments, journal, outcome and the rest) are shared between copies,
 * not deep-copied, so they must never be mutated. A change builds a new tree.
 *
 * <p>Construction: a store builds this record through {@link #builder()}, the stable construction
 * path, which checks what the constructor checks. The canonical constructor is not part of the
 * store contract: it may gain components after 1.0. A component added then has a default in the
 * builder (null or zero), so a store that never sets it keeps compiling and building.
 *
 * @param taskId the task's ID, its bearer capability
 * @param executionId the ID of the task's execution
 * @param request the facts fixed when the task was created
 * @param phase the task's state, status message, last update and outcome
 * @param journal the journal of the task's replayable steps
 * @param input the input the task waits on or was resumed with, or null for none
 * @param lease the lease of the node that runs the task, or null for none
 * @param attempts how many times the task was started again after it had run: each {@linkplain
 *     #claim claim} that replaces an expired lease counts, a lease a crash left or one a node
 *     shutting down {@linkplain TaskStore#releaseLease released}; a claim of a task with no lease
 *     (parked and never started, or resumed after input with no lease) does not; never negative
 */
public record TaskRecord(
    String taskId,
    String executionId,
    TaskRequest request,
    TaskPhase phase,
    ArrayNode journal,
    TaskInput input,
    Lease lease,
    int attempts) {

  /**
   * Creates a record; the IDs, request, phase and journal are required.
   *
   * @throws IllegalArgumentException if {@code attempts} is negative
   */
  public TaskRecord {
    Objects.requireNonNull(taskId, "taskId");
    Objects.requireNonNull(executionId, "executionId");
    Objects.requireNonNull(request, "request");
    Objects.requireNonNull(phase, "phase");
    Objects.requireNonNull(journal, "journal");
    if (attempts < 0) {
      throw new IllegalArgumentException("attempts must not be negative, but was " + attempts);
    }
  }

  /**
   * Returns a new working record, created at the request's creation time, with no lease and no
   * attempts.
   */
  public static TaskRecord of(
      String taskId, String executionId, TaskRequest request, ArrayNode journal) {
    TaskPhase working = new TaskPhase(TaskState.WORKING, null, request.createdAt(), null);
    return new TaskRecord(taskId, executionId, request, working, journal, null, null, 0);
  }

  /** Returns a copy with the given phase. */
  public TaskRecord withPhase(TaskPhase newPhase) {
    return new TaskRecord(taskId, executionId, request, newPhase, journal, input, lease, attempts);
  }

  /** Returns a copy with the given journal. */
  public TaskRecord withJournal(ArrayNode newJournal) {
    return new TaskRecord(taskId, executionId, request, phase, newJournal, input, lease, attempts);
  }

  /** Returns a copy with the given input state, or none. */
  public TaskRecord withInput(TaskInput newInput) {
    return new TaskRecord(taskId, executionId, request, phase, journal, newInput, lease, attempts);
  }

  /** Returns a copy with the given lease, or none. */
  public TaskRecord withLease(Lease newLease) {
    return new TaskRecord(taskId, executionId, request, phase, journal, input, newLease, attempts);
  }

  /** Returns a copy with the given number of attempts. */
  public TaskRecord withAttempts(int newAttempts) {
    return new TaskRecord(taskId, executionId, request, phase, journal, input, lease, newAttempts);
  }

  /** Returns true once the task's time to live has run out. */
  public boolean expired(Instant now) {
    return !now.isBefore(request.createdAt().plus(request.ttl()));
  }

  /**
   * Settles as completed (a tool result) or failed (a JSON-RPC error) and releases the lease. A
   * completed task keeps its status message; a failed one takes its error's ({@link
   * #failedStatus}).
   */
  public TaskRecord settle(TaskState state, JsonNode resultOrError, Instant now) {
    Objects.requireNonNull(state, "state");
    if (state != TaskState.COMPLETED && state != TaskState.FAILED) {
      throw new IllegalArgumentException("Cannot settle as " + state.wireName());
    }
    if (phase.state().terminal()) {
      return this;
    }
    String status = state == TaskState.FAILED ? failedStatus(resultOrError) : phase.statusMessage();
    return ended(new TaskPhase(state, status, now, resultOrError));
  }

  /**
   * Returns the status message of a task that failed with {@code error}: the error's {@code
   * message} when it is a string, without NUL characters ({@link #storableStatus}), or null for
   * none. The error itself is kept whole.
   *
   * @param error the JSON-RPC error object, or null
   * @return the error's message, or null
   */
  public static String failedStatus(JsonNode error) {
    JsonNode message = error == null ? null : error.get("message");
    return message != null && message.isString() ? storableStatus(message.asString()) : null;
  }

  /**
   * Returns a status message as the engine hands it to a store: with every NUL character (U+0000)
   * stripped, since PostgreSQL text cannot hold one. Every other character is kept.
   *
   * @param message the status message, or null
   * @return the message without NUL, or null
   */
  public static String storableStatus(String message) {
    return message == null || message.indexOf('\u0000') < 0
        ? message
        : message.replace("\u0000", "");
  }

  /** Cancels the task and releases the lease. */
  public TaskRecord cancel(Instant now) {
    if (phase.state().terminal()) {
      return this;
    }
    return ended(new TaskPhase(TaskState.CANCELLED, phase.statusMessage(), now, null));
  }

  /** Stops for input: records the pending request and the journal, and releases the lease. */
  public TaskRecord awaitInput(
      String key, JsonNode pendingRequest, ArrayNode newJournal, Instant now) {
    if (phase.state().terminal()) {
      return this;
    }
    TaskPhase waiting = new TaskPhase(TaskState.INPUT_REQUIRED, phase.statusMessage(), now, null);
    return new TaskRecord(
        taskId,
        executionId,
        request,
        waiting,
        newJournal,
        new TaskInput(key, pendingRequest, null),
        null,
        attempts);
  }

  /**
   * Resumes from {@code INPUT_REQUIRED} when the responses answer the pending key, keeping only
   * that key's response; any other record comes back unchanged.
   */
  public TaskRecord resume(JsonNode inputResponses, Lease newLease, Instant now) {
    if (phase.state() != TaskState.INPUT_REQUIRED
        || input == null
        || inputResponses == null
        || !inputResponses.has(input.pendingKey())) {
      return this;
    }
    TaskPhase working = new TaskPhase(TaskState.WORKING, phase.statusMessage(), now, null);
    // Only the answer to the pending key is kept; other keys are not outstanding and are dropped.
    ObjectNode kept = JsonNodeFactory.instance.objectNode();
    kept.set(input.pendingKey(), inputResponses.get(input.pendingKey()));
    TaskInput answered = new TaskInput(input.pendingKey(), input.pendingRequest(), kept);
    return new TaskRecord(
        taskId, executionId, request, working, journal, answered, newLease, attempts);
  }

  /**
   * Takes the lease of a working task that has none, or whose lease has expired. Replacing an
   * expired lease counts one more attempt; taking a task with no lease counts none.
   */
  public TaskRecord claim(Lease newLease, Instant now) {
    if (phase.state() != TaskState.WORKING || (lease != null && !lease.expired(now))) {
      return this;
    }
    TaskPhase touched = new TaskPhase(TaskState.WORKING, phase.statusMessage(), now, null);
    return new TaskRecord(
        taskId,
        executionId,
        request,
        touched,
        journal,
        input,
        newLease,
        lease == null ? attempts : attempts + 1);
  }

  private TaskRecord ended(TaskPhase endPhase) {
    return new TaskRecord(taskId, executionId, request, endPhase, journal, null, null, attempts);
  }

  /**
   * Returns a builder of a {@code TaskRecord}, the stable way for a store to construct one.
   *
   * @return a new builder
   */
  public static Builder builder() {
    return new Builder();
  }

  /**
   * Returns a builder that starts from this record's components.
   *
   * @return a new builder holding this record's components
   */
  public Builder toBuilder() {
    return new Builder()
        .taskId(taskId)
        .executionId(executionId)
        .request(request)
        .phase(phase)
        .journal(journal)
        .input(input)
        .lease(lease)
        .attempts(attempts);
  }

  /**
   * Builds a {@link TaskRecord}. {@link #build()} checks what the constructor checks. A component
   * left unset is null, or zero for a number.
   */
  public static final class Builder {

    private String taskId;
    private String executionId;
    private TaskRequest request;
    private TaskPhase phase;
    private ArrayNode journal;
    private TaskInput input;
    private Lease lease;
    private int attempts;

    private Builder() {}

    /**
     * Sets the task's ID; required.
     *
     * @param taskId the value
     * @return this builder
     */
    public Builder taskId(String taskId) {
      this.taskId = taskId;
      return this;
    }

    /**
     * Sets the ID of the task's execution; required.
     *
     * @param executionId the value
     * @return this builder
     */
    public Builder executionId(String executionId) {
      this.executionId = executionId;
      return this;
    }

    /**
     * Sets the facts fixed when the task was created; required.
     *
     * @param request the value
     * @return this builder
     */
    public Builder request(TaskRequest request) {
      this.request = request;
      return this;
    }

    /**
     * Sets the task's phase; required.
     *
     * @param phase the value
     * @return this builder
     */
    public Builder phase(TaskPhase phase) {
      this.phase = phase;
      return this;
    }

    /**
     * Sets the journal of the task's replayable steps; required.
     *
     * @param journal the value
     * @return this builder
     */
    public Builder journal(ArrayNode journal) {
      this.journal = journal;
      return this;
    }

    /**
     * Sets the input the task waits on or was resumed with; null, the default, for none.
     *
     * @param input the value
     * @return this builder
     */
    public Builder input(TaskInput input) {
      this.input = input;
      return this;
    }

    /**
     * Sets the lease of the node that runs the task; null, the default, for none.
     *
     * @param lease the value
     * @return this builder
     */
    public Builder lease(Lease lease) {
      this.lease = lease;
      return this;
    }

    /**
     * Sets how many times the task was started again after it had run; 0 by default.
     *
     * @param attempts the value
     * @return this builder
     */
    public Builder attempts(int attempts) {
      this.attempts = attempts;
      return this;
    }

    /**
     * Builds the {@code TaskRecord}, checking what its constructor checks.
     *
     * @return the {@code TaskRecord}
     */
    public TaskRecord build() {
      return new TaskRecord(taskId, executionId, request, phase, journal, input, lease, attempts);
    }
  }
}
