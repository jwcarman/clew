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

import java.io.Serial;
import java.util.Objects;

/**
 * Thrown by a tool to fail with a message the model will see; the message must not be null or
 * blank.
 *
 * <p>Its message is shown to the model, so never put secrets or internal details in it. Any other
 * exception a tool throws is hidden from the client unless a {@link ClewExceptionTranslator}
 * handles it.
 */
public class ClewToolException extends RuntimeException {

  @Serial private static final long serialVersionUID = 1L;

  private final String code;
  private final transient Object details;

  /** Creates an exception with a message and no code or details. */
  public ClewToolException(String message) {
    this(null, message, null, null);
  }

  /** Creates an exception with a message and the cause, which is logged but never shown. */
  public ClewToolException(String message, Throwable cause) {
    this(null, message, null, cause);
  }

  /** Creates an exception with a machine-readable code and a message. */
  public ClewToolException(String code, String message) {
    this(code, message, null, null);
  }

  /** Creates an exception with a code, a message and details. */
  public ClewToolException(String code, String message, Object details) {
    this(code, message, details, null);
  }

  /** Creates an exception with a code, a message, details and the cause. */
  public ClewToolException(String code, String message, Object details, Throwable cause) {
    super(requireMessage(message), cause);
    this.code = code;
    this.details = details;
  }

  private static String requireMessage(String message) {
    Objects.requireNonNull(message, "message");
    if (message.isBlank()) {
      throw new IllegalArgumentException("message must not be blank");
    }
    return message;
  }

  /** Returns the machine-readable code, or null. */
  public String code() {
    return code;
  }

  /** Returns the details, or null. */
  public Object details() {
    return details;
  }

  /** Returns the equivalent {@link ToolError}. */
  public ToolError toolError() {
    return ToolError.of(code, getMessage(), details);
  }
}
