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

package org.jwcarman.clew.examples.support;

import java.net.http.HttpHeaders;
import tools.jackson.databind.JsonNode;

/**
 * One reply of an MCP server over HTTP.
 *
 * @param status the HTTP status
 * @param headers the response headers
 * @param body the JSON-RPC message; for a {@code text/event-stream} reply, the last {@code data:}
 *     event; the reply's text when it is not JSON, and a missing node when it is empty
 */
public record McpResponse(int status, HttpHeaders headers, JsonNode body) {

  /** The JSON-RPC {@code result}, or a missing node when the reply has none. */
  public JsonNode result() {
    return body.path("result");
  }

  /** The JSON-RPC {@code error}, or a missing node when the reply has none. */
  public JsonNode error() {
    return body.path("error");
  }
}
