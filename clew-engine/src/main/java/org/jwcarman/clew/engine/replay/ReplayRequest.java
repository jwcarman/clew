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
package org.jwcarman.clew.engine.replay;

import java.util.Objects;
import tools.jackson.databind.JsonNode;

/**
 * A request that may carry a {@code requestState}, as its handler class sees it after its own
 * validation.
 *
 * <p>A {@code requestState} token is bound to the method, the target and the arguments: a retry
 * must carry equal values. The arguments are the client's values, carried and compared as JSON
 * trees and never bound.
 *
 * @param method the JSON-RPC method
 * @param target the tool or prompt name, or the resource URI
 * @param arguments the arguments object; {@code {}} when the request has none. It must already be
 *     parsed by clew's wire mapper, as the transport parses the request, so its canonical form is
 *     the one every retry reaches
 * @param params the request's {@code params}, which hold {@code requestState} and {@code
 *     inputResponses}
 */
public record ReplayRequest(String method, String target, JsonNode arguments, JsonNode params) {

  /**
   * Checks that every value is present and that the arguments and params are objects.
   *
   * @throws NullPointerException if a value is null
   * @throws IllegalArgumentException if the arguments or params are not JSON objects
   */
  public ReplayRequest {
    Objects.requireNonNull(method, "method");
    Objects.requireNonNull(target, "target");
    Objects.requireNonNull(arguments, "arguments");
    Objects.requireNonNull(params, "params");
    if (!arguments.isObject()) {
      throw new IllegalArgumentException("arguments must be a JSON object");
    }
    if (!params.isObject()) {
      throw new IllegalArgumentException("params must be a JSON object");
    }
  }

  /**
   * A request with the given values.
   *
   * @param method the JSON-RPC method
   * @param target the tool or prompt name, or the resource URI
   * @param arguments the arguments object; {@code {}} when the request has none, already parsed by
   *     clew's wire mapper
   * @param params the request's {@code params}
   * @throws NullPointerException if a value is null
   * @throws IllegalArgumentException if the arguments or params are not JSON objects
   */
  public static ReplayRequest of(
      String method, String target, JsonNode arguments, JsonNode params) {
    return new ReplayRequest(method, target, arguments, params);
  }
}
