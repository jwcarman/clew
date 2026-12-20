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

import java.util.Optional;
import java.util.function.BiFunction;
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

  /**
   * Returns the registered target a request names, for its observation: a tool or prompt name, or a
   * resource's URI or URI template. Only what is registered is returned, never what the client
   * sent, so an observation's tags stay bounded. It is asked only when the request is observed, and
   * before the handler runs, so it must not fail: params of any shape give empty.
   *
   * @param params the request params, or null if the request had none
   * @param ctx the request context, for a target that depends on what the caller may see
   * @return the registered target; empty for none, the default
   */
  default Optional<String> observedTarget(JsonNode params, RequestContext ctx) {
    return Optional.empty();
  }

  /**
   * Returns {@code handler} with {@code target} as its {@link #observedTarget}.
   *
   * @param handler handles the request
   * @param target finds the registered target the params name, for the caller of the context
   */
  static MethodHandler withTarget(
      MethodHandler handler, BiFunction<JsonNode, RequestContext, Optional<String>> target) {
    return new MethodHandler() {
      @Override
      public JsonNode handle(JsonNode params, RequestContext ctx, ResponseSink sink) {
        return handler.handle(params, ctx, sink);
      }

      @Override
      public Optional<String> observedTarget(JsonNode params, RequestContext ctx) {
        return target.apply(params, ctx);
      }
    };
  }
}
