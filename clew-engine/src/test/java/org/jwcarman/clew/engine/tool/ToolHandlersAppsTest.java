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
package org.jwcarman.clew.engine.tool;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.AppVisibility;
import org.jwcarman.clew.api.ClewApp;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.ClewTool;
import org.jwcarman.clew.engine.RecordingSink;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.TestReplays;
import org.jwcarman.clew.engine.access.HandlerGate;
import org.jwcarman.clew.engine.apps.AppListing;
import org.jwcarman.clew.engine.apps.AppViews;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.handler.ExceptionTranslators;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.model.apps.AppViewMeta;
import org.jwcarman.clew.model.server.ProtocolVersion;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/** Tools that link to a view: their {@code _meta.ui} and the capability-filtered listing. */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ToolHandlersAppsTest {

  public static class Tools {
    @ClewApp("ui://weather")
    @ClewTool(name = "weather", description = "The weather")
    public String weather() {
      return "sunny";
    }

    @ClewApp(value = "ui://weather", visibility = AppVisibility.APP)
    @ClewTool(name = "enter_room", description = "Enter a room")
    public String enterRoom() {
      return "entered";
    }

    @ClewApp(
        value = "ui://weather",
        visibility = {AppVisibility.MODEL})
    @ClewTool(name = "model_only", description = "Model only")
    public String modelOnly() {
      return "model";
    }

    @ClewApp(value = "ui://secret", visibility = AppVisibility.APP)
    @ClewTool(name = "hidden_panel", description = "A panel nobody may use")
    public String hiddenPanel() {
      return "hidden";
    }

    @ClewTool(name = "plain", description = "No view")
    public String plain() {
      return "plain";
    }
  }

  private static final HandlerGate NOBODY =
      new HandlerGate() {
        @Override
        public boolean permits(ClewIdentity caller) {
          return false;
        }

        @Override
        public Object invoke(ClewIdentity caller, boolean taskRun, Supplier<Object> proceed) {
          return proceed.get();
        }
      };

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final RequestContext UI_CLIENT =
      client(
          "{\"io.modelcontextprotocol/ui\":{" + "\"mimeTypes\":[\"text/html;profile=mcp-app\"]}}");
  private static final RequestContext PLAIN_CLIENT = client("{}");

  private static RequestContext client(String extensions) {
    ObjectNode capabilities = JsonNodeFactory.instance.objectNode();
    capabilities.set("extensions", JSON.readTree(extensions));
    return RequestContext.of(new RequestMeta(ProtocolVersion.CURRENT, capabilities, null));
  }

  private static Method method(String name) {
    return Arrays.stream(Tools.class.getDeclaredMethods())
        .filter(m -> m.getName().equals(name))
        .findFirst()
        .orElseThrow();
  }

  private static MethodRegistry started(AppViews views, boolean gateHiddenPanel) {
    ToolSchemaGenerator schemas = new ToolSchemaGenerator(JSON);
    ToolRegistry tools = new ToolRegistry();
    Tools bean = new Tools();
    for (String name : List.of("weather", "enterRoom", "modelOnly", "hiddenPanel", "plain")) {
      RegisteredTool tool =
          RegisteredTool.of(
              ToolSignature.of(method(name), Tools.class), schemas, bean, JSON, false);
      tools.register(gateHiddenPanel && name.equals("hiddenPanel") ? tool.withGate(NOBODY) : tool);
    }
    MethodRegistry methods = new MethodRegistry();
    ExceptionTranslators none = new ExceptionTranslators(List.of());
    new ToolHandlers(
            tools,
            new ToolResultMapper(JSON),
            none,
            new HandlerFailures(none, JSON, JSON),
            JSON,
            TestReplays.replay(JSON),
            new ToolHandlers.Options(null, true, views))
        .registerWith(methods);
    return methods;
  }

  private static AppViews views(AppListing listing, Map<String, String> served) {
    return new AppViews(listing, served, Map.of("ui://weather", AppViewMeta.empty()));
  }

  private static JsonNode listTools(MethodRegistry methods, RequestContext ctx) {
    return methods
        .find("tools/list")
        .orElseThrow()
        .handle(JSON.readTree("{}"), ctx, new RecordingSink());
  }

  private static JsonNode toolNamed(MethodRegistry methods, String name, RequestContext ctx) {
    for (JsonNode tool : listTools(methods, ctx).get("tools")) {
      if (tool.get("name").asString().equals(name)) {
        return tool;
      }
    }
    throw new AssertionError("no tool " + name);
  }

  private static List<String> names(MethodRegistry methods, RequestContext ctx) {
    return listTools(methods, ctx)
        .get("tools")
        .valueStream()
        .map(tool -> tool.get("name").asString())
        .toList();
  }

  @Nested
  class Descriptors {

    private final MethodRegistry methods = started(views(AppListing.FILTERED, Map.of()), false);

    @Test
    void a_linked_tool_carries_its_resource_uri() {
      assertThat(toolNamed(methods, "weather", UI_CLIENT).get("_meta").toString())
          .isEqualTo("{\"ui\":{\"resourceUri\":\"ui://weather\"}}");
    }

    @Test
    void an_app_only_tool_states_its_visibility() {
      assertThat(toolNamed(methods, "enter_room", UI_CLIENT).at("/_meta/ui/visibility").toString())
          .isEqualTo("[\"app\"]");
    }

    @Test
    void a_model_only_tool_states_its_visibility() {
      assertThat(toolNamed(methods, "model_only", UI_CLIENT).at("/_meta/ui/visibility").toString())
          .isEqualTo("[\"model\"]");
    }

    @Test
    void the_served_uri_is_written_when_versioned() {
      MethodRegistry versioned =
          started(
              views(AppListing.FILTERED, Map.of("ui://weather", "ui://weather?v=0123456789ab")),
              false);

      assertThat(toolNamed(versioned, "weather", UI_CLIENT).at("/_meta/ui/resourceUri").asString())
          .isEqualTo("ui://weather?v=0123456789ab");
    }

    @Test
    void two_tools_sharing_a_view_keep_their_own_visibility() {
      JsonNode weather = toolNamed(methods, "weather", UI_CLIENT);
      JsonNode room = toolNamed(methods, "enter_room", UI_CLIENT);

      assertThat(weather.at("/_meta/ui/resourceUri").asString())
          .isEqualTo(room.at("/_meta/ui/resourceUri").asString());
      assertThat(weather.at("/_meta/ui").has("visibility")).isFalse();
      assertThat(room.at("/_meta/ui/visibility").toString()).isEqualTo("[\"app\"]");
    }

    @Test
    void an_unlinked_tool_has_no_meta() {
      assertThat(toolNamed(methods, "plain", UI_CLIENT).has("_meta")).isFalse();
    }

    @Test
    void never_writes_the_deprecated_flat_key_or_sandbox() {
      assertThat(listTools(methods, UI_CLIENT).toString())
          .doesNotContain("ui/resourceUri")
          .doesNotContain("sandbox");
    }
  }

  @Nested
  class Filtered {

    private final MethodRegistry methods = started(views(AppListing.FILTERED, Map.of()), true);

    @Test
    void a_client_without_the_extension_does_not_see_app_only_tools() {
      assertThat(names(methods, PLAIN_CLIENT)).containsExactly("weather", "model_only", "plain");
    }

    @Test
    void a_client_with_the_extension_sees_them() {
      assertThat(names(methods, UI_CLIENT))
          .containsExactly("weather", "enter_room", "model_only", "plain");
    }

    @Test
    void method_security_hiding_still_applies_to_apps_clients() {
      assertThat(names(methods, UI_CLIENT)).doesNotContain("hidden_panel");
    }

    @Test
    void calling_an_app_only_tool_without_the_extension_is_not_refused() {
      JsonNode result =
          methods
              .find("tools/call")
              .orElseThrow()
              .handle(
                  JSON.readTree("{\"name\":\"enter_room\"}"), PLAIN_CLIENT, new RecordingSink());

      assertThat(result.has("isError")).isFalse();
      assertThat(result.at("/content/0/text").asString()).isEqualTo("entered");
    }

    @Test
    void a_request_without_meta_counts_as_a_client_without_the_extension() {
      assertThat(
              methods
                  .find("tools/list")
                  .orElseThrow()
                  .handle(JSON.readTree("{}"), RequestContext.of(null), new RecordingSink())
                  .get("tools")
                  .valueStream()
                  .map(tool -> tool.get("name").asString()))
          .doesNotContain("enter_room");
    }
  }

  @Nested
  class All {

    private final MethodRegistry methods = started(views(AppListing.ALL, Map.of()), true);

    @Test
    void every_client_sees_app_only_tools() {
      assertThat(names(methods, PLAIN_CLIENT)).contains("enter_room");
      assertThat(names(methods, UI_CLIENT)).contains("enter_room");
    }

    @Test
    void method_security_hiding_still_applies() {
      assertThat(names(methods, PLAIN_CLIENT)).doesNotContain("hidden_panel");
    }
  }
}
