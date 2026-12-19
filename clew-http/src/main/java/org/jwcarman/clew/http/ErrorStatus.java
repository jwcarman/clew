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
package org.jwcarman.clew.http;

import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;

/**
 * The one place that maps the JSON-RPC error code of an engine response to the HTTP status that
 * carries it. A message the controller rejects before dispatch is always 400, whatever its code.
 */
final class ErrorStatus {

  private static final int OK = 200;
  private static final int BAD_REQUEST = 400;
  private static final int NOT_FOUND = 404;

  private ErrorStatus() {}

  /**
   * Returns the HTTP status for a response whose JSON-RPC error has this code.
   *
   * <p>Client errors get 400: malformed input (-32700, -32600), invalid params (-32602), header
   * mismatches (-32020), a missing required client capability (-32021) and unsupported protocol
   * versions (-32022). Unknown methods (-32601) get 404. Every other error is the server's own, in
   * a well-formed exchange, so it is 200 with the error in the body. A successful result is always
   * 200 and never reaches this method. Once a response is streaming as SSE the status is already
   * sent, so this applies to the plain JSON path only.
   */
  static int httpStatus(int code) {
    return switch (code) {
      case ErrorCodes.PARSE_ERROR,
          ErrorCodes.INVALID_REQUEST,
          ErrorCodes.INVALID_PARAMS,
          ErrorCodes.HEADER_MISMATCH,
          ErrorCodes.MISSING_REQUIRED_CLIENT_CAPABILITY,
          ErrorCodes.UNSUPPORTED_PROTOCOL_VERSION ->
          BAD_REQUEST;
      case ErrorCodes.METHOD_NOT_FOUND -> NOT_FOUND;
      default -> OK;
    };
  }
}
