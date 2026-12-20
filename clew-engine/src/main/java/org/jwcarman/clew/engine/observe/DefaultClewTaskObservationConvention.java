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

import io.micrometer.common.KeyValues;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationConvention;
import java.util.List;
import java.util.Objects;
import org.jwcarman.clew.engine.observe.ClewTaskObservationContext.Kind;
import org.jwcarman.clew.engine.observe.ClewTaskObservationContext.Outcome;

/**
 * The names and keys of task observations: {@link #ROUND} names a round's meter {@code
 * clew.task.round.duration}, and {@link #STEP} names an executed step's {@code clew.step.duration}.
 * Their spans are named by {@link #getContextualName}: {@code clew.task.round {tool}} and {@code
 * clew.step {stepName}}.
 *
 * <p>The low-cardinality keys are {@code gen_ai.tool.name} and {@code clew.task.outcome}, each
 * present only when it applies: a round names its tool when it has one, and carries its outcome
 * once it ends; a step never carries an outcome. The task's short ID and the step's name are
 * high-cardinality keys, for spans only: a step's name may be computed ({@code "checkpoint-" + n}),
 * so it stays off the meters, whose step keys are the tool alone.
 *
 * <p>To rename or rekey them, declare a {@code GlobalObservationConvention} of {@link
 * ClewTaskObservationContext}, usually extending this class.
 */
public class DefaultClewTaskObservationConvention
    implements ObservationConvention<ClewTaskObservationContext> {

  /** The span name of a round, which names its tool when it has one. */
  public static final String ROUND_SPAN = "clew.task.round";

  /** The span name of an executed step, which names the step. */
  public static final String STEP_SPAN = "clew.step";

  /** The convention of a round's observation, {@code clew.task.round.duration}. */
  public static final DefaultClewTaskObservationConvention ROUND =
      new DefaultClewTaskObservationConvention(ROUND_SPAN + ".duration");

  /** The convention of an executed step's observation, {@code clew.step.duration}. */
  public static final DefaultClewTaskObservationConvention STEP =
      new DefaultClewTaskObservationConvention(STEP_SPAN + ".duration");

  /** {@code gen_ai.tool.name}: the task's tool, when it has one. */
  public static final String TOOL_NAME = DefaultClewRequestObservationConvention.TOOL_NAME;

  /** {@code clew.task.outcome}: how a round ended; absent while it runs, and on a step. */
  public static final String OUTCOME = "clew.task.outcome";

  /** {@code clew.task.id}: the task's short ID, high cardinality. */
  public static final String TASK_ID = DefaultClewRequestObservationConvention.TASK_ID;

  /** {@code clew.step.name}: the step's name, high cardinality. */
  public static final String STEP_NAME = "clew.step.name";

  /** The keys of a round, when all apply. */
  public static final List<String> ROUND_KEYS = List.of(TOOL_NAME, OUTCOME);

  /** The keys of a step, when they apply. */
  public static final List<String> STEP_KEYS = List.of(TOOL_NAME);

  private final String name;

  /**
   * Creates a convention that names its observations {@code name}.
   *
   * @param name the observations' name
   */
  public DefaultClewTaskObservationConvention(String name) {
    this.name = Objects.requireNonNull(name, "name");
  }

  @Override
  public String getName() {
    return name;
  }

  @Override
  public String getContextualName(ClewTaskObservationContext context) {
    if (context.getKind() == Kind.STEP) {
      return context.getStepName() == null ? STEP_SPAN : STEP_SPAN + " " + context.getStepName();
    }
    return context.getToolName() == null ? ROUND_SPAN : ROUND_SPAN + " " + context.getToolName();
  }

  @Override
  public boolean supportsContext(Observation.Context context) {
    return context instanceof ClewTaskObservationContext;
  }

  @Override
  public KeyValues getLowCardinalityKeyValues(ClewTaskObservationContext context) {
    KeyValues values = KeyValues.empty();
    if (context.getToolName() != null) {
      values = values.and(TOOL_NAME, context.getToolName());
    }
    Outcome outcome = context.getOutcome();
    return outcome == null ? values : values.and(OUTCOME, outcome.value());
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
