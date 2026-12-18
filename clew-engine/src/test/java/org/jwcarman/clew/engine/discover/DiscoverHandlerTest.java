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

package org.jwcarman.clew.engine.discover;

import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.Error;
import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewTool;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.RecordingSink;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcRequest;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResult;
import org.jwcarman.clew.engine.tool.RegisteredTool;
import org.jwcarman.clew.engine.tool.ToolInvoker;
import org.jwcarman.clew.engine.tool.ToolRegistry;
import org.jwcarman.clew.engine.tool.ToolSchemaGenerator;
import org.jwcarman.clew.engine.tool.ToolSignature;
import org.jwcarman.clew.model.Implementation;
import org.jwcarman.clew.model.ProtocolVersion;
import org.jwcarman.clew.model.ServerCapabilities;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class DiscoverHandlerTest {

  private static final String SERVER_INFO_KEY = "io.modelcontextprotocol/serverInfo";
  private static final RequestContext CTX = new RequestContext(ProtocolVersion.CURRENT, Map.of());
  private static final SchemaRegistry SCHEMAS =
      SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);

  public static class Tools {
    @ClewTool
    public String ping() {
      return "pong";
    }
  }

  private final JsonMapper json = JsonMapper.builder().build();
  private final Implementation info =
      new Implementation("demo", "Demo Server", "1.2.3", null, null, null);

  private JsonNode discover(ServerCapabilities capabilities) {
    MethodRegistry methods = new MethodRegistry();
    new DiscoverHandler(info, capabilities, json).registerWith(methods);
    RecordingSink sink = new RecordingSink();
    new ClewEngine(methods)
        .handle(
            new JsonRpcRequest(
                json.getNodeFactory().numberNode(1), "server/discover", json.readTree("{}")),
            CTX,
            sink);
    assertThat(sink.responses()).hasSize(1);
    return ((JsonRpcResult) sink.responses().get(0)).result();
  }

  private static List<Error> validate(JsonNode node) {
    Schema schema =
        SCHEMAS.getSchema(SchemaLocation.of("classpath:mcp/schema.json#/$defs/DiscoverResult"));
    return schema.validate(node.toString(), InputFormat.JSON);
  }

  private ToolRegistry registryWithOneTool() throws NoSuchMethodException {
    Method m = Tools.class.getDeclaredMethod("ping");
    ToolSignature sig = ToolSignature.of(m, Tools.class);
    ToolRegistry tools = new ToolRegistry();
    tools.register(
        new RegisteredTool(
            sig,
            new ToolSchemaGenerator(json).inputSchema(sig),
            null,
            new ToolInvoker(sig, new Tools(), json)));
    return tools;
  }

  @Nested
  class Result {

    @Test
    void reports_only_protocol_version_2026_07_28() {
      JsonNode result = discover(new ServerCapabilities(null, null, null, null, null, null));

      assertThat(result.get("supportedVersions")).hasSize(1);
      assertThat(result.get("supportedVersions").get(0).asString()).isEqualTo("2026-07-28");
    }

    @Test
    void reports_server_info() {
      JsonNode result = discover(new ServerCapabilities(null, null, null, null, null, null));

      JsonNode reported = result.get("_meta").get(SERVER_INFO_KEY);
      assertThat(reported.get("name").asString()).isEqualTo("demo");
      assertThat(reported.get("title").asString()).isEqualTo("Demo Server");
      assertThat(reported.get("version").asString()).isEqualTo("1.2.3");
    }

    @Test
    void reports_capabilities_as_given() {
      ServerCapabilities given =
          new ServerCapabilities(null, null, null, null, new ServerCapabilities.Tools(true), null);

      JsonNode result = discover(given);

      assertThat(result.get("capabilities").get("tools").get("listChanged").asBoolean()).isTrue();
    }

    @Test
    void uses_complete_result_type_and_conservative_caching() {
      JsonNode result = discover(new ServerCapabilities(null, null, null, null, null, null));

      assertThat(result.get("resultType").asString()).isEqualTo("complete");
      assertThat(result.get("ttlMs").asInt()).isZero();
      assertThat(result.get("cacheScope").asString()).isEqualTo("private");
      assertThat(result.has("instructions")).isFalse();
    }

    @Test
    void result_validates_against_schema_json() throws NoSuchMethodException {
      JsonNode result = discover(DiscoverHandler.capabilitiesFor(registryWithOneTool()));

      assertThat(validate(result)).isEmpty();
    }

    @Test
    void validation_fails_without_result_type() {
      ObjectNode copy =
          ((ObjectNode) discover(new ServerCapabilities(null, null, null, null, null, null)))
              .deepCopy();
      copy.remove("resultType");

      assertThat(validate(copy)).isNotEmpty();
    }
  }

  @Nested
  class CapabilitiesFor {

    @Test
    void advertises_tools_capability_when_tools_registered() throws NoSuchMethodException {
      ServerCapabilities capabilities = DiscoverHandler.capabilitiesFor(registryWithOneTool());

      assertThat(capabilities.tools()).isNotNull();
      assertThat(capabilities.tools().listChanged()).isFalse();
      assertThat(capabilities.prompts()).isNull();
      assertThat(capabilities.resources()).isNull();
      assertThat(capabilities.completions()).isNull();
    }

    @Test
    void omits_tools_capability_when_no_tools() {
      ServerCapabilities capabilities = DiscoverHandler.capabilitiesFor(new ToolRegistry());

      assertThat(capabilities.tools()).isNull();
    }
  }
}
