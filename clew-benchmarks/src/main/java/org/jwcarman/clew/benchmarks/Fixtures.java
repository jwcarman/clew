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
package org.jwcarman.clew.benchmarks;

import java.lang.reflect.Method;
import java.time.Clock;
import java.util.Arrays;
import java.util.List;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.handler.ExceptionTranslators;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcRequest;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResult;
import org.jwcarman.clew.engine.replay.ElicitationShapes;
import org.jwcarman.clew.engine.replay.Replay;
import org.jwcarman.clew.engine.replay.ReplayKeys;
import org.jwcarman.clew.engine.replay.ReplaySettings;
import org.jwcarman.clew.engine.replay.RequestStateCodec;
import org.jwcarman.clew.engine.replay.Round;
import org.jwcarman.clew.engine.tool.RegisteredTool;
import org.jwcarman.clew.engine.tool.ToolHandlers;
import org.jwcarman.clew.engine.tool.ToolRegistry;
import org.jwcarman.clew.engine.tool.ToolResultMapper;
import org.jwcarman.clew.engine.tool.ToolSchemaGenerator;
import org.jwcarman.clew.engine.tool.ToolSignature;
import org.jwcarman.clew.model.ProtocolVersion;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Builds the engine, the requests and the call that the benchmarks share, without Spring. */
final class Fixtures {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final String VERSION_KEY = "io.modelcontextprotocol/protocolVersion";
  private static final String CAPABILITIES_KEY = "io.modelcontextprotocol/clientCapabilities";

  private Fixtures() {}

  /**
   * Returns an engine whose registry holds the given tools, wired as the auto-configuration does.
   */
  static ClewEngine engine(List<RegisteredTool> tools) {
    ToolRegistry registry = new ToolRegistry();
    tools.forEach(registry::register);
    ExceptionTranslators translators = new ExceptionTranslators(List.of());
    Replay replay =
        new Replay(
            new RequestStateCodec(ReplayKeys.ephemeral(), JSON),
            new Round.Services(new ElicitationShapes(JSON), JSON, JSON, ReplaySettings.DEFAULTS),
            Clock.systemUTC());
    MethodRegistry methods = new MethodRegistry();
    new ToolHandlers(
            registry,
            new ToolResultMapper(JSON),
            translators,
            new HandlerFailures(translators, JSON, JSON),
            JSON,
            replay)
        .registerWith(methods);
    return new ClewEngine(methods);
  }

  /** Returns the fixture tool whose method is {@code methodName}. */
  static RegisteredTool tool(String methodName) {
    return registered(signatureOf(methodName));
  }

  /** Returns the fixture tool {@code methodName} under another name, for a long tool list. */
  static RegisteredTool renamed(String methodName, String name) {
    ToolSignature original = signatureOf(methodName);
    return registered(
        new ToolSignature(
            name,
            original.title(),
            original.description(),
            original.annotations(),
            original.icons(),
            original.handler()));
  }

  /** Returns a context for a request of the current protocol version. */
  static RequestContext context() {
    return RequestContext.of(
        new RequestMeta(ProtocolVersion.CURRENT, JSON.createObjectNode(), null));
  }

  /** Returns a {@code tools/call} request; {@code arguments} may be null. */
  static JsonRpcRequest toolsCall(String name, JsonNode arguments) {
    ObjectNode params = baseParams();
    params.put("name", name);
    if (arguments != null) {
      params.set("arguments", arguments);
    }
    return new JsonRpcRequest(JSON.getNodeFactory().numberNode(1), "tools/call", params);
  }

  /** Returns a {@code tools/list} request. */
  static JsonRpcRequest toolsList() {
    return new JsonRpcRequest(JSON.getNodeFactory().numberNode(1), "tools/list", baseParams());
  }

  /** Returns the JSON mapper the fixtures use to build arguments. */
  static JsonMapper json() {
    return JSON;
  }

  /** Runs the request once through the engine and returns what it answered, or null if nothing. */
  static JsonRpcResponse call(ClewEngine engine, JsonRpcRequest request) {
    CapturingSink sink = new CapturingSink();
    engine.handle(request, context(), sink);
    return sink.response();
  }

  /**
   * Fails unless the request gets a result that is not a tool error, so a broken fixture stops the
   * run instead of timing an error path.
   */
  static void requireResult(ClewEngine engine, JsonRpcRequest request) {
    JsonRpcResponse response = call(engine, request);
    if (!(response instanceof JsonRpcResult(JsonNode _, JsonNode result))) {
      throw new IllegalStateException(
          "The first " + request.method() + " did not return a result: " + response);
    }
    if (result.path("isError").asBoolean(false)) {
      throw new IllegalStateException(
          "The first " + request.method() + " returned a tool error: " + result);
    }
  }

  private static ObjectNode baseParams() {
    ObjectNode meta = JSON.createObjectNode();
    meta.put(VERSION_KEY, ProtocolVersion.CURRENT);
    meta.set(CAPABILITIES_KEY, JSON.createObjectNode());
    ObjectNode params = JSON.createObjectNode();
    params.set("_meta", meta);
    return params;
  }

  private static ToolSignature signatureOf(String methodName) {
    Method method =
        Arrays.stream(FixtureTools.class.getDeclaredMethods())
            .filter(m -> m.getName().equals(methodName))
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException("No fixture tool " + methodName));
    return ToolSignature.of(method, FixtureTools.class);
  }

  private static RegisteredTool registered(ToolSignature signature) {
    return RegisteredTool.of(signature, new ToolSchemaGenerator(JSON), new FixtureTools(), JSON);
  }
}
