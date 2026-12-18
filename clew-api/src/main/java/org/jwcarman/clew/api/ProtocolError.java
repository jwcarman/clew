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

import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * A JSON-RPC error a handler sends to the client: a code, a required message and optional data (any
 * Jackson-serializable value).
 *
 * <p>Create one with {@link #of(int, String)}, or with {@link #invalidParams(String)} or {@link
 * #resourceNotFound(String)}, and add data with {@link #withData(Object)}, which returns a copy:
 *
 * <pre>{@code
 * throw new ClewProtocolException(
 *     ProtocolError.invalidParams("Unknown city").withData(Map.of("city", city)));
 * }</pre>
 *
 * <p>The codes clew itself owns are rejected: -32700, -32600, -32601 and -32603 (JSON-RPC parse,
 * request, method and internal errors) and -32020, -32021 and -32022 (MCP header mismatch, missing
 * client capability and unsupported protocol version). Its message and data reach the client as
 * written, so never put secrets or internal details in them.
 *
 * @param code the JSON-RPC error code; never one of the reserved codes above
 * @param message the text sent to the client; never null or blank
 * @param data extra structured information, or null
 */
public record ProtocolError(int code, String message, Object data) implements TranslatedError {

  private static final int INVALID_PARAMS = -32602;
  private static final Set<Integer> RESERVED =
      Set.of(-32700, -32600, -32601, -32603, -32020, -32021, -32022);

  /** Validates the code and that the message is present. */
  public ProtocolError {
    if (RESERVED.contains(code)) {
      throw new IllegalArgumentException(
          "Error code " + code + " is reserved by clew; use another code");
    }
    Objects.requireNonNull(message, "message");
    if (message.isBlank()) {
      throw new IllegalArgumentException("message must not be blank");
    }
  }

  /** Returns an error with a code and a message and no data. */
  public static ProtocolError of(int code, String message) {
    return new ProtocolError(code, message, null);
  }

  /** Returns an invalid-params error (-32602) with the given message. */
  public static ProtocolError invalidParams(String message) {
    return of(INVALID_PARAMS, message);
  }

  /** Returns the error for a resource that does not exist: -32602 with {@code {"uri": uri}}. */
  public static ProtocolError resourceNotFound(String uri) {
    Objects.requireNonNull(uri, "uri");
    return new ProtocolError(INVALID_PARAMS, "Resource not found", Map.of("uri", uri));
  }

  /** Returns a copy with the given data, which must be serializable by Jackson. */
  public ProtocolError withData(Object data) {
    return new ProtocolError(code, message, data);
  }
}
