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
}
