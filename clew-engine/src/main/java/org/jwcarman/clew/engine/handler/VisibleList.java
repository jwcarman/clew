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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Builds the result of a list method for one caller from the result built once at startup. The
 * descriptor nodes are shared with it, never copied, and nothing is kept per caller.
 */
public final class VisibleList {

  private VisibleList() {}

  /**
   * Returns whether every handler's gate is visible to all, so every caller may see every entry and
   * a list may return its prebuilt node as it is.
   */
  public static boolean allVisible(List<HandlerInvoker> invokers) {
    return invokers.stream().allMatch(invoker -> invoker.gate().visibleToAll());
  }

  /**
   * Returns a result like {@code prebuilt} whose {@code field} array holds only the descriptors
   * {@code caller} may use. The entries stay in registry order, and each descriptor node is the one
   * in {@code prebuilt}.
   *
   * @param prebuilt the list result built at startup, one descriptor per handler in {@code
   *     invokers}
   * @param field the name of the result's array of descriptors
   * @param invokers each descriptor's handler, in the order of the descriptors
   * @param caller who is asking
   */
  public static JsonNode of(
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
