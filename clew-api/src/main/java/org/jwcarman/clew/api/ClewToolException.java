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
 * handles it. The message always comes first; a code and details come through {@link
 * #withCode(String, String)} or a {@link ToolError}, so no overload can mistake one for the other.
 */
public class ClewToolException extends RuntimeException {

  @Serial private static final long serialVersionUID = 1L;

  private final String code;
  private final transient Object details;

  /** Creates an exception with a message and no code or details. */
  public ClewToolException(String message) {
    this(ToolError.of(message), null);
  }

  /** Creates an exception with a message and the cause, which is logged but never shown. */
  public ClewToolException(String message, Throwable cause) {
    this(ToolError.of(message), cause);
  }

  /** Creates an exception that sends {@code error}: its message, code and details. */
  public ClewToolException(ToolError error) {
    this(error, null);
  }

  /**
   * Creates an exception that sends {@code error}, with the cause, which is logged but never shown.
   */
  public ClewToolException(ToolError error, Throwable cause) {
    super(Objects.requireNonNull(error, "error").message(), cause);
    this.code = error.code();
    this.details = error.details();
  }

  /** Returns an exception with a machine-readable code and a message. */
  public static ClewToolException withCode(String code, String message) {
    return new ClewToolException(ToolError.withCode(code, message));
  }

  /** Returns an exception with a machine-readable code, a message and details. */
  public static ClewToolException withCode(String code, String message, Object details) {
    return new ClewToolException(ToolError.withCode(code, message, details));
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
    return new ToolError(getMessage(), code, details);
  }
}
