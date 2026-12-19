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
package org.jwcarman.clew.engine.observe;

import io.micrometer.observation.Observation;
import org.jwcarman.clew.api.ClewIdentity;

/**
 * A task execution round, or one executed step, as the engine observes it. A step names the tool,
 * task and owner of the round or request it runs in, as far as they are known.
 *
 * <p>The task is named by its short ID only, never its whole ID, which is the task's bearer
 * capability.
 */
public final class ClewTaskObservationContext extends Observation.Context {

  /** What is observed. */
  public enum Kind {
    /** One task execution round, or one failure of a task by a node that does not run it. */
    ROUND,
    /** One step whose work ran; a replayed step runs nothing and is not observed. */
    STEP
  }

  /** How a round ended. */
  public enum Outcome {
    /** The round settled the task completed. */
    COMPLETED("completed"),
    /** The round settled the task failed. */
    FAILED("failed"),
    /** The round stopped because a {@code tasks/cancel} cancelled the task on this node. */
    CANCELLED("cancelled"),
    /** The round asked the client for input. */
    INPUT_REQUIRED("input_required"),
    /**
     * The round no longer held the task: its lease was lost or replaced, the task was cancelled or
     * expired on another node, or a write it needed did not apply.
     */
    LEASE_LOST("lease_lost"),
    /** The node closed and released the task's lease, so another node takes it over. */
    HANDED_OFF("handed_off");

    private final String value;

    Outcome(String value) {
      this.value = value;
    }

    /** The {@code clew.task.outcome} value. */
    public String value() {
      return value;
    }
  }

  private final Kind kind;
  private final String toolName;
  private final String shortTaskId;
  private final ClewIdentity owner;
  private final String stepName;
  private Outcome outcome;

  /**
   * Creates the context.
   *
   * @param kind a round or a step
   * @param toolName the tool; null if unknown
   * @param shortTaskId the task's short ID; null outside a task
   * @param owner the task's owner, or the caller of the request; null if unknown
   * @param stepName the step's name; null for a round
   */
  public ClewTaskObservationContext(
      Kind kind, String toolName, String shortTaskId, ClewIdentity owner, String stepName) {
    this.kind = kind;
    this.toolName = toolName;
    this.shortTaskId = shortTaskId;
    this.owner = owner;
    this.stepName = stepName;
  }

  /** A round or a step. */
  public Kind getKind() {
    return kind;
  }

  /** The tool; null if unknown. */
  public String getToolName() {
    return toolName;
  }

  /** The task's short ID; null outside a task. */
  public String getShortTaskId() {
    return shortTaskId;
  }

  /** The task's owner, or the caller of the request; null if unknown. */
  public ClewIdentity getOwner() {
    return owner;
  }

  /** The step's name; null for a round. */
  public String getStepName() {
    return stepName;
  }

  /** How the round ended; null for a step, or a round still running. */
  public Outcome getOutcome() {
    return outcome;
  }

  /** Records how the round ended. */
  public void setOutcome(Outcome outcome) {
    this.outcome = outcome;
  }
}
