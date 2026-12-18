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
package org.jwcarman.clew.api;

import java.util.Objects;

/**
 * Identifies one journaled step of one execution: its execution, its position in the journal and
 * its name (design §8.4).
 *
 * @param executionId the execution the step belongs to; never null
 * @param name the step's name; never null
 * @param position the step's zero-based position in the execution's journal
 */
public record StepKey(String executionId, String name, int position) {

  /** Validates the components. */
  public StepKey {
    Objects.requireNonNull(executionId, "executionId");
    Objects.requireNonNull(name, "name");
    if (position < 0) {
      throw new IllegalArgumentException("position must not be negative, but was " + position);
    }
  }

  /** Returns the key as {@code executionId/position/name}. */
  public String value() {
    return executionId + "/" + position + "/" + name;
  }

  @Override
  public String toString() {
    return value();
  }
}
