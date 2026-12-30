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

package org.jwcarman.clew.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.jwcarman.clew.autoconfigure.Received.asReceived;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.app.AppVisibility;
import org.jwcarman.clew.api.app.ClewApp;
import org.jwcarman.clew.api.prompt.ClewPrompt;
import org.jwcarman.clew.api.resource.ClewResource;
import org.jwcarman.clew.api.tool.ClewTask;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.ResponseSink;
import org.jwcarman.clew.engine.apps.AppsExtension;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import org.jwcarman.clew.engine.task.wire.TasksExtension;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewAppsScannerTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final RequestContext CTX =
      RequestContext.of(
          new RequestMeta(ProtocolVersion.CURRENT, JsonNodeFactory.instance.objectNode(), null));
  private static final String MAP = "ui://labyrinth/map";
  private static final String WEATHER = "ui://weather";

  private final ApplicationContextRunner runner =
      ClewTestRunners.applicationContext()
          .withConfiguration(AutoConfigurations.of(ClewEngineAutoConfiguration.class));

  /** {@code @ClewApp} on a method that is not a tool. */
  public static class AppWithoutTool {
    @ClewApp
    public String weather() {
      return "";
    }
  }

  /** A class-level {@code @ClewApp} on a bean with no tool, only a prompt. */
  @ClewApp(MAP)
  public static class ClassAppWithoutTools {
    @ClewPrompt(description = "Greeting")
    public String greeting(@Schema(description = "The name") String name) {
      return name;
    }
  }

  /** A class-level {@code @ClewApp} on a bean with no handler method at all. */
  @ClewApp(MAP)
  public static class ClassAppWithNothing {
    public String nothing() {
      return "";
    }
  }

  /** Links {@code ui://weather}, served from {@code classpath:ui/weather.html}. */
  public static class WeatherTool {
    @ClewTool(description = "Weather")
    @ClewApp
    public String weather() {
      return "sunny";
    }
  }

  /** Two tools linked to {@code ui://labyrinth/map} by the class; one only the view calls. */
  @ClewApp(MAP)
  public static class MapTools {
    @ClewTool(name = "show_map", description = "Shows the map")
    public String showMap() {
      return "map";
    }

    @ClewTool(name = "enter_room", description = "Enters a room")
    @ClewApp(value = MAP, visibility = AppVisibility.APP)
    public String enterRoom() {
      return "entered";
    }
  }

  /** A tool linked to a method view, which no file backs. */
  public static class GeneratedView {
    @ClewTool(description = "Report")
    @ClewApp("ui://report")
    public String report() {
      return "";
    }

    @ClewResource(uri = "ui://report", name = "report-view", description = "Report view")
    public String view() {
      return "<!doctype html><p>generated</p>";
    }
  }

  /** A task tool, so the tasks extension is advertised. */
  public static class Jobs {
    @ClewTool(description = "Export")
    @ClewTask
    public String export() {
      return "";
    }
  }

  /** A tool that links no view. */
  public static class PlainTool {
    @ClewTool(description = "Plain")
    public String plain() {
      return "";
    }
  }

  /** A resource that is not a view. */
  public static class PlainResource {
    @ClewResource(uri = "test://readme", name = "readme", description = "Readme")
    public String readme() {
      return "read me";
    }
  }

  /** Discards notifications and responses: the handlers under test only return their result. */
  private static final class NoSink implements ResponseSink {
    @Override
    public void notify(JsonRpcNotification n) {
      // nothing is sent in these tests
    }

    @Override
    public void respond(JsonRpcResponse r) {
      // nothing is sent in these tests
    }
  }

  private static JsonNode call(AssertableApplicationContext context, String method, String params) {
    return asReceived(
        context
            .getBean(MethodRegistry.class)
            .find(method)
            .orElseThrow(() -> new AssertionError("No handler for " + method))
            .handle(JSON.readTree(params), CTX, new NoSink()));
  }

  private static JsonNode entry(JsonNode list, String key, String value) {
    for (JsonNode item : list) {
      if (item.get(key).asString().equals(value)) {
        return item;
      }
    }
    throw new AssertionError("No entry with " + key + " " + value + " in " + list);
  }

  private static JsonNode tool(AssertableApplicationContext context, String name) {
    return entry(call(context, "tools/list", "{}").get("tools"), "name", name);
  }

  private static JsonNode listed(AssertableApplicationContext context, String uri) {
    return entry(call(context, "resources/list", "{}").get("resources"), "uri", uri);
  }

  private static JsonNode read(AssertableApplicationContext context, String uri) {
    return call(context, "resources/read", "{\"uri\":\"" + uri + "\"}");
  }

  private static JsonNode extensions(AssertableApplicationContext context) {
    return call(context, "server/discover", "{}").path("capabilities").path("extensions");
  }

  private static String messages(Throwable failure) {
    StringBuilder all = new StringBuilder();
    for (Throwable t = failure; t != null; t = t.getCause()) {
      all.append(t.getMessage()).append('\n');
    }
    return all.toString();
  }

  @Nested
  class Startup_checks {

    @Test
    void clew_app_on_a_method_without_clew_tool_fails() {
      runner
          .withBean("appWithoutTool", AppWithoutTool.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(messages(context.getStartupFailure()))
                .contains(
                    "Bean 'appWithoutTool': method "
                        + AppWithoutTool.class.getName()
                        + ".weather is annotated with @ClewApp but not with @ClewTool. Add"
                        + " @ClewTool, which makes it a tool, or remove @ClewApp.");
          });
    }

    @Test
    void a_class_level_clew_app_without_tools_fails() {
      runner
          .withBean("classApp", ClassAppWithoutTools.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(messages(context.getStartupFailure()))
                .contains(
                    "Bean 'classApp': class "
                        + ClassAppWithoutTools.class.getName()
                        + " is annotated with @ClewApp but has no @ClewTool method. Add @ClewTool"
                        + " to the methods the view's tools are, or remove @ClewApp.");
          });
    }

    @Test
    void a_class_level_clew_app_on_a_bean_with_no_handlers_fails() {
      runner
          .withBean("nothing", ClassAppWithNothing.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(messages(context.getStartupFailure()))
                .contains("is annotated with @ClewApp but has no @ClewTool method");
          });
    }

    @Test
    void a_missing_view_file_fails_startup() {
      runner
          .withBean(PlainTool.class)
          .withBean(Missing.class)
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(messages(context.getStartupFailure()))
                .contains(
                    "View 'ui://missing' (linked by tool 'missing'): classpath:ui/missing.html was"
                        + " not found");
          });
    }

    @Test
    void a_negative_size_warning_fails_startup() {
      runner
          .withPropertyValues("clew.apps.size-warning=-1B")
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(messages(context.getStartupFailure()))
                .contains("clew.apps.size-warning is -1 bytes");
          });
    }
  }

  /** Links {@code ui://missing}, which has no file. */
  public static class Missing {
    @ClewTool(description = "Missing")
    @ClewApp
    public String missing() {
      return "";
    }
  }

  @Nested
  class Linked_context {

    private ApplicationContextRunner linked() {
      return runner
          .withBean(WeatherTool.class)
          .withBean(MapTools.class)
          .withPropertyValues(
              "clew.apps.views.[labyrinth/map].title=The labyrinth",
              "clew.apps.views.[labyrinth/map].prefers-border=true");
    }

    @Test
    void tools_list_links_each_tool_to_its_view() {
      linked()
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(tool(context, "weather").at("/_meta/ui/resourceUri").asString())
                .isEqualTo(WEATHER);
            assertThat(tool(context, "show_map").at("/_meta/ui"))
                .hasToString("{\"resourceUri\":\"ui://labyrinth/map\"}");
            assertThat(tool(context, "enter_room").at("/_meta/ui"))
                .hasToString("{\"resourceUri\":\"ui://labyrinth/map\",\"visibility\":[\"app\"]}");
          });
    }

    @Test
    void resources_list_lists_the_views_with_their_metadata() {
      linked()
          .run(context -> {
            JsonNode map = listed(context, MAP);
            assertThat(map.get("name").asString()).isEqualTo("labyrinth/map");
            assertThat(map.get("title").asString()).isEqualTo("The labyrinth");
            assertThat(map.get("mimeType").asString()).isEqualTo(AppsExtension.MIME_TYPE);
            assertThat(map.at("/_meta/ui")).hasToString("{\"prefersBorder\":true}");
            JsonNode weather = listed(context, WEATHER);
            assertThat(weather.get("name").asString()).isEqualTo("weather");
            assertThat(weather.has("_meta")).isFalse();
          });
    }

    @Test
    void resources_read_serves_the_file_cached_publicly() {
      linked()
          .run(context -> {
            JsonNode result = read(context, MAP);
            assertThat(result.get("cacheScope").asString()).isEqualTo("public");
            assertThat(result.get("ttlMs").asLong()).isEqualTo(3_600_000L);
            JsonNode contents = result.at("/contents/0");
            assertThat(contents.get("uri").asString()).isEqualTo(MAP);
            assertThat(contents.get("mimeType").asString()).isEqualTo(AppsExtension.MIME_TYPE);
            assertThat(contents.get("text").asString())
                .isEqualTo("<!DOCTYPE html>\n<html><body>The labyrinth</body></html>\n");
            assertThat(contents.at("/_meta/ui")).hasToString("{\"prefersBorder\":true}");
          });
    }

    @Test
    void server_discover_advertises_the_apps_extension() {
      linked()
          .run(context ->
              assertThat(extensions(context).path(AppsExtension.ID))
                  .hasToString("{\"mimeTypes\":[\"text/html;profile=mcp-app\"]}"));
    }

    @Test
    void the_apps_entry_follows_the_tasks_entry() {
      linked()
          .withBean(Jobs.class)
          .run(context -> {
            List<String> names = new ArrayList<>(extensions(context).propertyNames());
            assertThat(names).containsExactly(TasksExtension.ID, AppsExtension.ID);
          });
    }

    @Test
    void a_versioned_view_is_linked_and_read_under_its_versioned_uri() {
      linked()
          .withPropertyValues("clew.apps.versioned-uris=true")
          .run(context -> {
            String served = tool(context, "weather").at("/_meta/ui/resourceUri").asString();
            assertThat(served).matches("ui://weather\\?v=[0-9a-f]{12}");
            assertThat(read(context, served).at("/contents/0/uri").asString()).isEqualTo(served);
            assertThat(listed(context, served).get("name").asString()).isEqualTo("weather");
          });
    }
  }

  @Nested
  class Method_views {

    @Test
    void a_method_view_needs_no_file_and_gets_the_configured_metadata() {
      runner
          .withBean(GeneratedView.class)
          .withPropertyValues("clew.apps.views.[report].domain=report.example")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(listed(context, "ui://report").at("/_meta/ui"))
                .hasToString("{\"domain\":\"report.example\"}");
            assertThat(read(context, "ui://report").at("/contents/0/_meta/ui"))
                .hasToString("{\"domain\":\"report.example\"}");
            assertThat(extensions(context).has(AppsExtension.ID)).isTrue();
          });
    }
  }

  @Nested
  class Without_views {

    @Test
    void server_discover_has_no_apps_entry() {
      runner
          .withBean(PlainTool.class)
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(extensions(context).has(AppsExtension.ID)).isFalse();
          });
    }

    @Test
    void a_resource_that_is_not_a_view_adds_no_apps_entry() {
      runner
          .withBean(PlainResource.class)
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(extensions(context).has(AppsExtension.ID)).isFalse();
          });
    }
  }
}
