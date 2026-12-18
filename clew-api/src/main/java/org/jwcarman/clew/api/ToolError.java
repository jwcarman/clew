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
 * A tool failure the model is allowed to see: a required message, an optional machine-readable
 * code, and optional details (any Jackson-serializable value).
 *
 * @param code a short machine-readable code, or null
 * @param message the text shown to the model; never null or blank
 * @param details extra structured information, or null
 */
public record ToolError(String code, String message, Object details) implements TranslatedError {

  /** Validates that the message is present. */
  public ToolError {
    Objects.requireNonNull(message, "message");
    if (message.isBlank()) {
      throw new IllegalArgumentException("message must not be blank");
    }
  }

  /** Returns an error with only a message. */
  public static ToolError of(String message) {
    return new ToolError(null, message, null);
  }

  /** Returns an error with a code and a message. */
  public static ToolError of(String code, String message) {
    return new ToolError(code, message, null);
  }

  /** Returns an error with a code, a message and details. */
  public static ToolError of(String code, String message, Object details) {
    return new ToolError(code, message, details);
  }
}
