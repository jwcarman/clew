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
import org.jwcarman.clew.engine.observe.ClewEventObservationContext.Kind;

/**
 * The names and keys of what clew does with its event store: {@link #APPEND} names a write's meter
 * {@code clew.event.append.duration}, and {@link #TRIM} a trim's {@code clew.event.trim.duration}.
 * Their spans are {@code clew.event.append {event}} and {@code clew.event.trim {event}}.
 *
 * <p>The low-cardinality keys are {@code clew.event.name} and, only for a failure, {@code
 * error.type}. How many occurrences a write had is a high-cardinality key, for spans only.
 *
 * <p>To rename or rekey them, declare a {@code GlobalObservationConvention} of {@link
 * ClewEventObservationContext}, usually extending this class.
 */
public class DefaultClewEventObservationConvention
    implements ObservationConvention<ClewEventObservationContext> {

  /** What the span name of a write starts with; the event follows. */
  public static final String APPEND_SPAN = "clew.event.append";

  /** What the span name of a trim starts with; the event follows. */
  public static final String TRIM_SPAN = "clew.event.trim";

  /** The convention of a write's observation, {@code clew.event.append.duration}. */
  public static final DefaultClewEventObservationConvention APPEND =
      new DefaultClewEventObservationConvention(APPEND_SPAN + ".duration");

  /** The convention of a trim's observation, {@code clew.event.trim.duration}. */
  public static final DefaultClewEventObservationConvention TRIM =
      new DefaultClewEventObservationConvention(TRIM_SPAN + ".duration");

  /** {@code clew.event.name}: the registered event. */
  public static final String EVENT_NAME = DefaultClewRequestObservationConvention.EVENT_NAME;

  /**
   * {@code error.type}, only for a failure: the canonical class name of what the store threw, or
   * {@code _OTHER} for an {@link Error}.
   */
  public static final String ERROR_TYPE = DefaultClewRequestObservationConvention.ERROR_TYPE;

  /** {@code clew.event.count}: how many occurrences a write had, high cardinality. */
  public static final String COUNT = "clew.event.count";

  /** The low-cardinality keys, when all apply. */
  public static final List<String> LOW_CARDINALITY_KEYS = List.of(EVENT_NAME, ERROR_TYPE);

  private final String name;

  /**
   * Creates a convention that names its observations {@code name}.
   *
   * @param name the observations' name
   */
  public DefaultClewEventObservationConvention(String name) {
    this.name = Objects.requireNonNull(name, "name");
  }

  @Override
  public String getName() {
    return name;
  }

  @Override
  public String getContextualName(ClewEventObservationContext context) {
    return (context.getKind() == Kind.TRIM ? TRIM_SPAN : APPEND_SPAN)
        + " "
        + context.getEventName();
  }

  @Override
  public boolean supportsContext(Observation.Context context) {
    return context instanceof ClewEventObservationContext;
  }

  @Override
  public KeyValues getLowCardinalityKeyValues(ClewEventObservationContext context) {
    KeyValues values = KeyValues.of(EVENT_NAME, context.getEventName());
    return context.getErrorType() == null ? values : values.and(ERROR_TYPE, context.getErrorType());
  }

  @Override
  public KeyValues getHighCardinalityKeyValues(ClewEventObservationContext context) {
    return context.getKind() == Kind.TRIM
        ? KeyValues.empty()
        : KeyValues.of(COUNT, Integer.toString(context.getCount()));
  }
}
