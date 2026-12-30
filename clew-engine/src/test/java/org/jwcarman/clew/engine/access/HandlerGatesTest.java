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

package org.jwcarman.clew.engine.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.jwcarman.clew.engine.Received.asReceived;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import io.swagger.v3.oas.annotations.media.Schema;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewClaims;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.ClewParam;
import org.jwcarman.clew.api.completion.ClewCompletion;
import org.jwcarman.clew.api.prompt.ClewPrompt;
import org.jwcarman.clew.api.resource.ClewResource;
import org.jwcarman.clew.api.resource.ClewResourceTemplate;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.RecordingSink;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.TestReplays;
import org.jwcarman.clew.engine.apps.AppViews;
import org.jwcarman.clew.engine.completion.CompletionHandlers;
import org.jwcarman.clew.engine.completion.CompletionRegistry;
import org.jwcarman.clew.engine.completion.CompletionResultMapper;
import org.jwcarman.clew.engine.completion.CompletionSignature;
import org.jwcarman.clew.engine.completion.RegisteredCompletion;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.handler.DefaultStringConverter;
import org.jwcarman.clew.engine.handler.ExceptionTranslators;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.handler.StringConverter;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcError;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcRequest;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResult;
import org.jwcarman.clew.engine.observe.ClewObservations;
import org.jwcarman.clew.engine.observe.ClewRequestObservationContext;
import org.jwcarman.clew.engine.prompt.PromptHandlers;
import org.jwcarman.clew.engine.prompt.PromptRegistry;
import org.jwcarman.clew.engine.prompt.PromptResultMapper;
import org.jwcarman.clew.engine.prompt.PromptSignature;
import org.jwcarman.clew.engine.prompt.RegisteredPrompt;
import org.jwcarman.clew.engine.resource.RegisteredResource;
import org.jwcarman.clew.engine.resource.RegisteredResourceTemplate;
import org.jwcarman.clew.engine.resource.ResourceHandlers;
import org.jwcarman.clew.engine.resource.ResourceRegistry;
import org.jwcarman.clew.engine.resource.ResourceResultMapper;
import org.jwcarman.clew.engine.resource.ResourceSignature;
import org.jwcarman.clew.engine.resource.ResourceTemplateSignature;
import org.jwcarman.clew.engine.tool.RegisteredTool;
import org.jwcarman.clew.engine.tool.ToolHandlers;
import org.jwcarman.clew.engine.tool.ToolRegistry;
import org.jwcarman.clew.engine.tool.ToolResultMapper;
import org.jwcarman.clew.engine.tool.ToolSchemaGenerator;
import org.jwcarman.clew.engine.tool.ToolSignature;
import org.jwcarman.clew.model.server.ProtocolVersion;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

/** What the engine's lists and calls do with a handler's gate. */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class HandlerGatesTest {

  private static final StringConverter STRINGS = new DefaultStringConverter();
  private static final ClewIdentity ALICE = new ClewIdentity(null, "alice", ClewClaims.NONE);
  private static final ClewIdentity BOB = new ClewIdentity(null, "bob", ClewClaims.NONE);
  private static final String BAD_ROUTE = "{\"name\":\"route\",\"arguments\":{\"count\":\"nope\"}}";
  private static final String HEADERLESS_ROUTE =
      "{\"name\":\"route\",\"arguments\":{\"region\":\"eu\",\"count\":1}}";

  public static class Handlers {
    @ClewTool(description = "Open")
    public String open() {
      return "open";
    }

    @ClewTool(description = "Secret")
    public String secret() {
      return "secret";
    }

    @ClewTool(description = "Route")
    public String route(
        @Schema(description = "The region") @ClewParam(header = "Region") String region,
        @Schema(description = "The count") int count) {
      return region + count;
    }

    @ClewPrompt(name = "open-prompt", description = "Open prompt")
    public String openPrompt(@Schema(description = "The who") String who) {
      return "hello " + who;
    }

    @ClewPrompt(name = "secret-prompt", description = "Secret prompt")
    public String secretPrompt(@Schema(description = "The who") String who) {
      return "psst " + who;
    }

    @ClewPrompt(name = "mixed-prompt", description = "Mixed prompt")
    public String mixedPrompt(@Schema(description = "The who") String who) {
      return "mixed " + who;
    }

    @ClewResource(uri = "docs://open", description = "Open doc")
    public String openDoc() {
      return "open doc";
    }

    @ClewResource(uri = "docs://secret", description = "Secret doc")
    public String secretDoc() {
      return "secret doc";
    }

    @ClewResourceTemplate(uriTemplate = "docs://{name}", description = "Any doc")
    public String anyDoc(@Schema(description = "The name") String name) {
      return "template " + name;
    }

    @ClewResourceTemplate(uriTemplate = "vault://{id}", description = "Vault")
    public String vault(@Schema(description = "The id") String id) {
      return "vault " + id;
    }
  }

  public static class Completers {
    @ClewCompletion(prompt = "open-prompt", argument = "who")
    public List<String> openWho(String who) {
      return List.of(who + "-open");
    }

    @ClewCompletion(prompt = "secret-prompt", argument = "who")
    public List<String> secretWho(String who) {
      return List.of(who + "-secret");
    }

    @ClewCompletion(prompt = "mixed-prompt", argument = "who")
    public List<String> mixedWho(String who) {
      return List.of(who + "-mixed");
    }

    @ClewCompletion(resourceTemplate = "vault://{id}", argument = "id")
    public List<String> vaultIds(String id) {
      return List.of(id + "-vault");
    }
  }

  private final JsonMapper json = JsonMapper.builder().build();
  private final Handlers bean = new Handlers();
  private final ToolSchemaGenerator schemas = new ToolSchemaGenerator(json);

  /** What registers each kind of handler, held to a gate, onto one engine. */
  private final class Rig {
    private final ToolRegistry tools = new ToolRegistry();
    private final PromptRegistry prompts = new PromptRegistry();
    private final ResourceRegistry resources = new ResourceRegistry();
    private final CompletionRegistry completions = new CompletionRegistry(prompts, resources);
    private final MethodRegistry methods = new MethodRegistry();
    private final List<ClewRequestObservationContext> observed = new CopyOnWriteArrayList<>();
    private final ClewObservations observations = new ClewObservations(recordingRegistry());
    private final ClewEngine engine = new ClewEngine(methods, null, observations);
    private final List<JsonRpcResponse> responses = new ArrayList<>();

    Rig tool(String name, HandlerGate gate) {
      Method m = method(Handlers.class, name);
      tools.register(
          RegisteredTool.of(ToolSignature.of(m, Handlers.class), schemas, bean, json, false)
              .withGate(gate));
      return this;
    }

    Rig prompt(String method, HandlerGate gate) {
      PromptSignature signature =
          PromptSignature.of(method(Handlers.class, method), Handlers.class, STRINGS);
      prompts.register(RegisteredPrompt.of(signature, bean, STRINGS).withGate(gate));
      return this;
    }

    Rig resource(String method, HandlerGate gate) {
      ResourceSignature signature =
          ResourceSignature.of(method(Handlers.class, method), Handlers.class);
      resources.register(RegisteredResource.of(signature, bean).withGate(gate));
      return this;
    }

    Rig template(String method, HandlerGate gate) {
      ResourceTemplateSignature signature =
          ResourceTemplateSignature.of(method(Handlers.class, method), Handlers.class, STRINGS);
      resources.register(RegisteredResourceTemplate.of(signature, bean, STRINGS).withGate(gate));
      return this;
    }

    Rig completer(String method, HandlerGate gate) {
      CompletionSignature signature =
          CompletionSignature.of(method(Completers.class, method), Completers.class, STRINGS);
      completions.register(
          RegisteredCompletion.of(signature, new Completers(), STRINGS).withGate(gate));
      return this;
    }

    Rig started() {
      ExceptionTranslators none = new ExceptionTranslators(List.of());
      HandlerFailures failures = new HandlerFailures(none, json, json);
      new ToolHandlers(
              tools,
              new ToolResultMapper(json),
              none,
              failures,
              json,
              TestReplays.replay(json, observations),
              new ToolHandlers.Options(null, true, AppViews.none()))
          .registerWith(methods);
      new PromptHandlers(
              prompts,
              new PromptResultMapper(json),
              failures,
              json,
              TestReplays.replay(json, observations))
          .registerWith(methods);
      new ResourceHandlers(
              resources,
              new ResourceResultMapper(json),
              failures,
              json,
              TestReplays.replay(json, observations),
              AppViews.none())
          .registerWith(methods);
      new CompletionHandlers(
              completions,
              new CompletionResultMapper(json),
              failures,
              json,
              TestReplays.replay(json, observations))
          .registerWith(methods);
      return this;
    }

    JsonRpcResponse send(String method, String params, ClewIdentity caller) {
      return send(method, params, caller, Map.of());
    }

    JsonRpcResponse send(
        String method, String params, ClewIdentity caller, Map<String, String> headers) {
      RecordingSink sink = new RecordingSink();
      RequestContext ctx =
          RequestContext.of(
                  new RequestMeta(
                      ProtocolVersion.CURRENT, JsonNodeFactory.instance.objectNode(), null))
              .withIdentity(caller)
              .withParamHeaders(headers);
      engine.handle(
          new JsonRpcRequest(json.getNodeFactory().numberNode(7), method, json.readTree(params)),
          ctx,
          sink);
      assertThat(sink.responses()).hasSize(1);
      responses.add(sink.responses().get(0));
      return sink.responses().get(0);
    }

    /** Sends the request and returns what its observation names as its target. */
    Optional<String> target(String method, String params, ClewIdentity caller) {
      send(method, params, caller);
      return Optional.ofNullable(observed.getLast().getTarget());
    }

    /** A registry that records the context of every request observation that stops. */
    private ObservationRegistry recordingRegistry() {
      ObservationRegistry registry = ObservationRegistry.create();
      registry
          .observationConfig()
          .observationHandler(
              new ObservationHandler<ClewRequestObservationContext>() {
                @Override
                public void onStop(ClewRequestObservationContext context) {
                  observed.add(context);
                }

                @Override
                public boolean supportsContext(Observation.Context context) {
                  return context instanceof ClewRequestObservationContext;
                }
              });
      return registry;
    }

    JsonNode result(String method, String params, ClewIdentity caller) {
      return asReceived(answer(method, params, caller));
    }

    /** The result as the handler returned it. */
    JsonNode answer(String method, String params, ClewIdentity caller) {
      JsonRpcResponse response = send(method, params, caller);
      assertThat(response).isInstanceOf(JsonRpcResult.class);
      return ((JsonRpcResult) response).result();
    }

    List<String> names(String method, String field, String key, ClewIdentity caller) {
      JsonNode list = result(method, "{}", caller).get(field);
      List<String> names = new ArrayList<>();
      list.forEach(entry -> names.add(entry.get(key).asString()));
      return names;
    }
  }

  private static Method method(Class<?> type, String name) {
    return Arrays.stream(type.getDeclaredMethods())
        .filter(m -> m.getName().equals(name))
        .findFirst()
        .orElseThrow();
  }

  private String wire(JsonRpcResponse response) {
    return json.writeValueAsString(response);
  }

  /** A gate that permits everyone and counts how often it is asked. */
  private static final class CountingGate implements HandlerGate {
    private int asked;

    @Override
    public boolean permits(ClewIdentity caller) {
      asked++;
      return true;
    }

    @Override
    public Object invoke(ClewIdentity caller, boolean taskRun, Supplier<Object> proceed) {
      return proceed.get();
    }
  }

  private static final HandlerGate ALICE_ONLY = SubjectGate.allowing("alice");

  /**
   * Lists and admits everyone, as a handler that decides its own refusals during the call does, but
   * reveals what is derived from it without a call only to alice.
   */
  private static final HandlerGate CALL_DECIDES =
      new HandlerGate() {
        @Override
        public boolean permits(ClewIdentity caller) {
          return true;
        }

        @Override
        public boolean permitsWithoutCalling(ClewIdentity caller) {
          return ALICE_ONLY.permits(caller);
        }

        @Override
        public Object invoke(ClewIdentity caller, boolean taskRun, Supplier<Object> proceed) {
          return proceed.get();
        }
      };

  @Nested
  class Lists {

    @Test
    void list_hides_what_the_caller_may_not_use_tools() {
      Rig rig = new Rig().tool("open", HandlerGate.OPEN).tool("secret", ALICE_ONLY).started();

      assertThat(rig.names("tools/list", "tools", "name", ALICE)).containsExactly("open", "secret");
      assertThat(rig.names("tools/list", "tools", "name", BOB)).containsExactly("open");
    }

    @Test
    void list_hides_what_the_caller_may_not_use_prompts() {
      Rig rig =
          new Rig()
              .prompt("secretPrompt", ALICE_ONLY)
              .prompt("openPrompt", HandlerGate.OPEN)
              .started();

      assertThat(rig.names("prompts/list", "prompts", "name", ALICE))
          .containsExactly("secret-prompt", "open-prompt");
      assertThat(rig.names("prompts/list", "prompts", "name", BOB)).containsExactly("open-prompt");
    }

    @Test
    void list_hides_what_the_caller_may_not_use_resources_and_templates() {
      Rig rig =
          new Rig()
              .resource("openDoc", HandlerGate.OPEN)
              .resource("secretDoc", ALICE_ONLY)
              .template("anyDoc", HandlerGate.OPEN)
              .template("vault", ALICE_ONLY)
              .started();

      assertThat(rig.names("resources/list", "resources", "uri", ALICE))
          .containsExactly("docs://open", "docs://secret");
      assertThat(rig.names("resources/list", "resources", "uri", BOB))
          .containsExactly("docs://open");
      assertThat(rig.names("resources/templates/list", "resourceTemplates", "uriTemplate", ALICE))
          .containsExactlyInAnyOrder("docs://{name}", "vault://{id}");
      assertThat(rig.names("resources/templates/list", "resourceTemplates", "uriTemplate", BOB))
          .containsExactly("docs://{name}");
    }

    @Test
    void a_filtered_list_keeps_the_envelope_of_the_prebuilt_one() {
      Rig rig = new Rig().tool("open", HandlerGate.OPEN).tool("secret", ALICE_ONLY).started();

      JsonNode everything = rig.result("tools/list", "{}", ALICE);
      JsonNode filtered = rig.result("tools/list", "{}", BOB);

      assertThat(List.copyOf(filtered.propertyNames()))
          .isEqualTo(List.copyOf(everything.propertyNames()));
      assertThat(filtered.get("tools")).hasSize(1);
      assertThat(filtered.get("tools").get(0)).isEqualTo(everything.get("tools").get(0));
    }

    @Test
    void a_caller_who_may_use_nothing_gets_an_empty_list() {
      Rig rig = new Rig().tool("secret", ALICE_ONLY).started();

      assertThat(rig.result("tools/list", "{}", BOB).get("tools")).isEmpty();
    }

    @Test
    void an_all_open_list_is_built_once() {
      Rig rig =
          new Rig()
              .tool("open", HandlerGate.OPEN)
              .prompt("openPrompt", HandlerGate.OPEN)
              .resource("openDoc", HandlerGate.OPEN)
              .template("anyDoc", HandlerGate.OPEN)
              .started();

      assertThat(rig.answer("tools/list", "{}", ALICE))
          .isSameAs(rig.answer("tools/list", "{}", BOB));
      assertThat(rig.answer("prompts/list", "{}", ALICE))
          .isSameAs(rig.answer("prompts/list", "{}", BOB));
      assertThat(rig.answer("resources/list", "{}", ALICE))
          .isSameAs(rig.answer("resources/list", "{}", BOB));
      assertThat(rig.answer("resources/templates/list", "{}", ALICE))
          .isSameAs(rig.answer("resources/templates/list", "{}", BOB));
    }

    @Test
    void a_filtered_list_still_refuses_a_cursor() {
      Rig rig = new Rig().tool("secret", ALICE_ONLY).started();

      assertThat(rig.send("tools/list", "{\"cursor\":\"x\"}", BOB))
          .isInstanceOf(JsonRpcError.class);
    }
  }

  @Nested
  class Calls {

    @Test
    void a_permitted_caller_calls_a_gated_handler() {
      Rig rig =
          new Rig()
              .tool("secret", ALICE_ONLY)
              .prompt("secretPrompt", ALICE_ONLY)
              .resource("secretDoc", ALICE_ONLY)
              .started();

      assertThat(rig.result("tools/call", "{\"name\":\"secret\"}", ALICE).toString())
          .contains("secret");
      assertThat(
              rig.result(
                      "prompts/get",
                      "{\"name\":\"secret-prompt\",\"arguments\":{\"who\":\"a\"}}",
                      ALICE)
                  .toString())
          .contains("psst a");
      assertThat(rig.result("resources/read", "{\"uri\":\"docs://secret\"}", ALICE).toString())
          .contains("secret doc");
    }

    @Test
    void denied_call_is_indistinguishable_from_unknown_for_a_tool() {
      Rig hidden = new Rig().tool("open", HandlerGate.OPEN).tool("secret", ALICE_ONLY).started();
      Rig absent = new Rig().tool("open", HandlerGate.OPEN).started();

      JsonRpcResponse denied = hidden.send("tools/call", "{\"name\":\"secret\"}", BOB);

      assertThat(denied).isInstanceOf(JsonRpcError.class);
      assertThat(((JsonRpcError) denied).code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(wire(denied))
          .isEqualTo(wire(absent.send("tools/call", "{\"name\":\"secret\"}", BOB)));
    }

    @Test
    void denied_call_is_indistinguishable_from_unknown_for_a_prompt() {
      String params = "{\"name\":\"secret-prompt\",\"arguments\":{\"who\":\"a\"}}";
      Rig hidden =
          new Rig().prompt("openPrompt", HandlerGate.OPEN).prompt("secretPrompt", ALICE_ONLY);
      Rig absent = new Rig().prompt("openPrompt", HandlerGate.OPEN);

      JsonRpcResponse denied = hidden.started().send("prompts/get", params, BOB);

      assertThat(denied).isInstanceOf(JsonRpcError.class);
      assertThat(wire(denied)).isEqualTo(wire(absent.started().send("prompts/get", params, BOB)));
    }

    @Test
    void denied_call_is_indistinguishable_from_unknown_for_a_resource() {
      String params = "{\"uri\":\"docs://secret\"}";
      Rig hidden =
          new Rig().resource("openDoc", HandlerGate.OPEN).resource("secretDoc", ALICE_ONLY);
      Rig absent = new Rig().resource("openDoc", HandlerGate.OPEN);

      JsonRpcResponse denied = hidden.started().send("resources/read", params, BOB);

      assertThat(denied).isInstanceOf(JsonRpcError.class);
      assertThat(((JsonRpcError) denied).data().toString()).contains("docs://secret");
      assertThat(wire(denied))
          .isEqualTo(wire(absent.started().send("resources/read", params, BOB)));
    }

    @Test
    void entry_check_precedes_header_and_schema_checks() {
      Rig hidden = new Rig().tool("open", HandlerGate.OPEN).tool("route", ALICE_ONLY).started();
      Rig absent = new Rig().tool("open", HandlerGate.OPEN).started();

      for (String call : List.of(BAD_ROUTE, HEADERLESS_ROUTE)) {
        JsonRpcResponse denied = hidden.send("tools/call", call, BOB);

        assertThat(((JsonRpcError) denied).message()).isEqualTo("Unknown tool: route");
        assertThat(wire(denied)).isEqualTo(wire(absent.send("tools/call", call, BOB)));
      }
    }

    @Test
    void a_permitted_caller_does_meet_the_header_check() {
      Rig rig = new Rig().tool("route", ALICE_ONLY).started();

      JsonRpcResponse response = rig.send("tools/call", HEADERLESS_ROUTE, ALICE);

      assertThat(response).isInstanceOf(JsonRpcError.class);
      assertThat(((JsonRpcError) response).code()).isEqualTo(ErrorCodes.HEADER_MISMATCH);
    }

    @Test
    void hidden_static_resource_falls_through_to_template() {
      Rig rig =
          new Rig()
              .resource("secretDoc", ALICE_ONLY)
              .template("anyDoc", HandlerGate.OPEN)
              .started();

      assertThat(rig.result("resources/read", "{\"uri\":\"docs://secret\"}", ALICE).toString())
          .contains("secret doc");
      assertThat(rig.result("resources/read", "{\"uri\":\"docs://secret\"}", BOB).toString())
          .contains("template secret")
          .doesNotContain("secret doc");
    }

    @Test
    void the_observed_target_is_the_entry_that_serves_the_caller() {
      Rig rig =
          new Rig()
              .resource("secretDoc", ALICE_ONLY)
              .template("anyDoc", HandlerGate.OPEN)
              .template("vault", ALICE_ONLY)
              .started();
      String secret = "{\"uri\":\"docs://secret\"}";
      String vault = "{\"uri\":\"vault://1\"}";

      assertThat(rig.target("resources/read", secret, ALICE)).contains("docs://secret");
      assertThat(rig.target("resources/read", secret, BOB)).contains("docs://{name}");
      assertThat(rig.target("resources/read", vault, ALICE)).contains("vault://{id}");
      // Refused: the observation names the entry the caller was refused, as for a hidden tool.
      assertThat(rig.target("resources/read", vault, BOB)).contains("vault://{id}");
      assertThat(rig.target("resources/read", "{\"uri\":\"nowhere://1\"}", BOB)).isEmpty();
    }

    @Test
    void a_read_asks_the_gate_of_the_matching_template_only() {
      CountingGate vault = new CountingGate();
      CountingGate docs = new CountingGate();
      Rig rig = new Rig().template("vault", vault).template("anyDoc", docs).started();

      // vault:// has more literal characters, so it is tried first, and does not match.
      rig.result("resources/read", "{\"uri\":\"docs://1\"}", ALICE);

      // The match is asked twice: whether the caller may see it, then whether it admits the call.
      assertThat(vault.asked).isZero();
      assertThat(docs.asked).isEqualTo(2);
    }

    @Test
    void a_hidden_template_is_not_matched() {
      Rig hidden = new Rig().resource("openDoc", HandlerGate.OPEN).template("vault", ALICE_ONLY);
      Rig absent = new Rig().resource("openDoc", HandlerGate.OPEN);
      String params = "{\"uri\":\"vault://1\"}";

      JsonRpcResponse denied = hidden.started().send("resources/read", params, BOB);

      assertThat(denied).isInstanceOf(JsonRpcError.class);
      assertThat(wire(denied))
          .isEqualTo(wire(absent.started().send("resources/read", params, BOB)));
    }
  }

  @Nested
  class Completion {

    private static final String OPEN_REF = "{\"type\":\"ref/prompt\",\"name\":\"open-prompt\"}";

    private String complete(String ref) {
      return "{\"ref\":" + ref + ",\"argument\":{\"name\":\"who\",\"value\":\"x\"}}";
    }

    private Rig rig() {
      return new Rig()
          .prompt("openPrompt", HandlerGate.OPEN)
          .prompt("secretPrompt", ALICE_ONLY)
          .prompt("mixedPrompt", HandlerGate.OPEN)
          .completer("openWho", HandlerGate.OPEN)
          .completer("secretWho", HandlerGate.OPEN)
          .completer("mixedWho", ALICE_ONLY)
          .started();
    }

    @Test
    void completion_needs_a_visible_ref_and_its_own_grant() {
      Rig rig = rig();
      String hiddenRef = complete("{\"type\":\"ref/prompt\",\"name\":\"secret-prompt\"}");
      String hiddenCompleter = complete("{\"type\":\"ref/prompt\",\"name\":\"mixed-prompt\"}");

      assertThat(rig.result("completion/complete", complete(OPEN_REF), BOB).toString())
          .contains("x-open");
      assertThat(rig.result("completion/complete", hiddenRef, ALICE).toString())
          .contains("x-secret");
      assertThat(rig.result("completion/complete", hiddenCompleter, ALICE).toString())
          .contains("x-mixed");
      assertThat(((JsonRpcError) rig.send("completion/complete", hiddenRef, BOB)).message())
          .isEqualTo("Unknown prompt: secret-prompt");
      assertThat(rig.result("completion/complete", hiddenCompleter, BOB).toString())
          .doesNotContain("x-mixed");
    }

    @Test
    void a_denied_completer_looks_like_no_completer() {
      Rig denied =
          new Rig().prompt("mixedPrompt", HandlerGate.OPEN).completer("mixedWho", ALICE_ONLY);
      Rig none =
          new Rig()
              .prompt("mixedPrompt", HandlerGate.OPEN)
              .prompt("openPrompt", HandlerGate.OPEN)
              .completer("openWho", HandlerGate.OPEN);
      String params = complete("{\"type\":\"ref/prompt\",\"name\":\"mixed-prompt\"}");

      JsonRpcResponse refused = denied.started().send("completion/complete", params, BOB);

      assertThat(refused).isInstanceOf(JsonRpcResult.class);
      assertThat(wire(refused))
          .isEqualTo(wire(none.started().send("completion/complete", params, BOB)));
    }

    @Test
    void a_hidden_ref_is_as_unknown_as_an_absent_one() {
      Rig absent =
          new Rig()
              .prompt("openPrompt", HandlerGate.OPEN)
              .completer("openWho", HandlerGate.OPEN)
              .started();
      String hiddenRef = complete("{\"type\":\"ref/prompt\",\"name\":\"secret-prompt\"}");

      assertThat(wire(rig().send("completion/complete", hiddenRef, BOB)))
          .isEqualTo(wire(absent.send("completion/complete", hiddenRef, BOB)));
    }

    @Test
    void a_hidden_template_or_static_resource_is_unknown_to_completion() {
      Rig rig =
          new Rig()
              .resource("secretDoc", ALICE_ONLY)
              .template("vault", ALICE_ONLY)
              .completer("vaultIds", HandlerGate.OPEN)
              .started();
      String template =
          "{\"ref\":{\"type\":\"ref/resource\",\"uri\":\"vault://{id}\"},"
              + "\"argument\":{\"name\":\"id\",\"value\":\"x\"}}";
      String staticRef =
          "{\"ref\":{\"type\":\"ref/resource\",\"uri\":\"docs://secret\"},"
              + "\"argument\":{\"name\":\"id\",\"value\":\"x\"}}";

      assertThat(rig.result("completion/complete", template, ALICE).toString()).contains("x-vault");
      assertThat(((JsonRpcError) rig.send("completion/complete", template, BOB)).message())
          .isEqualTo("Unknown resource template: vault://{id}");
      assertThat(((JsonRpcError) rig.send("completion/complete", staticRef, BOB)).message())
          .isEqualTo("Unknown resource template: docs://secret");
      assertThat(((JsonRpcError) rig.send("completion/complete", staticRef, ALICE)).message())
          .contains("has no arguments to complete");
    }
  }

  @Nested
  class Without_calling {

    @Test
    void completion_asks_the_target_what_it_reveals_without_a_call_not_what_it_lists() {
      Rig rig =
          new Rig()
              .prompt("secretPrompt", CALL_DECIDES)
              .completer("secretWho", HandlerGate.OPEN)
              .resource("secretDoc", CALL_DECIDES)
              .template("vault", CALL_DECIDES)
              .completer("vaultIds", HandlerGate.OPEN)
              .started();
      String prompt =
          "{\"ref\":{\"type\":\"ref/prompt\",\"name\":\"secret-prompt\"},"
              + "\"argument\":{\"name\":\"who\",\"value\":\"x\"}}";
      String template =
          "{\"ref\":{\"type\":\"ref/resource\",\"uri\":\"vault://{id}\"},"
              + "\"argument\":{\"name\":\"id\",\"value\":\"x\"}}";
      String staticRef =
          "{\"ref\":{\"type\":\"ref/resource\",\"uri\":\"docs://secret\"},"
              + "\"argument\":{\"name\":\"id\",\"value\":\"x\"}}";

      assertThat(rig.names("prompts/list", "prompts", "name", BOB)).contains("secret-prompt");
      assertThat(((JsonRpcError) rig.send("completion/complete", prompt, BOB)).message())
          .isEqualTo("Unknown prompt: secret-prompt");
      assertThat(((JsonRpcError) rig.send("completion/complete", template, BOB)).message())
          .isEqualTo("Unknown resource template: vault://{id}");
      assertThat(((JsonRpcError) rig.send("completion/complete", staticRef, BOB)).message())
          .isEqualTo("Unknown resource template: docs://secret");
      assertThat(rig.result("completion/complete", prompt, ALICE).toString()).contains("x-secret");
      assertThat(rig.result("completion/complete", template, ALICE).toString()).contains("x-vault");
    }

    @Test
    void by_default_a_gate_reveals_to_whom_it_permits() {
      assertThat(ALICE_ONLY.permitsWithoutCalling(ALICE)).isTrue();
      assertThat(ALICE_ONLY.permitsWithoutCalling(BOB)).isFalse();
    }
  }

  /**
   * A gate that says, per caller, what it was asked: {@code permits} for a list, {@code admits} for
   * a call. It is visible to all or not as built, never open, and counts its calls.
   */
  private static final class AskedGate implements HandlerGate {
    private final boolean visibleToAll;
    private final boolean permitting;
    private final List<String> asked = new ArrayList<>();
    private int invoked;

    AskedGate(boolean visibleToAll) {
      this(visibleToAll, true);
    }

    AskedGate(boolean visibleToAll, boolean permitting) {
      this.visibleToAll = visibleToAll;
      this.permitting = permitting;
    }

    @Override
    public boolean visibleToAll() {
      return visibleToAll;
    }

    @Override
    public boolean permits(ClewIdentity caller) {
      asked.add("permits " + caller.subject());
      return permitting;
    }

    @Override
    public boolean admits(ClewIdentity caller) {
      asked.add("admits " + caller.subject());
      return permitting;
    }

    @Override
    public Object invoke(ClewIdentity caller, boolean taskRun, Supplier<Object> proceed) {
      invoked++;
      return proceed.get();
    }
  }

  @Nested
  class Visibility {

    @Test
    void a_gate_visible_to_all_keeps_the_prebuilt_list_and_still_runs_around_calls() {
      AskedGate tool = new AskedGate(true);
      AskedGate prompt = new AskedGate(true);
      AskedGate resource = new AskedGate(true);
      AskedGate template = new AskedGate(true);
      Rig rig =
          new Rig()
              .tool("open", tool)
              .prompt("openPrompt", prompt)
              .resource("openDoc", resource)
              .template("anyDoc", template)
              .started();

      assertThat(rig.answer("tools/list", "{}", ALICE))
          .isSameAs(rig.answer("tools/list", "{}", BOB));
      assertThat(rig.answer("prompts/list", "{}", ALICE))
          .isSameAs(rig.answer("prompts/list", "{}", BOB));
      assertThat(rig.answer("resources/list", "{}", ALICE))
          .isSameAs(rig.answer("resources/list", "{}", BOB));
      assertThat(rig.answer("resources/templates/list", "{}", ALICE))
          .isSameAs(rig.answer("resources/templates/list", "{}", BOB));
      assertThat(rig.result("tools/call", "{\"name\":\"open\"}", BOB).toString()).contains("open");
      assertThat(tool.invoked).isEqualTo(1);
      assertThat(tool.asked).containsExactly("admits bob");
      assertThat(prompt.asked).isEmpty();
      assertThat(resource.asked).isEmpty();
      assertThat(template.asked).isEmpty();
    }

    @Test
    void a_list_asks_permits_and_a_call_start_asks_admits() {
      AskedGate tool = new AskedGate(false);
      AskedGate prompt = new AskedGate(false);
      AskedGate resource = new AskedGate(false);
      AskedGate completer = new AskedGate(false);
      Rig rig =
          new Rig()
              .tool("open", tool)
              .prompt("openPrompt", prompt)
              .resource("openDoc", resource)
              .completer("openWho", completer)
              .started();

      rig.result("tools/list", "{}", ALICE);
      rig.result("tools/call", "{\"name\":\"open\"}", BOB);
      rig.result("prompts/list", "{}", ALICE);
      rig.result("prompts/get", "{\"name\":\"open-prompt\",\"arguments\":{\"who\":\"a\"}}", BOB);
      rig.result("resources/list", "{}", ALICE);
      rig.result("resources/read", "{\"uri\":\"docs://open\"}", BOB);
      rig.result(
          "completion/complete",
          "{\"ref\":{\"type\":\"ref/prompt\",\"name\":\"open-prompt\"},"
              + "\"argument\":{\"name\":\"who\",\"value\":\"x\"}}",
          BOB);

      assertThat(tool.asked).containsExactly("permits alice", "admits bob");
      assertThat(prompt.asked).containsExactly("permits alice", "admits bob", "permits bob");
      assertThat(resource.asked).containsExactly("permits alice", "permits bob", "admits bob");
      assertThat(completer.asked).containsExactly("admits bob");
    }

    @Test
    void a_hidden_static_resource_a_template_serves_is_not_asked_to_admit() {
      AskedGate hidden = new AskedGate(false, false);
      AskedGate template = new AskedGate(false);
      Rig rig = new Rig().resource("secretDoc", hidden).template("anyDoc", template).started();

      assertThat(rig.result("resources/read", "{\"uri\":\"docs://secret\"}", BOB).toString())
          .contains("template secret");
      assertThat(hidden.asked).containsExactly("permits bob");
      assertThat(template.asked).containsExactly("permits bob", "admits bob");
    }

    @Test
    void the_default_admits_is_permits_and_an_open_gate_is_visible_to_all() {
      HandlerGate alice = SubjectGate.allowing("alice");

      assertThat(alice.admits(ALICE)).isTrue();
      assertThat(alice.admits(BOB)).isFalse();
      assertThat(alice.visibleToAll()).isFalse();
      assertThat(HandlerGate.OPEN.visibleToAll()).isTrue();
      assertThat(HandlerGate.OPEN.admits(BOB)).isTrue();
    }
  }
}
