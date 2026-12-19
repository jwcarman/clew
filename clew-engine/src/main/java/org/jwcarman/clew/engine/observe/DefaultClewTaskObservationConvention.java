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

import io.micrometer.common.KeyValue;
import io.micrometer.common.KeyValues;
import org.jwcarman.clew.engine.observe.ClewTaskObservationContext.Kind;
import org.jwcarman.clew.engine.observe.ClewTaskObservationContext.Outcome;

/**
 * The names and keys of task observations: {@value #ROUND} for a round, {@value #STEP} for an
 * executed step.
 *
 * <p>The engine names each observation by its kind when it creates it, so this convention leaves
 * {@link #getName()} null; a convention that returns a name renames both kinds.
 *
 * <p>The low-cardinality keys are {@code gen_ai.tool.name} and {@code clew.task.outcome}, on both
 * kinds; each is always present, with {@code none} where it does not apply (a step's outcome is
 * always {@code none}). The task's short ID and the step's name are high-cardinality keys, for
 * spans only.
 */
public class DefaultClewTaskObservationConvention implements ClewTaskObservationConvention {

  /** The name of a round's observation. */
  public static final String ROUND = "clew.task.round";

  /** The name of an executed step's observation. */
  public static final String STEP = "clew.step";

  /** {@code gen_ai.tool.name}: the task's tool, or none. */
  public static final String TOOL_NAME = DefaultClewRequestObservationConvention.TOOL_NAME;

  /** {@code clew.task.outcome}: how a round ended, or none while it runs. */
  public static final String OUTCOME = "clew.task.outcome";

  /** {@code clew.task.id}: the task's short ID, high cardinality. */
  public static final String TASK_ID = DefaultClewRequestObservationConvention.TASK_ID;

  /** {@code clew.step.name}: the step's name, high cardinality. */
  public static final String STEP_NAME = "clew.step.name";

  private static final String NONE = DefaultClewRequestObservationConvention.NONE;
  private static final KeyValue NO_TOOL = KeyValue.of(TOOL_NAME, NONE);
  private static final KeyValue NO_OUTCOME = KeyValue.of(OUTCOME, NONE);

  /**
   * Returns the name of an observation of {@code kind}: {@value #ROUND} or {@value #STEP}.
   *
   * @param kind a round or a step
   */
  public static String nameOf(Kind kind) {
    return kind == Kind.STEP ? STEP : ROUND;
  }

  @Override
  public KeyValues getLowCardinalityKeyValues(ClewTaskObservationContext context) {
    String tool = context.getToolName();
    KeyValue toolName = tool == null ? NO_TOOL : KeyValue.of(TOOL_NAME, tool);
    // A step has no outcome, but keeps the key: a convention that names both kinds alike must give
    // one name one set of keys, as Prometheus requires.
    Outcome outcome = context.getOutcome();
    return KeyValues.of(
        toolName, outcome == null ? NO_OUTCOME : KeyValue.of(OUTCOME, outcome.value()));
  }

  @Override
  public KeyValues getHighCardinalityKeyValues(ClewTaskObservationContext context) {
    KeyValues values = KeyValues.empty();
    if (context.getShortTaskId() != null) {
      values = values.and(TASK_ID, context.getShortTaskId());
    }
    if (context.getStepName() != null) {
      values = values.and(STEP_NAME, context.getStepName());
    }
    return values;
  }
}
