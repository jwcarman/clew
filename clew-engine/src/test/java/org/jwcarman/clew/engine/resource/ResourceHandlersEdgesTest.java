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

import io.swagger.v3.oas.annotations.media.Schema;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.ClewIcon;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.Progress;
import org.jwcarman.clew.api.resource.ClewResource;
import org.jwcarman.clew.api.resource.ClewResourceContext;
import org.jwcarman.clew.api.resource.ClewResourceTemplate;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.RecordingSink;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.TestEngines;
import org.jwcarman.clew.engine.TestReplays;
import org.jwcarman.clew.engine.access.HandlerGate;
import org.jwcarman.clew.engine.apps.AppViews;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.handler.DefaultStringConverter;
import org.jwcarman.clew.engine.handler.ExceptionTranslators;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.handler.StringConverter;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcError;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcRequest;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResult;
import org.jwcarman.clew.model.server.ProtocolVersion;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ResourceHandlersEdgesTest {

  private static final StringConverter STRINGS = new DefaultStringConverter();

  public static class Resources {
    @ClewResource(uri = "test://plain", description = "Plain")
    public String plain() {
      return "plain";
    }

    @ClewResource(uri = "test://iconic", description = "Iconic")
    @ClewIcon(src = "https://example.com/i.png")
    public String iconic() {
      return "iconic";
    }

    @ClewResource(uri = "test://progressing", description = "Progressing")
    public String progressing(ClewResourceContext ctx) {
      ctx.progress(Progress.of(1).withTotal(2));
      return "done";
    }

    @ClewResource(uri = "test://guarded", description = "Guarded")
    public String guarded() {
      return "guarded";
    }
  }

  public static class Templates {
    @ClewResourceTemplate(uriTemplate = "plain://{id}", description = "Plain")
    public String plain(@Schema(description = "The id") String id) {
      return id;
    }

    @ClewResourceTemplate(uriTemplate = "iconic://{id}", description = "Iconic")
    @ClewIcon(src = "https://example.com/t.png")
    public String iconic(@Schema(description = "The id") String id) {
      return id;
    }
  }

  /** Lists a resource but refuses every call to it. */
  private static final class Refusing implements HandlerGate {
    @Override
    public boolean permits(ClewIdentity caller) {
      return true;
    }

    @Override
    public boolean admits(ClewIdentity caller) {
      return false;
    }

    @Override
    public Object invoke(ClewIdentity caller, boolean taskRun, Supplier<Object> proceed) {
      return proceed.get();
    }
  }

  private final JsonMapper json = JsonMapper.builder().build();
  private final ResourceRegistry resources = new ResourceRegistry();
  private final MethodRegistry methods = new MethodRegistry();
  private final ClewEngine engine = TestEngines.engine(methods);
  private final RecordingSink sink = new RecordingSink();

  @BeforeEach
  void register_resources_and_handlers() {
    Resources bean = new Resources();
    Arrays.stream(Resources.class.getDeclaredMethods())
        .filter(m -> m.isAnnotationPresent(ClewResource.class))
        .sorted(Comparator.comparing(Method::getName))
        .forEach(m -> {
          RegisteredResource registered =
              RegisteredResource.of(ResourceSignature.of(m, Resources.class), bean);
          resources.register(
              m.getName().equals("guarded") ? registered.withGate(new Refusing()) : registered);
        });
    Templates templates = new Templates();
    Arrays.stream(Templates.class.getDeclaredMethods())
        .filter(m -> m.isAnnotationPresent(ClewResourceTemplate.class))
        .sorted(Comparator.comparing(Method::getName))
        .forEach(m ->
            resources.register(
                RegisteredResourceTemplate.of(
                    ResourceTemplateSignature.of(m, Templates.class, STRINGS),
                    templates,
                    STRINGS)));
    new ResourceHandlers(
            resources,
            new ResourceResultMapper(json),
            new HandlerFailures(new ExceptionTranslators(List.of()), json, json),
            json,
            TestReplays.replay(json),
            AppViews.none())
        .registerWith(methods);
  }

  private static RequestContext withToken(JsonNode token) {
    return RequestContext.of(
        new RequestMeta(ProtocolVersion.CURRENT, JsonNodeFactory.instance.objectNode(), token));
  }

  private void send(String method, JsonNode params, RequestContext ctx) {
    engine.handle(
        new JsonRpcRequest(json.getNodeFactory().numberNode(7), method, params), ctx, sink);
  }

  private JsonRpcError onlyError() {
    assertThat(sink.responses()).hasSize(1);
    return (JsonRpcError) sink.responses().get(0);
  }

  private JsonNode listed(String method, String field, String key, String value) {
    send(method, json.readTree("{}"), withToken(null));
    JsonNode result = asReceived(((JsonRpcResult) sink.responses().get(0)).result());
    return result
        .get(field)
        .valueStream()
        .filter(entry -> entry.get(key).asString().equals(value))
        .findFirst()
        .orElseThrow();
  }

  @Nested
  class Descriptors {

    @Test
    void a_resource_lists_its_icons_only_when_it_has_some() {
      assertThat(listed("resources/list", "resources", "uri", "test://plain").has("icons"))
          .isFalse();
      assertThat(listed("resources/list", "resources", "uri", "test://iconic").get("icons"))
          .hasSize(1);
    }

    @Test
    void a_template_lists_its_icons_only_when_it_has_some() {
      assertThat(
              listed("resources/templates/list", "resourceTemplates", "uriTemplate", "plain://{id}")
                  .has("icons"))
          .isFalse();
      assertThat(
              listed(
                      "resources/templates/list",
                      "resourceTemplates",
                      "uriTemplate",
                      "iconic://{id}")
                  .get("icons"))
          .hasSize(1);
    }
  }

  @Nested
  class Invalid_requests {

    @Test
    void absent_params_are_invalid_params() {
      send("resources/read", null, withToken(null));

      assertThat(onlyError().code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"uri\":7}"})
    void a_missing_or_numeric_uri_is_invalid_params(String params) {
      send("resources/read", json.readTree(params), withToken(null));

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(error.message()).isEqualTo("resources/read requires a resource uri");
    }

    @Test
    void a_resource_whose_gate_refuses_the_call_is_not_found() {
      send("resources/read", json.readTree("{\"uri\":\"test://guarded\"}"), withToken(null));

      assertThat(onlyError().message()).isEqualTo("Resource not found");
    }
  }

  @Nested
  class Progress_from_a_resource {

    @Test
    void a_resource_reports_progress_with_the_request_token() {
      send(
          "resources/read",
          json.readTree("{\"uri\":\"test://progressing\"}"),
          withToken(json.getNodeFactory().stringNode("abc")));

      assertThat(sink.events()).hasSize(2);
      assertThat(((JsonRpcNotification) sink.events().get(0)).params())
          .hasToString("{\"progressToken\":\"abc\",\"progress\":1.0,\"total\":2.0}");
    }

    @Test
    void a_context_without_meta_reports_no_progress() {
      RecordingSink direct = new RecordingSink();

      JsonNode result =
          methods
              .find("resources/read")
              .orElseThrow()
              .handle(
                  json.readTree("{\"uri\":\"test://progressing\"}"),
                  RequestContext.of(null),
                  direct);

      assertThat(direct.events()).isEmpty();
      assertThat(result.toString()).contains("done");
    }
  }
}
