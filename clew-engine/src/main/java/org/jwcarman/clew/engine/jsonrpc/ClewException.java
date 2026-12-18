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
package org.jwcarman.clew.engine.jsonrpc;

import java.io.Serial;
import tools.jackson.databind.JsonNode;

/** A failure that maps to a JSON-RPC error code; messages are safe to send to clients. */
public abstract sealed class ClewException extends RuntimeException
    permits ClewException.ParseError,
        ClewException.InvalidRequest,
        ClewException.MethodNotFound,
        ClewException.InvalidParams,
        ClewException.InternalError,
        ClewException.ProtocolError {

  @Serial private static final long serialVersionUID = 1L;

  private final int code;
  private final transient JsonNode data;

  private ClewException(int code, String message, JsonNode data) {
    super(message, null, false, false);
    this.code = code;
    this.data = data;
  }

  /** Returns the JSON-RPC error code. */
  public int code() {
    return code;
  }

  /** Returns the optional structured error data, or null. */
  public JsonNode data() {
    return data;
  }

  /** The body was not valid JSON (-32700). */
  public static final class ParseError extends ClewException {
    @Serial private static final long serialVersionUID = 1L;

    /** Creates a parse error. */
    public ParseError(String message) {
      super(ErrorCodes.PARSE_ERROR, message, null);
    }
  }

  /** The message was not a valid JSON-RPC request (-32600). */
  public static final class InvalidRequest extends ClewException {
    @Serial private static final long serialVersionUID = 1L;

    /** Creates an invalid-request error. */
    public InvalidRequest(String message) {
      super(ErrorCodes.INVALID_REQUEST, message, null);
    }
  }

  /** The requested method does not exist (-32601). */
  public static final class MethodNotFound extends ClewException {
    @Serial private static final long serialVersionUID = 1L;

    /** Creates a method-not-found error. */
    public MethodNotFound(String message) {
      super(ErrorCodes.METHOD_NOT_FOUND, message, null);
    }
  }

  /** The method parameters were invalid (-32602). */
  public static final class InvalidParams extends ClewException {
    @Serial private static final long serialVersionUID = 1L;

    /** Creates an invalid-params error. */
    public InvalidParams(String message) {
      super(ErrorCodes.INVALID_PARAMS, message, null);
    }

    /** Creates an invalid-params error with structured data. */
    public InvalidParams(String message, JsonNode data) {
      super(ErrorCodes.INVALID_PARAMS, message, data);
    }
  }

  /** An internal server error (-32603). */
  public static final class InternalError extends ClewException {
    @Serial private static final long serialVersionUID = 1L;

    /** Creates an internal error. */
    public InternalError(String message) {
      super(ErrorCodes.INTERNAL_ERROR, message, null);
    }
  }

  /** A spec-defined MCP error with an explicit code, such as -32020. */
  public static final class ProtocolError extends ClewException {
    @Serial private static final long serialVersionUID = 1L;

    /** Creates a protocol error with the given code. */
    public ProtocolError(int code, String message) {
      super(code, message, null);
    }

    /** Creates a protocol error with the given code and structured data. */
    public ProtocolError(int code, String message, JsonNode data) {
      super(code, message, data);
    }
  }
}
