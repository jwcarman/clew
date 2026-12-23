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
import java.util.Objects;

/**
 * One write of events to the store, or one trim of an event's old ones, as the engine observes it.
 * A write of several events' occurrences is one observation for each event name.
 *
 * <p>A failure is named by its class only: a store's message may quote a payload.
 */
public final class ClewEventObservationContext extends Observation.Context {

  /** What is observed. */
  public enum Kind {
    /** The occurrences of one event in one write to the store. */
    APPEND,
    /** One removal of an event's occurrences that are past their retention. */
    TRIM
  }

  private final Kind kind;
  private final String eventName;
  private final int count;
  private String errorType;

  /**
   * Creates the context.
   *
   * @param kind a write or a trim
   * @param eventName the registered event
   * @param count how many occurrences are written; 0 for a trim, which does not say
   */
  public ClewEventObservationContext(Kind kind, String eventName, int count) {
    this.kind = Objects.requireNonNull(kind, "kind");
    this.eventName = Objects.requireNonNull(eventName, "eventName");
    this.count = count;
  }

  /** A write or a trim. */
  public Kind getKind() {
    return kind;
  }

  /** The registered event. */
  public String getEventName() {
    return eventName;
  }

  /** How many occurrences are written; 0 for a trim. */
  public int getCount() {
    return count;
  }

  /** The {@code error.type} of a failure; null if there was none. */
  public String getErrorType() {
    return errorType;
  }

  /** Records that it failed, and the {@code error.type} that says how. */
  public void setErrorType(String errorType) {
    this.errorType = errorType;
  }
}
