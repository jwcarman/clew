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
import io.swagger.v3.oas.annotations.media.Schema;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.completion.ClewCompletion;
import org.jwcarman.clew.api.prompt.ClewPrompt;
import org.jwcarman.clew.api.resource.ClewResource;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.engine.RecordingSink;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.TestEngines;
import org.jwcarman.clew.engine.apps.AppsExtension;
import org.jwcarman.clew.engine.completion.CompletionRegistry;
import org.jwcarman.clew.engine.completion.CompletionSignature;
import org.jwcarman.clew.engine.completion.RegisteredCompletion;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.handler.DefaultStringConverter;
import org.jwcarman.clew.engine.handler.HandlerInvoker;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcRequest;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResult;
import org.jwcarman.clew.engine.prompt.PromptRegistry;
import org.jwcarman.clew.engine.prompt.PromptSignature;
import org.jwcarman.clew.engine.prompt.RegisteredPrompt;
import org.jwcarman.clew.engine.resource.RegisteredResource;
import org.jwcarman.clew.engine.resource.ResourceRegistry;
import org.jwcarman.clew.engine.resource.ResourceSignature;
import org.jwcarman.clew.engine.task.wire.TasksExtension;
import org.jwcarman.clew.engine.tool.RegisteredTool;
import org.jwcarman.clew.engine.tool.ToolRegistry;
import org.jwcarman.clew.engine.tool.ToolSchemaGenerator;
import org.jwcarman.clew.engine.tool.ToolSignature;
import org.jwcarman.clew.model.SpecSchema;
import org.jwcarman.clew.model.server.Implementation;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.jwcarman.clew.model.server.ServerCapabilities;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class DiscoverHandlerTest {

  private static final DefaultStringConverter STRINGS = new DefaultStringConverter();
  private static final String SERVER_INFO_KEY = "io.modelcontextprotocol/serverInfo";
  private static final RequestContext CTX =
      RequestContext.of(
          new RequestMeta(ProtocolVersion.CURRENT, JsonNodeFactory.instance.objectNode(), null));

  public static class Tools {
    @ClewTool(description = "Ping")
    public String ping() {
      return "pong";
    }
  }

  public static class Prompts {
    @ClewPrompt(description = "Hello")
    public String hello() {
      return "Hello";
    }

    @ClewPrompt(description = "Greeting")
    public String greeting(@Schema(description = "The name") String name) {
      return "Hello, " + name;
    }
  }

  public static class Completers {
    @ClewCompletion(prompt = "greeting", argument = "name")
    public List<String> names(String name) {
      return List.of(name);
    }
  }

  public static class Resources {
    @ClewResource(uri = "test://readme", description = "Readme")
    public String readme() {
      return "Read me";
    }
  }

  private final JsonMapper json = JsonMapper.builder().build();
  private final Implementation info =
      new Implementation("demo", "Demo Server", "1.2.3", null, null, null);

  private JsonNode discover(ServerCapabilities capabilities) {
    return discover(capabilities, null);
  }

  private JsonNode discover(ServerCapabilities capabilities, String instructions) {
    MethodRegistry methods = new MethodRegistry();
    new DiscoverHandler(info, capabilities, json, instructions).registerWith(methods);
    RecordingSink sink = new RecordingSink();
    TestEngines.engine(methods)
        .handle(
            new JsonRpcRequest(
                json.getNodeFactory().numberNode(1), "server/discover", json.readTree("{}")),
            CTX,
            sink);
    assertThat(sink.responses()).hasSize(1);
    return ((JsonRpcResult) sink.responses().get(0)).result();
  }

  private static List<Error> validate(JsonNode node) {
    return SpecSchema.definition("DiscoverResult").validate(node.toString(), InputFormat.JSON);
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
            new HandlerInvoker(sig.handler(), new Tools(), json),
            null));
    return tools;
  }

  private PromptRegistry registryWithOnePrompt() throws NoSuchMethodException {
    PromptRegistry prompts = new PromptRegistry();
    prompts.register(prompt(Prompts.class.getDeclaredMethod("hello")));
    prompts.register(prompt(Prompts.class.getDeclaredMethod("greeting", String.class)));
    return prompts;
  }

  private static RegisteredPrompt prompt(Method m) {
    return RegisteredPrompt.of(
        PromptSignature.of(m, Prompts.class, STRINGS), new Prompts(), STRINGS);
  }

  private ResourceRegistry registryWithOneResource() throws NoSuchMethodException {
    Method m = Resources.class.getDeclaredMethod("readme");
    ResourceRegistry resources = new ResourceRegistry();
    resources.register(
        RegisteredResource.of(ResourceSignature.of(m, Resources.class), new Resources()));
    return resources;
  }

  private static CompletionRegistry noCompletions() {
    return new CompletionRegistry(new PromptRegistry(), new ResourceRegistry());
  }

  private CompletionRegistry registryWithOneCompleter() throws NoSuchMethodException {
    PromptRegistry prompts = registryWithOnePrompt();
    ResourceRegistry resources = new ResourceRegistry();
    CompletionRegistry completions = new CompletionRegistry(prompts, resources);
    Method m = Completers.class.getDeclaredMethod("names", String.class);
    completions.register(
        RegisteredCompletion.of(
            CompletionSignature.of(m, Completers.class, STRINGS), new Completers(), STRINGS));
    return completions;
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
    void reports_instructions_when_given() {
      JsonNode result =
          discover(new ServerCapabilities(null, null, null, null, null, null), "Use search first.");

      assertThat(result.get("instructions").asString()).isEqualTo("Use search first.");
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
      JsonNode result =
          discover(
              DiscoverHandler.capabilitiesFor(
                  registryWithOneTool(),
                  registryWithOnePrompt(),
                  registryWithOneResource(),
                  noCompletions(),
                  Map.of()));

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
      ServerCapabilities capabilities =
          DiscoverHandler.capabilitiesFor(
              registryWithOneTool(),
              new PromptRegistry(),
              new ResourceRegistry(),
              noCompletions(),
              Map.of());

      assertThat(capabilities.tools()).isNotNull();
      assertThat(capabilities.tools().listChanged()).isFalse();
      assertThat(capabilities.prompts()).isNull();
      assertThat(capabilities.resources()).isNull();
      assertThat(capabilities.completions()).isNull();
    }

    @Test
    void omits_tools_capability_when_no_tools() {
      ServerCapabilities capabilities =
          DiscoverHandler.capabilitiesFor(
              new ToolRegistry(),
              new PromptRegistry(),
              new ResourceRegistry(),
              noCompletions(),
              Map.of());

      assertThat(capabilities.tools()).isNull();
    }

    @Test
    void prompts_capability_only_with_prompts() throws NoSuchMethodException {
      ServerCapabilities with =
          DiscoverHandler.capabilitiesFor(
              new ToolRegistry(),
              registryWithOnePrompt(),
              new ResourceRegistry(),
              noCompletions(),
              Map.of());
      ServerCapabilities without =
          DiscoverHandler.capabilitiesFor(
              new ToolRegistry(),
              new PromptRegistry(),
              new ResourceRegistry(),
              noCompletions(),
              Map.of());

      assertThat(with.prompts()).isEqualTo(new ServerCapabilities.Prompts(false));
      assertThat(with.tools()).isNull();
      assertThat(without.prompts()).isNull();
    }

    @Test
    void resources_capability_only_with_resources() throws NoSuchMethodException {
      ServerCapabilities with =
          DiscoverHandler.capabilitiesFor(
              new ToolRegistry(),
              new PromptRegistry(),
              registryWithOneResource(),
              noCompletions(),
              Map.of());
      ServerCapabilities without =
          DiscoverHandler.capabilitiesFor(
              new ToolRegistry(),
              new PromptRegistry(),
              new ResourceRegistry(),
              noCompletions(),
              Map.of());

      assertThat(with.resources()).isEqualTo(new ServerCapabilities.Resources(null, false));
      assertThat(with.tools()).isNull();
      assertThat(with.prompts()).isNull();
      assertThat(without.resources()).isNull();
    }

    @Test
    void the_resources_capability_validates_without_subscribe() throws NoSuchMethodException {
      JsonNode result =
          discover(
              DiscoverHandler.capabilitiesFor(
                  new ToolRegistry(),
                  new PromptRegistry(),
                  registryWithOneResource(),
                  noCompletions(),
                  Map.of()));

      assertThat(validate(result)).isEmpty();
      assertThat(result.get("capabilities").get("resources"))
          .hasToString("{\"listChanged\":false}");
    }

    @Test
    void completions_capability_only_with_completers() throws NoSuchMethodException {
      ServerCapabilities with =
          DiscoverHandler.capabilitiesFor(
              new ToolRegistry(),
              registryWithOnePrompt(),
              new ResourceRegistry(),
              registryWithOneCompleter(),
              Map.of());
      ServerCapabilities without =
          DiscoverHandler.capabilitiesFor(
              new ToolRegistry(),
              registryWithOnePrompt(),
              new ResourceRegistry(),
              noCompletions(),
              Map.of());

      assertThat(with.completions()).isEqualTo(ServerCapabilities.Completions.of());
      assertThat(without.completions()).isNull();
    }

    @Test
    void the_completions_capability_is_an_empty_object_and_validates()
        throws NoSuchMethodException {
      JsonNode result =
          discover(
              DiscoverHandler.capabilitiesFor(
                  new ToolRegistry(),
                  registryWithOnePrompt(),
                  new ResourceRegistry(),
                  registryWithOneCompleter(),
                  Map.of()));

      assertThat(validate(result)).isEmpty();
      assertThat(result.get("capabilities").get("completions")).hasToString("{}");
    }

    @Test
    void advertises_the_tasks_extension_only_with_task_tools() throws NoSuchMethodException {
      ServerCapabilities with =
          DiscoverHandler.capabilitiesFor(
              registryWithOneTool(),
              new PromptRegistry(),
              new ResourceRegistry(),
              noCompletions(),
              Map.of(TasksExtension.ID, Map.of()));
      ServerCapabilities without =
          DiscoverHandler.capabilitiesFor(
              registryWithOneTool(),
              new PromptRegistry(),
              new ResourceRegistry(),
              noCompletions(),
              Map.of());

      JsonNode advertised = discover(with);
      assertThat(advertised.get("capabilities").get("extensions"))
          .hasToString("{\"io.modelcontextprotocol/tasks\":{}}");
      assertThat(validate(advertised)).isEmpty();
      assertThat(without.extensions()).isNull();
      assertThat(discover(without).get("capabilities").has("extensions")).isFalse();
    }

    @Test
    void apps_entry_is_written_when_views_exist() throws NoSuchMethodException {
      Map<String, Map<String, Object>> extensions = new LinkedHashMap<>();
      extensions.put(AppsExtension.ID, Map.of("mimeTypes", List.of("text/html;profile=mcp-app")));

      JsonNode result =
          discover(
              DiscoverHandler.capabilitiesFor(
                  registryWithOneTool(),
                  new PromptRegistry(),
                  new ResourceRegistry(),
                  noCompletions(),
                  extensions));

      assertThat(result.get("capabilities").get("extensions"))
          .hasToString(
              "{\"io.modelcontextprotocol/ui\":{\"mimeTypes\":[\"text/html;profile=mcp-app\"]}}");
      assertThat(validate(result)).isEmpty();
    }

    @Test
    void no_extensions_member_without_tasks_or_views() throws NoSuchMethodException {
      ServerCapabilities capabilities =
          DiscoverHandler.capabilitiesFor(
              registryWithOneTool(),
              new PromptRegistry(),
              new ResourceRegistry(),
              noCompletions(),
              Map.of());

      assertThat(capabilities.extensions()).isNull();
      assertThat(discover(capabilities).get("capabilities").has("extensions")).isFalse();
    }

    @Test
    void tasks_and_apps_together() throws NoSuchMethodException {
      Map<String, Map<String, Object>> extensions = new LinkedHashMap<>();
      extensions.put(TasksExtension.ID, Map.of());
      extensions.put(AppsExtension.ID, Map.of("mimeTypes", List.of("text/html;profile=mcp-app")));

      JsonNode result =
          discover(
              DiscoverHandler.capabilitiesFor(
                  registryWithOneTool(),
                  new PromptRegistry(),
                  new ResourceRegistry(),
                  noCompletions(),
                  extensions));

      JsonNode written = result.get("capabilities").get("extensions");
      assertThat(written.propertyNames())
          .containsExactly("io.modelcontextprotocol/tasks", "io.modelcontextprotocol/ui");
      assertThat(written.get("io.modelcontextprotocol/ui").get("mimeTypes").get(0).asString())
          .isEqualTo("text/html;profile=mcp-app");
      assertThat(validate(result)).isEmpty();
    }
  }
}
