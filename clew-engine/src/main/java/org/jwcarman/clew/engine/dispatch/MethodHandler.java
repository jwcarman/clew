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
package org.jwcarman.clew.engine.dispatch;

import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.ResponseSink;
import tools.jackson.databind.JsonNode;

/**
 * Handles one JSON-RPC method; returns the {@code result} or throws a {@code JsonRpcException}.
 *
 * <p>The sink may only be used from the thread that invokes the handler. Calls from other threads
 * throw {@link IllegalStateException}.
 */
@FunctionalInterface
public interface MethodHandler {

  /**
   * Handles a request. May call {@code sink.notify(...)} before returning.
   *
   * @param params the request params, or null if the request had none
   * @param ctx the request context
   * @param sink the request's sink, for notifications only; the engine sends the response
   * @return the JSON-RPC {@code result}, never null
   */
  JsonNode handle(JsonNode params, RequestContext ctx, ResponseSink sink);
}
