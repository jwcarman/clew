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
import org.jwcarman.clew.engine.access.HandlerAccess;
import org.jwcarman.clew.engine.apps.AppViews;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.encryption.EncryptionKeys;
import org.jwcarman.clew.engine.handler.ExceptionTranslators;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.engine.observe.ClewObservations;
import org.jwcarman.clew.engine.replay.ElicitationShapes;
import org.jwcarman.clew.engine.replay.Replay;
import org.jwcarman.clew.engine.replay.ReplaySettings;
import org.jwcarman.clew.engine.replay.RequestStateCodec;
import org.jwcarman.clew.engine.replay.Round;
import org.jwcarman.clew.engine.tool.RegisteredTool;
import org.jwcarman.clew.engine.tool.ToolHandlers;
import org.jwcarman.clew.engine.tool.ToolRegistry;
import org.jwcarman.clew.engine.tool.ToolResultMapper;
import org.jwcarman.clew.engine.tool.ToolSchemaGenerator;
import org.jwcarman.clew.engine.tool.ToolSignature;
import org.jwcarman.clew.model.server.Implementation;
import org.jwcarman.clew.model.server.ProtocolVersion;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Builds the engine and the request bytes that the benchmarks share, without Spring. */
final class Fixtures {

  /** Clew's own mapper, which writes only the MCP wire. */
  private static final JsonMapper WIRE = JsonRpcCodec.wireMapper();

  /** The application's mapper, standing in for Boot's: it binds and writes every typed value. */
  private static final JsonMapper APP = JsonMapper.builder().build();

  /** The bean every ungated fixture tool runs on. */
  private static final FixtureTools BEAN = new FixtureTools();

  private static final String VERSION_KEY = "io.modelcontextprotocol/protocolVersion";
  private static final String CAPABILITIES_KEY = "io.modelcontextprotocol/clientCapabilities";

  private Fixtures() {}

  /**
   * The server info the auto-configured engine stamps on every response by default: name, version
   * and no icons.
   */
  private static final Implementation SERVER_INFO =
      new Implementation("clew-benchmarks", null, "0.1.0", null, null, null);

  /**
   * Returns an engine whose registry holds the given tools, wired as the auto-configuration does:
   * the wire mapper for the wire and the application mapper for every typed value, and the server
   * info stamped on every response. When {@code ClewEngineAutoConfiguration} changes how it builds
   * these, change this to match.
   */
  static ClewEngine engine(List<RegisteredTool> tools) {
    ToolRegistry registry = new ToolRegistry();
    tools.forEach(registry::register);
    ExceptionTranslators translators = new ExceptionTranslators(List.of());
    Replay replay =
        new Replay(
            new RequestStateCodec(EncryptionKeys.ephemeral(), WIRE),
            new Round.Services(new ElicitationShapes(APP), APP, WIRE, ReplaySettings.DEFAULTS),
            Clock.systemUTC());
    MethodRegistry methods = new MethodRegistry();
    new ToolHandlers(
            registry,
            new ToolResultMapper(APP),
            translators,
            new HandlerFailures(translators, WIRE, APP),
            WIRE,
            replay,
            new ToolHandlers.Options(null, true, AppViews.none()))
        .registerWith(methods);
    return new ClewEngine(methods, WIRE.valueToTree(SERVER_INFO), ClewObservations.NOOP);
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
            original.handler(),
            original.app()));
  }

  /**
   * Returns {@code tool} run on {@code bean}, behind the gate {@code access} gives its handler on
   * that bean, as the handler scanner registers a tool of a proxied bean.
   */
  static RegisteredTool gated(RegisteredTool tool, HandlerAccess access, Object bean) {
    return registered(tool.signature(), bean)
        .withGate(access.gate(tool.signature().handler(), bean));
  }

  /** Returns the codec the transports use. */
  static JsonRpcCodec codec() {
    return new JsonRpcCodec(WIRE);
  }

  /** Returns the wire mapper, for the harness to read what the engine wrote. */
  static JsonMapper wire() {
    return WIRE;
  }

  /** Returns the request bytes of a {@code tools/call}; {@code arguments} may be null. */
  static byte[] toolsCall(String name, String arguments) {
    ObjectNode params = baseParams();
    params.put("name", name);
    if (arguments != null) {
      params.set("arguments", APP.readTree(arguments));
    }
    return request("tools/call", params);
  }

  /** Returns the request bytes of a {@code tools/list}. */
  static byte[] toolsList() {
    return request("tools/list", baseParams());
  }

  private static byte[] request(String method, ObjectNode params) {
    ObjectNode request = WIRE.createObjectNode();
    request.put("jsonrpc", "2.0");
    request.put("id", 1);
    request.put("method", method);
    request.set("params", params);
    return WIRE.writeValueAsBytes(request);
  }

  private static ObjectNode baseParams() {
    ObjectNode meta = WIRE.createObjectNode();
    meta.put(VERSION_KEY, ProtocolVersion.CURRENT);
    meta.set(CAPABILITIES_KEY, WIRE.createObjectNode());
    ObjectNode params = WIRE.createObjectNode();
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
    return registered(signature, BEAN);
  }

  private static RegisteredTool registered(ToolSignature signature, Object bean) {
    return RegisteredTool.of(signature, new ToolSchemaGenerator(APP), bean, APP, false);
  }
}
