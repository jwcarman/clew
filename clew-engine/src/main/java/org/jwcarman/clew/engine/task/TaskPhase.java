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
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import tools.jackson.databind.JsonNode;

/**
 * Where a task is in its lifecycle. The outcome is the {@code CallToolResult} tree when completed,
 * the JSON-RPC error tree when failed, and null otherwise.
 *
 * <p>Construction: a store builds this record through {@link #builder()}, the stable construction
 * path, which checks what the constructor checks. The canonical constructor is not part of the
 * store contract: it may gain components after 1.0. A component added then has a default in the
 * builder (null), so a store that never sets it keeps compiling and building.
 */
public record TaskPhase(
    TaskState state, String statusMessage, Instant lastUpdatedAt, JsonNode outcome) {

  /** Creates a phase, requiring an outcome exactly when the state is completed or failed. */
  public TaskPhase {
    Objects.requireNonNull(state, "state");
    Objects.requireNonNull(lastUpdatedAt, "lastUpdatedAt");
    lastUpdatedAt = lastUpdatedAt.truncatedTo(ChronoUnit.MILLIS);
    boolean carriesOutcome = state == TaskState.COMPLETED || state == TaskState.FAILED;
    if (carriesOutcome && outcome == null) {
      throw new IllegalArgumentException("A " + state.wireName() + " task needs an outcome");
    }
    if (!carriesOutcome && outcome != null) {
      throw new IllegalArgumentException("A " + state.wireName() + " task cannot have an outcome");
    }
  }

  /**
   * Returns a builder of a {@code TaskPhase}, the stable way for a store to construct one.
   *
   * @return a new builder
   */
  public static Builder builder() {
    return new Builder();
  }

  /**
   * Builds a {@link TaskPhase}. {@link #build()} checks what the constructor checks. A component
   * left unset is null, or zero for a number.
   */
  public static final class Builder {

    private TaskState state;
    private String statusMessage;
    private Instant lastUpdatedAt;
    private JsonNode outcome;

    private Builder() {}

    /**
     * Sets the task's state; required.
     *
     * @param state the value
     * @return this builder
     */
    public Builder state(TaskState state) {
      this.state = state;
      return this;
    }

    /**
     * Sets the status message; null, the default, for none.
     *
     * @param statusMessage the value
     * @return this builder
     */
    public Builder statusMessage(String statusMessage) {
      this.statusMessage = statusMessage;
      return this;
    }

    /**
     * Sets when the phase last changed; required.
     *
     * @param lastUpdatedAt the value
     * @return this builder
     */
    public Builder lastUpdatedAt(Instant lastUpdatedAt) {
      this.lastUpdatedAt = lastUpdatedAt;
      return this;
    }

    /**
     * Sets the result or error of a settled task; null, the default, otherwise.
     *
     * @param outcome the value
     * @return this builder
     */
    public Builder outcome(JsonNode outcome) {
      this.outcome = outcome;
      return this;
    }

    /**
     * Builds the {@code TaskPhase}, checking what its constructor checks.
     *
     * @return the {@code TaskPhase}
     */
    public TaskPhase build() {
      return new TaskPhase(state, statusMessage, lastUpdatedAt, outcome);
    }
  }
}
