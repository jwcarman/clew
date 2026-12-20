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
package org.jwcarman.clew.engine.handler;

import java.util.List;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.engine.dispatch.MethodHandler;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * The handler of a list method, such as {@code tools/list}: it answers each caller from the result
 * built once at startup. The descriptor nodes are shared with it, never copied, and nothing is kept
 * per caller.
 */
public final class VisibleList {

  private static final String CURSOR = "cursor";

  private VisibleList() {}

  /**
   * Returns the handler of a list method. It refuses a request that carries a cursor, since clew
   * never issues one, and answers with {@code prebuilt} as it is when every handler is visible to
   * all, so every caller may see every entry. Otherwise it answers with a result like {@code
   * prebuilt} whose {@code field} array holds only the descriptors the caller may use, in registry
   * order, each descriptor node the one in {@code prebuilt}.
   *
   * @param prebuilt the list result built at startup, one descriptor per handler in {@code
   *     invokers}
   * @param field the name of the result's array of descriptors
   * @param invokers each descriptor's handler, in the order of the descriptors
   * @throws JsonRpcException.InvalidParams "Invalid cursor", from the handler, if the request has a
   *     {@code cursor} member
   */
  public static MethodHandler handler(
      JsonNode prebuilt, String field, List<HandlerInvoker> invokers) {
    boolean allVisible = invokers.stream().allMatch(invoker -> invoker.gate().visibleToAll());
    return (params, ctx, sink) -> {
      if (params != null && params.has(CURSOR)) {
        throw new JsonRpcException.InvalidParams("Invalid cursor");
      }
      return allVisible ? prebuilt : visibleTo(prebuilt, field, invokers, ctx.identity());
    };
  }

  private static JsonNode visibleTo(
      JsonNode prebuilt, String field, List<HandlerInvoker> invokers, ClewIdentity caller) {
    JsonNode descriptors = prebuilt.get(field);
    ArrayNode visible = JsonNodeFactory.instance.arrayNode();
    for (int i = 0; i < invokers.size(); i++) {
      if (invokers.get(i).permits(caller)) {
        visible.add(descriptors.get(i));
      }
    }
    ObjectNode result = JsonNodeFactory.instance.objectNode();
    prebuilt.properties().forEach(entry -> result.set(entry.getKey(), entry.getValue()));
    result.set(field, visible);
    return result;
  }
}
