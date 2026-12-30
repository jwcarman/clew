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
import static org.jwcarman.clew.engine.Received.asReceived;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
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
import org.jwcarman.clew.model.apps.AppViewMeta;
import org.jwcarman.clew.model.resource.ReadResourceResult;
import org.jwcarman.clew.model.resource.Resource;
import org.jwcarman.clew.model.resource.TextResourceContents;
import org.jwcarman.clew.model.server.ProtocolVersion;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/** Static resources that {@code resources/list} leaves out but {@code resources/read} serves. */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ResourceHandlersStaticTest {

  private static final String APP_MIME = "text/html;profile=mcp-app";
  private static final String SKILL_URI = "skill://x/SKILL.md";
  private static final JsonMapper JSON = JsonMapper.builder().build();

  public static class Gated {
    @ClewResource(uri = "test://gated", description = "Nobody may see this")
    public String gated() {
      return "gated";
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

  private static StaticResource staticResource(String uri, String mime, boolean listed) {
    Resource descriptor = new Resource(uri, "r", null, null, mime, null, null, null, null);
    return new StaticResource(
        descriptor,
        () -> ReadResourceResult.of(TextResourceContents.of(uri, "body of " + uri)),
        false,
        listed);
  }

  private static RegisteredResource gatedMethod() {
    Method method =
        Arrays.stream(Gated.class.getDeclaredMethods())
            .filter(candidate -> candidate.getName().equals("gated"))
            .findFirst()
            .orElseThrow();
    return RegisteredResource.of(ResourceSignature.of(method, Gated.class), new Gated())
        .withGate(NOBODY);
  }

  private static MethodRegistry started(
      AppViews apps, List<StaticResource> statics, List<RegisteredResource> resources) {
    ResourceRegistry registry = new ResourceRegistry();
    resources.forEach(registry::register);
    statics.forEach(registry::register);
    MethodRegistry methods = new MethodRegistry();
    new ResourceHandlers(
            registry,
            new ResourceResultMapper(JSON),
            new HandlerFailures(new ExceptionTranslators(List.of()), JSON, JSON),
            JSON,
            TestReplays.replay(JSON),
            apps)
        .registerWith(methods);
    return methods;
  }

  private static JsonNode call(
      MethodRegistry methods, String method, String params, RequestContext ctx) {
    return asReceived(
        methods.find(method).orElseThrow().handle(JSON.readTree(params), ctx, new RecordingSink()));
  }

  private static List<String> listed(MethodRegistry methods, RequestContext ctx) {
    return call(methods, "resources/list", "{}", ctx)
        .get("resources")
        .valueStream()
        .map(resource -> resource.get("uri").asString())
        .toList();
  }

  @Nested
  class Unlisted {

    @Test
    void an_unlisted_static_is_not_listed_but_reads() {
      MethodRegistry methods =
          started(
              AppViews.none(),
              List.of(
                  staticResource("ui://a", APP_MIME, true),
                  staticResource(SKILL_URI, "text/markdown", false)),
              List.of());

      JsonNode read =
          call(methods, "resources/read", "{\"uri\":\"" + SKILL_URI + "\"}", PLAIN_CLIENT);

      assertThat(listed(methods, PLAIN_CLIENT)).containsExactly("ui://a");
      assertThat(read.at("/contents/0/text").asString()).isEqualTo("body of " + SKILL_URI);
    }

    @Test
    void only_unlisted_statics_still_answer_resources_list_with_an_empty_array() {
      MethodRegistry methods =
          started(
              AppViews.none(),
              List.of(staticResource(SKILL_URI, "text/markdown", false)),
              List.of());

      JsonNode result = call(methods, "resources/list", "{}", PLAIN_CLIENT);

      assertThat(result.get("resources").isArray()).isTrue();
      assertThat(result.get("resources")).isEmpty();
    }

    @Test
    void the_listing_stays_aligned_with_method_security() {
      MethodRegistry methods =
          started(
              AppViews.none(),
              List.of(
                  staticResource(SKILL_URI, "text/markdown", false),
                  staticResource("test://listed", "text/plain", true)),
              List.of(gatedMethod()));

      assertThat(listed(methods, PLAIN_CLIENT)).containsExactly("test://listed");
    }

    @Test
    void filtered_views_still_hide_from_plain_clients_beside_unlisted_statics() {
      AppViews filtered =
          new AppViews(
              AppListing.FILTERED,
              Map.of(),
              Map.of("ui://a", new AppViewMeta(null, null, "configured.example", null)));
      MethodRegistry methods =
          started(
              filtered,
              List.of(
                  staticResource(SKILL_URI, "text/markdown", false),
                  staticResource("ui://a", APP_MIME, true),
                  staticResource("test://plain", "text/plain", true)),
              List.of());

      assertThat(listed(methods, PLAIN_CLIENT)).containsExactly("test://plain");
      assertThat(listed(methods, UI_CLIENT)).containsExactly("ui://a", "test://plain");
    }
  }
}
