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
package org.jwcarman.clew.engine.resource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.jwcarman.clew.engine.Received.asReceived;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.resource.ClewResource;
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
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.model.apps.AppViewMeta;
import org.jwcarman.clew.model.resource.BlobResourceContents;
import org.jwcarman.clew.model.resource.ReadResourceResult;
import org.jwcarman.clew.model.resource.Resource;
import org.jwcarman.clew.model.resource.TextResourceContents;
import org.jwcarman.clew.model.server.ProtocolVersion;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/** Views as resources: static ones, method ones, and how the listing shows them. */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ResourceHandlersAppsTest {

  private static final String APP_MIME = "text/html;profile=mcp-app";
  private static final JsonMapper JSON = JsonMapper.builder().build();

  public static class Views {
    @ClewResource(uri = "ui://map", description = "The map")
    public TextResourceContents map() {
      return TextResourceContents.of("elsewhere://x", "<p>map</p>").withMimeType("text/plain");
    }

    @ClewResource(uri = "ui://own", description = "Own meta")
    public TextResourceContents own() {
      return TextResourceContents.of("ui://own", "<p>own</p>")
          .withUi(new AppViewMeta(null, null, "own.example", null));
    }

    @ClewResource(uri = "ui://bordered", description = "Bordered")
    public TextResourceContents bordered() {
      return TextResourceContents.of("ui://bordered", "<p>bordered</p>")
          .withUi(
              new AppViewMeta(
                  new AppViewMeta.Csp(List.of("https://api.example"), null, null, null),
                  null,
                  null,
                  true));
    }

    @ClewResource(uri = "ui://blob", description = "A blob")
    public List<BlobResourceContents> blob() {
      return List.of(BlobResourceContents.of("elsewhere://y", "AAEC"));
    }

    @ClewResource(uri = "ui://tagged", description = "Other meta")
    public TextResourceContents tagged() {
      return TextResourceContents.of("ui://tagged", "<p>tagged</p>").withMeta(Map.of("k", "v"));
    }

    @ClewResource(uri = "ui://many", description = "Several items")
    public List<TextResourceContents> many() {
      return List.of(
          TextResourceContents.of("elsewhere://a", "<p>a</p>").withMimeType("text/plain"),
          TextResourceContents.of("elsewhere://b", "<p>b</p>").withMimeType("text/plain"));
    }

    @ClewResource(uri = "ui://secret", description = "Secret")
    public String secret() {
      return "<p>secret</p>";
    }

    @ClewResource(uri = "test://plain", description = "Not a view")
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

  private static final RequestContext UI_CLIENT =
      client("{\"io.modelcontextprotocol/ui\":{\"mimeTypes\":[\"text/html;profile=mcp-app\"]}}");
  private static final RequestContext PLAIN_CLIENT = client("{}");

  private static RequestContext client(String extensions) {
    ObjectNode capabilities = JsonNodeFactory.instance.objectNode();
    capabilities.set("extensions", JSON.readTree(extensions));
    return RequestContext.of(new RequestMeta(ProtocolVersion.CURRENT, capabilities, null));
  }

  private final AtomicInteger supplierCalls = new AtomicInteger();

  private StaticResource staticView(String uri, boolean reloads) {
    Map<String, Object> meta = Map.of("ui", Map.of("domain", "static.example"));
    Resource descriptor =
        new Resource(uri, "weather", null, "A view", APP_MIME, null, null, null, meta);
    return new StaticResource(
        descriptor,
        () -> {
          int call = supplierCalls.incrementAndGet();
          return ReadResourceResult.of(
              TextResourceContents.of(uri, "<p>call " + call + "</p>").withMimeType(APP_MIME));
        },
        reloads);
  }

  private static StaticResource failingStatic(String uri, boolean reloads) {
    return new StaticResource(
        new Resource(uri, "broken", null, null, APP_MIME, null, null, null, null),
        () -> {
          throw new IllegalArgumentException("no content today");
        },
        reloads);
  }

  private static Method method(String name) {
    return Arrays.stream(Views.class.getDeclaredMethods())
        .filter(m -> m.getName().equals(name))
        .findFirst()
        .orElseThrow();
  }

  private static RegisteredResource view(String name, boolean gated) {
    RegisteredResource resource =
        RegisteredResource.of(ResourceSignature.of(method(name), Views.class), new Views());
    return gated ? resource.withGate(NOBODY) : resource;
  }

  private static MethodRegistry started(
      AppViews apps, List<StaticResource> statics, List<RegisteredResource> resources) {
    return started(apps, statics, resources, JSON);
  }

  private static MethodRegistry started(
      AppViews apps,
      List<StaticResource> statics,
      List<RegisteredResource> resources,
      JsonMapper binding) {
    ResourceRegistry registry = new ResourceRegistry();
    resources.forEach(registry::register);
    statics.forEach(registry::register);
    MethodRegistry methods = new MethodRegistry();
    ExceptionTranslators none = new ExceptionTranslators(List.of());
    new ResourceHandlers(
            registry,
            new ResourceResultMapper(binding),
            new HandlerFailures(none, JSON, JSON),
            JSON,
            TestReplays.replay(JSON),
            apps)
        .registerWith(methods);
    return methods;
  }

  private static AppViews views(AppListing listing, String... plainUris) {
    return new AppViews(
        listing,
        Map.of(),
        Arrays.stream(plainUris)
            .collect(
                Collectors.toMap(
                    uri -> uri, uri -> new AppViewMeta(null, null, "configured.example", null))));
  }

  private static JsonNode call(
      MethodRegistry methods, String method, String params, RequestContext ctx) {
    return asReceived(
        methods.find(method).orElseThrow().handle(JSON.readTree(params), ctx, new RecordingSink()));
  }

  private static JsonNode read(MethodRegistry methods, String uri, RequestContext ctx) {
    return call(methods, "resources/read", "{\"uri\":\"" + uri + "\"}", ctx);
  }

  private static List<String> listed(MethodRegistry methods, RequestContext ctx) {
    return call(methods, "resources/list", "{}", ctx)
        .get("resources")
        .valueStream()
        .map(resource -> resource.get("uri").asString())
        .toList();
  }

  @Nested
  class StaticViews {

    @Test
    void read_returns_the_prebuilt_result() {
      MethodRegistry methods =
          started(AppViews.none(), List.of(staticView("ui://weather", false)), List.of());

      JsonNode result = read(methods, "ui://weather", PLAIN_CLIENT);

      assertThat(result.at("/contents/0/mimeType").asString()).isEqualTo(APP_MIME);
      read(methods, "ui://weather", PLAIN_CLIENT);
      assertThat(supplierCalls).hasValue(1);
    }

    @Test
    void a_reloading_view_reads_its_supplier_each_time() {
      MethodRegistry methods =
          started(AppViews.none(), List.of(staticView("ui://weather", true)), List.of());

      read(methods, "ui://weather", PLAIN_CLIENT);
      JsonNode second = read(methods, "ui://weather", PLAIN_CLIENT);

      assertThat(supplierCalls).hasValue(2);
      assertThat(second.at("/contents/0/text").asString()).isEqualTo("<p>call 2</p>");
    }

    @Test
    void a_non_reloading_static_that_cannot_be_built_fails_startup_naming_its_uri() {
      var broken = List.of(failingStatic("ui://broken", false));
      var none = AppViews.none();

      assertThatThrownBy(() -> started(none, broken, List.of()))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("Static resource 'ui://broken' could not be built at startup")
          .hasMessageContaining("no content today")
          .hasCauseInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void a_reloading_static_that_throws_on_read_is_a_protocol_failure_and_the_server_lives() {
      MethodRegistry methods =
          started(
              AppViews.none(),
              List.of(failingStatic("ui://broken", true), staticView("ui://weather", true)),
              List.of());

      assertThatThrownBy(() -> read(methods, "ui://broken", PLAIN_CLIENT))
          .isInstanceOf(JsonRpcException.InternalError.class);
      assertThat(read(methods, "ui://weather", PLAIN_CLIENT).at("/contents/0/text").asString())
          .isEqualTo("<p>call 1</p>");
    }

    @Test
    void an_unregistered_ui_uri_is_not_found() {
      MethodRegistry methods =
          started(AppViews.none(), List.of(staticView("ui://weather", false)), List.of());

      assertThatThrownBy(() -> read(methods, "ui://other", PLAIN_CLIENT))
          .isInstanceOf(JsonRpcException.class)
          .hasMessageContaining("Resource not found");
    }

    @Test
    void a_view_is_listed_with_its_ui_meta() {
      MethodRegistry methods =
          started(
              views(AppListing.ALL, "ui://weather"),
              List.of(staticView("ui://weather", false)),
              List.of());

      JsonNode entry = call(methods, "resources/list", "{}", PLAIN_CLIENT).get("resources").get(0);

      assertThat(entry.get("mimeType").asString()).isEqualTo(APP_MIME);
      assertThat(entry.at("/_meta/ui/domain").asString()).isEqualTo("static.example");
    }

    @Test
    void the_engine_never_rewrites_a_statics_result() {
      MethodRegistry methods =
          started(
              views(AppListing.ALL, "ui://weather"),
              List.of(staticView("ui://weather", false)),
              List.of());

      assertThat(read(methods, "ui://weather", PLAIN_CLIENT).at("/contents/0").has("_meta"))
          .isFalse();
    }

    @Test
    void filtered_hides_views_from_plain_clients_but_read_still_works() {
      MethodRegistry methods =
          started(
              views(AppListing.FILTERED, "ui://weather"),
              List.of(staticView("ui://weather", false)),
              List.of(view("plain", false)));

      assertThat(listed(methods, PLAIN_CLIENT)).containsExactly("test://plain");
      assertThat(listed(methods, UI_CLIENT)).containsExactly("test://plain", "ui://weather");
      assertThat(read(methods, "ui://weather", PLAIN_CLIENT).at("/contents/0/text").asString())
          .isEqualTo("<p>call 1</p>");
    }

    @Test
    void a_versioned_view_is_still_a_view() {
      MethodRegistry methods =
          started(
              views(AppListing.FILTERED),
              List.of(staticView("ui://weather?v=0123456789ab", false)),
              List.of());

      assertThat(listed(methods, PLAIN_CLIENT)).isEmpty();
      assertThat(listed(methods, UI_CLIENT)).containsExactly("ui://weather?v=0123456789ab");
    }

    @Test
    void all_lists_views_to_every_client() {
      MethodRegistry methods =
          started(
              views(AppListing.ALL, "ui://weather"),
              List.of(staticView("ui://weather", false)),
              List.of());

      assertThat(listed(methods, PLAIN_CLIENT)).containsExactly("ui://weather");
    }
  }

  @Nested
  class MethodViews {

    @Test
    void content_items_get_the_views_uri_and_mime_type() {
      MethodRegistry methods =
          started(
              views(AppListing.ALL), List.of(), List.of(view("map", false), view("blob", false)));

      JsonNode text = read(methods, "ui://map", PLAIN_CLIENT).at("/contents/0");
      JsonNode blob = read(methods, "ui://blob", PLAIN_CLIENT).at("/contents/0");

      assertThat(text.get("uri").asString()).isEqualTo("ui://map");
      assertThat(text.get("mimeType").asString()).isEqualTo(APP_MIME);
      assertThat(blob.get("uri").asString()).isEqualTo("ui://blob");
      assertThat(blob.get("mimeType").asString()).isEqualTo(APP_MIME);
    }

    @Test
    void every_item_of_a_multi_item_view_is_forced_to_the_views_uri_and_mime_type() {
      MethodRegistry methods =
          started(views(AppListing.ALL), List.of(), List.of(view("many", false)));

      JsonNode contents = read(methods, "ui://many", PLAIN_CLIENT).get("contents");

      assertThat(contents).hasSize(2);
      contents.forEach(item -> {
        assertThat(item.get("uri").asString()).isEqualTo("ui://many");
        assertThat(item.get("mimeType").asString()).isEqualTo(APP_MIME);
      });
    }

    @Test
    void a_string_view_is_served_as_the_app_mime_type() {
      MethodRegistry methods =
          started(views(AppListing.ALL), List.of(), List.of(view("secret", false)));

      assertThat(read(methods, "ui://secret", PLAIN_CLIENT).at("/contents/0/mimeType").asString())
          .isEqualTo(APP_MIME);
    }

    @Test
    void configured_meta_is_added_to_items_without_their_own() {
      MethodRegistry methods =
          started(views(AppListing.ALL, "ui://map"), List.of(), List.of(view("map", false)));

      assertThat(
              read(methods, "ui://map", PLAIN_CLIENT).at("/contents/0/_meta/ui/domain").asString())
          .isEqualTo("configured.example");
    }

    @Test
    void configured_meta_is_added_to_a_blob_item_too() {
      MethodRegistry methods =
          started(views(AppListing.ALL, "ui://blob"), List.of(), List.of(view("blob", false)));

      assertThat(
              read(methods, "ui://blob", PLAIN_CLIENT).at("/contents/0/_meta/ui/domain").asString())
          .isEqualTo("configured.example");
    }

    @Test
    void configured_meta_is_added_beside_an_items_other_meta_keys() {
      MethodRegistry methods =
          started(views(AppListing.ALL, "ui://tagged"), List.of(), List.of(view("tagged", false)));

      JsonNode meta = read(methods, "ui://tagged", PLAIN_CLIENT).at("/contents/0/_meta");

      assertThat(meta.get("k").asString()).isEqualTo("v");
      assertThat(meta.at("/ui/domain").asString()).isEqualTo("configured.example");
    }

    @Test
    void an_items_own_ui_meta_replaces_the_configured_one_whole() {
      MethodRegistry methods =
          started(views(AppListing.ALL, "ui://own"), List.of(), List.of(view("own", false)));

      JsonNode ui = read(methods, "ui://own", PLAIN_CLIENT).at("/contents/0/_meta/ui");

      assertThat(ui.get("domain").asString()).isEqualTo("own.example");
    }

    @Test
    void an_items_own_ui_meta_keeps_its_spec_names_whatever_the_binding_mapper_does() {
      JsonMapper snakeCase =
          JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build();
      MethodRegistry methods =
          started(views(AppListing.ALL), List.of(), List.of(view("bordered", false)), snakeCase);

      JsonNode ui = read(methods, "ui://bordered", PLAIN_CLIENT).at("/contents/0/_meta/ui");

      assertThat(ui.has("prefers_border")).isFalse();
      assertThat(ui.has("prefersBorder")).isTrue();
      assertThat(ui.get("prefersBorder").asBoolean()).isTrue();
      assertThat(ui.at("/csp/connectDomains/0").asString()).isEqualTo("https://api.example");
    }

    @Test
    void the_listing_carries_the_configured_meta() {
      MethodRegistry methods =
          started(views(AppListing.ALL, "ui://map"), List.of(), List.of(view("map", false)));

      JsonNode entry = call(methods, "resources/list", "{}", PLAIN_CLIENT).get("resources").get(0);

      assertThat(entry.get("mimeType").asString()).isEqualTo(APP_MIME);
      assertThat(entry.at("/_meta/ui/domain").asString()).isEqualTo("configured.example");
    }

    @Test
    void filtered_hides_a_method_view_from_plain_clients() {
      MethodRegistry methods =
          started(
              views(AppListing.FILTERED, "ui://map"),
              List.of(),
              List.of(view("map", false), view("plain", false)));

      assertThat(listed(methods, PLAIN_CLIENT)).containsExactly("test://plain");
      assertThat(listed(methods, UI_CLIENT)).containsExactly("ui://map", "test://plain");
    }

    @Test
    void a_resource_that_is_not_a_view_is_left_alone() {
      MethodRegistry methods =
          started(views(AppListing.ALL, "ui://map"), List.of(), List.of(view("plain", false)));

      JsonNode content = read(methods, "test://plain", PLAIN_CLIENT).at("/contents/0");

      assertThat(content.get("uri").asString()).isEqualTo("test://plain");
      assertThat(content.has("_meta")).isFalse();
    }

    @Test
    void method_security_still_applies() {
      MethodRegistry methods =
          started(views(AppListing.ALL), List.of(), List.of(view("secret", true)));

      assertThat(listed(methods, UI_CLIENT)).isEmpty();
      assertThatThrownBy(() -> read(methods, "ui://secret", UI_CLIENT))
          .isInstanceOf(JsonRpcException.class)
          .hasMessageContaining("Resource not found");
    }
  }
}
