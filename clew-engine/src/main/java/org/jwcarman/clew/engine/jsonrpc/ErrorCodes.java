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

/** JSON-RPC 2.0 and MCP error codes. */
public final class ErrorCodes {

  /** JSON-RPC 2.0: invalid JSON was received. */
  public static final int PARSE_ERROR = -32700;

  /** JSON-RPC 2.0: the message is not a valid request. */
  public static final int INVALID_REQUEST = -32600;

  /** JSON-RPC 2.0: the method does not exist. */
  public static final int METHOD_NOT_FOUND = -32601;

  /** JSON-RPC 2.0: the method parameters are invalid. */
  public static final int INVALID_PARAMS = -32602;

  /** JSON-RPC 2.0: an internal error occurred. */
  public static final int INTERNAL_ERROR = -32603;

  /**
   * The only message clew sends with {@link #INTERNAL_ERROR}: the cause is logged, never sent, so
   * no internal detail reaches the client.
   */
  public static final String INTERNAL_ERROR_MESSAGE = "Internal error";

  /**
   * MCP: a resource was not found. The OpenTelemetry MCP conventions count it, with the caller
   * errors, as no error.
   */
  public static final int RESOURCE_NOT_FOUND = -32002;

  /** MCP 2026-07-28 schema.ts {@code HEADER_MISMATCH}: HTTP headers disagree with the body. */
  public static final int HEADER_MISMATCH = -32020;

  /**
   * MCP 2026-07-28 schema.ts {@code MISSING_REQUIRED_CLIENT_CAPABILITY}: a required client
   * capability was not declared.
   */
  public static final int MISSING_REQUIRED_CLIENT_CAPABILITY = -32021;

  /**
   * MCP 2026-07-28 schema.ts {@code UNSUPPORTED_PROTOCOL_VERSION}: the request's protocol version
   * is not supported.
   */
  public static final int UNSUPPORTED_PROTOCOL_VERSION = -32022;

  /**
   * clew, in JSON-RPC's implementation-defined server error range: a task tool call is refused
   * because its caller, or the whole cluster, already has as many active tasks as allowed.
   */
  public static final int TOO_MANY_ACTIVE_TASKS = -32000;

  /** The message that goes with {@link #TOO_MANY_ACTIVE_TASKS}. */
  public static final String TOO_MANY_ACTIVE_TASKS_MESSAGE = "Too many active tasks";

  /**
   * clew, in JSON-RPC's implementation-defined server error range: a call was refused after its
   * handler was chosen, as when an {@code AccessDeniedException} is thrown during it. MCP
   * 2026-07-28 defines no authorization code.
   */
  public static final int FORBIDDEN = -32001;

  /** The only message that goes with {@link #FORBIDDEN}; it carries no data. */
  public static final String FORBIDDEN_MESSAGE = "Forbidden";

  /** MCP Events {@code NotFound}: no event has the name, or it is hidden from the caller. */
  public static final int EVENT_NOT_FOUND = -32023;

  /** The message that goes with {@link #EVENT_NOT_FOUND}. */
  public static final String EVENT_NOT_FOUND_MESSAGE = "Event not found";

  /** MCP Events {@code Forbidden}: the caller may not subscribe with these arguments. */
  public static final int EVENT_FORBIDDEN = -32024;

  /** The only message that goes with {@link #EVENT_FORBIDDEN}; it carries no data. */
  public static final String EVENT_FORBIDDEN_MESSAGE = "Forbidden";

  /** MCP Events {@code ResourceExhausted}: the server, or the caller, has too much open. */
  public static final int EVENT_RESOURCE_EXHAUSTED = -32025;

  /** The message that goes with {@link #EVENT_RESOURCE_EXHAUSTED}; the data says which limit. */
  public static final String EVENT_RESOURCE_EXHAUSTED_MESSAGE = "Resource exhausted";

  /** MCP Events {@code Unsupported}: the server does not offer what the request asks for. */
  public static final int EVENT_UNSUPPORTED = -32026;

  /** The message that goes with {@link #EVENT_UNSUPPORTED}; the data says what it is. */
  public static final String EVENT_UNSUPPORTED_MESSAGE = "Unsupported";

  /**
   * Whether the OpenTelemetry MCP conventions count a response with this code as an error. The
   * caller's own mistakes are not: {@link #PARSE_ERROR}, {@link #INVALID_REQUEST}, {@link
   * #METHOD_NOT_FOUND}, {@link #INVALID_PARAMS}, {@link #RESOURCE_NOT_FOUND} and {@link
   * #EVENT_NOT_FOUND}. Every other code is.
   *
   * @param code a JSON-RPC error code
   * @return whether it is an error
   */
  public static boolean isError(int code) {
    return switch (code) {
      case PARSE_ERROR,
          INVALID_REQUEST,
          METHOD_NOT_FOUND,
          INVALID_PARAMS,
          RESOURCE_NOT_FOUND,
          EVENT_NOT_FOUND ->
          false;
      default -> true;
    };
  }

  private ErrorCodes() {}
}
