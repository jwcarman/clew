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
import java.util.Objects;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.access.HandlerGate;
import org.jwcarman.clew.engine.apps.AppsExtension;
import org.jwcarman.clew.engine.dispatch.MethodHandler;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import tools.jackson.core.io.SerializedString;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.util.RawValue;

/**
 * The handler of a list method, such as {@code tools/list}: it answers each caller from the result
 * built once at startup. Each descriptor is written as JSON then too, so a request only joins the
 * texts of the descriptors its caller may see. Nothing is kept per caller.
 */
public final class VisibleList {

  private static final String CURSOR = "cursor";

  private VisibleList() {}

  /**
   * One descriptor of a list: the gate that decides who may see it, and whether only a client that
   * renders views is shown it.
   *
   * @param gate the gate of what is described, {@link HandlerGate#OPEN} when every caller may see
   *     it
   * @param appsOnly whether the descriptor is listed only to a client that supports MCP Apps
   */
  public record Entry(HandlerGate gate, boolean appsOnly) {

    /** Requires the gate. */
    public Entry {
      Objects.requireNonNull(gate, "gate");
    }

    /** Returns the entry of a handler that every client may see, if its gate lets the caller. */
    public static Entry of(HandlerInvoker invoker) {
      return of(invoker.gate());
    }

    /** Returns the entry of what every client may see, if {@code gate} lets the caller. */
    public static Entry of(HandlerGate gate) {
      return new Entry(gate, false);
    }

    /**
     * Returns an entry with no gate of its own: every caller may see it, except, when {@code
     * appsOnly}, a client that does not support MCP Apps.
     */
    public static Entry open(boolean appsOnly) {
      return new Entry(HandlerGate.OPEN, appsOnly);
    }

    private boolean visibleToAll() {
      return !appsOnly && gate.visibleToAll();
    }

    private boolean visibleTo(ClewIdentity caller, boolean rendersViews) {
      return (rendersViews || !appsOnly) && gate.permits(caller);
    }
  }

  /**
   * Returns the handler of a list method. It refuses a request that carries a cursor, since clew
   * never issues one, and answers with a result that is written as {@code prebuilt} is when every
   * entry is visible to all: no entry is apps-only and every gate is visible to all. Otherwise the
   * {@code field} array holds only the descriptors the caller may see, in registry order. The
   * descriptors in an answer are ready-written JSON, not trees to look into. An entry is seen when
   * its gate permits the caller and, for an apps-only entry, the request's client capabilities
   * support MCP Apps; a request with no {@code _meta} supports none.
   *
   * @param prebuilt the list result built at startup, one descriptor per entry
   * @param field the name of the result's array of descriptors
   * @param entries each descriptor's entry, in the order of the descriptors
   * @throws JsonRpcException.InvalidParams "Invalid cursor", from the handler, if the request has a
   *     {@code cursor} member
   */
  public static MethodHandler handler(JsonNode prebuilt, String field, List<Entry> entries) {
    boolean allVisible = entries.stream().allMatch(Entry::visibleToAll);
    JsonNode written = written(prebuilt, field);
    return (params, ctx, sink) -> {
      if (params != null && params.has(CURSOR)) {
        throw new JsonRpcException.InvalidParams("Invalid cursor");
      }
      return allVisible ? written : visibleTo(written, field, entries, ctx);
    };
  }

  /**
   * A copy of {@code result} whose {@code field} array holds each of its elements as written JSON.
   */
  private static JsonNode written(JsonNode result, String field) {
    ArrayNode written = JsonNodeFactory.instance.arrayNode();
    for (JsonNode descriptor : result.get(field)) {
      written.addRawValue(new RawValue(new SerializedString(descriptor.toString())));
    }
    return with(result, field, written);
  }

  private static JsonNode visibleTo(
      JsonNode written, String field, List<Entry> entries, RequestContext ctx) {
    JsonNode descriptors = written.get(field);
    ClewIdentity caller = ctx.identity();
    boolean rendersViews =
        ctx.meta() != null && AppsExtension.supports(ctx.meta().clientCapabilities());
    ArrayNode visible = JsonNodeFactory.instance.arrayNode();
    for (int i = 0; i < entries.size(); i++) {
      if (entries.get(i).visibleTo(caller, rendersViews)) {
        visible.add(descriptors.get(i));
      }
    }
    return with(written, field, visible);
  }

  /** A shallow copy of {@code result} with {@code descriptors} as its {@code field}. */
  private static ObjectNode with(JsonNode result, String field, ArrayNode descriptors) {
    ObjectNode copy = JsonNodeFactory.instance.objectNode();
    result.properties().forEach(entry -> copy.set(entry.getKey(), entry.getValue()));
    copy.set(field, descriptors);
    return copy;
  }
}
