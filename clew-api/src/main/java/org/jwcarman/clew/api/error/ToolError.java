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
package org.jwcarman.clew.api.error;

import java.util.Objects;

/**
 * A tool failure the model is allowed to see: a required message, an optional machine-readable
 * code, and optional details (any Jackson-serializable value).
 *
 * <p>Create one with {@link #of(String)} and add the optional fields with {@link #withCode(String)}
 * and {@link #withDetails(Object)}, which return a copy:
 *
 * <pre>{@code
 * ToolError.of("No such order").withCode("ORDER_NOT_FOUND").withDetails(Map.of("order", id))
 * }</pre>
 *
 * <p>Each optional field is named by the method that sets it, so a code can never be mistaken for
 * the message.
 *
 * @param message the text shown to the model; never null or blank
 * @param code a short machine-readable code, or null
 * @param details extra structured information, or null
 */
public record ToolError(String message, String code, Object details) implements TranslatedError {

  /**
   * Validates that the message is present. Prefer {@link #of(String)} and the {@code with} methods:
   * this constructor takes the message and the code as two adjacent strings, so it is easy to swap
   * them, and it gains a parameter whenever a field is added.
   */
  public ToolError {
    Objects.requireNonNull(message, "message");
    if (message.isBlank()) {
      throw new IllegalArgumentException("message must not be blank");
    }
  }

  /** Returns an error with only a message. */
  public static ToolError of(String message) {
    return new ToolError(message, null, null);
  }

  /** Returns a copy with the given machine-readable code. */
  public ToolError withCode(String code) {
    return new ToolError(message, code, details);
  }

  /** Returns a copy with the given details, which must be serializable by Jackson. */
  public ToolError withDetails(Object details) {
    return new ToolError(message, code, details);
  }
}
