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
package org.jwcarman.clew.autoconfigure.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewExceptionTranslator;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.ClewTool;
import org.jwcarman.clew.api.ProtocolError;
import org.jwcarman.clew.autoconfigure.ClewEngineAutoConfiguration;
import org.jwcarman.clew.autoconfigure.ClewTestRunners;
import org.jwcarman.clew.autoconfigure.aot.ProbedNames;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.ResponseSink;
import org.jwcarman.clew.engine.access.GatedCall;
import org.jwcarman.clew.engine.access.HandlerAccess;
import org.jwcarman.clew.engine.access.HandlerGate;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcError;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcRequest;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResult;
import org.jwcarman.clew.engine.tool.ToolRegistry;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.predicate.RuntimeHintsPredicates;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.aot.hint.PrePostAuthorizeHintsRegistrar;
import org.springframework.security.aot.hint.SecurityHintsRegistrar;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.security.authorization.method.PreAuthorizeAuthorizationManager;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

/** The method-security auto-configuration: its beans, who a call runs as, and the error mapping. */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewMethodSecurityAutoConfigurationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final ClewIdentity ALICE = new ClewIdentity(null, "alice", Map.of());

  private static final String SECRET = "the secret reason";

  private static final SecurityContextHolderStrategy HOLDER =
      SecurityContextHolder.getContextHolderStrategy();

  private final ApplicationContextRunner runner =
      ClewTestRunners.applicationContext()
          .withConfiguration(
              AutoConfigurations.of(
                  ClewEngineAutoConfiguration.class, ClewMethodSecurityAutoConfiguration.class));

  @AfterEach
  void clearHolder() {
    HOLDER.clearContext();
  }

  // ---------------------------------------------------------------- fixtures

  /** What a handler body saw in the holder. */
  static final AtomicReference<Authentication> SEEN = new AtomicReference<>();

  /** A downstream bean secured by a proxy, which sees only the holder. */
  public static class Downstream {
    @PreAuthorize("authentication.name == 'alice'")
    public String forAlice() {
      return "for alice";
    }
  }

  public static class Tools {
    @ClewTool(description = "Open")
    public String open() {
      SEEN.set(HOLDER.getContext().getAuthentication());
      return "open";
    }

    @ClewTool(description = "Secured")
    @PreAuthorize("isAuthenticated()")
    public String secured() {
      return "secured";
    }

    @ClewTool(description = "Refuses")
    public String refuses() {
      throw new AccessDeniedException(SECRET);
    }

    @ClewTool(description = "Denied")
    public String denied() {
      throw new AuthorizationDeniedException(SECRET, new AuthorizationDecision(false));
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class ToolsConfig {
    @Bean
    Tools tools() {
      return new Tools();
    }
  }

  /** A bean an expression calls by reference, as {@code @policy.open()}. */
  public static class Policy {
    public boolean open() {
      return true;
    }
  }

  public static class PolicyTools {
    @ClewTool(description = "Write")
    @PreAuthorize("isAuthenticated() and @policy.open()")
    public String write() {
      return "written";
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class PolicyConfig {
    @Bean
    Policy policy() {
      return new Policy();
    }

    @Bean
    PolicyTools policyTools() {
      return new PolicyTools();
    }
  }

  @Configuration(proxyBeanMethods = false)
  @EnableMethodSecurity
  static class DownstreamConfig {
    @Bean
    Downstream downstream() {
      return new Downstream();
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class OwnTranslator {
    @Bean
    @Order(0)
    ClewExceptionTranslator<AccessDeniedException> appTranslator() {
      return ClewExceptionTranslator.of(
          AccessDeniedException.class, _ -> ProtocolError.of(-32099, "Not for you"));
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class UnorderedTranslator {
    @Bean
    ClewExceptionTranslator<AccessDeniedException> appTranslator() {
      return ClewExceptionTranslator.of(
          AccessDeniedException.class, _ -> ProtocolError.of(-32098, "Unordered"));
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class OwnIdentities {
    @Bean
    IdentityAuthentications identities() {
      return identity ->
          UsernamePasswordAuthenticationToken.authenticated(
              "own:" + identity.subject(), null, List.of());
    }
  }

  private static final class CapturingSink implements ResponseSink {
    private final List<JsonRpcResponse> responses = new ArrayList<>();

    @Override
    public void notify(JsonRpcNotification notification) {
      // only the response is looked at
    }

    @Override
    public void respond(JsonRpcResponse response) {
      responses.add(response);
    }
  }

  // ---------------------------------------------------------------- helpers

  private static JsonRpcResponse callTool(AssertableApplicationContext context, String name) {
    CapturingSink sink = new CapturingSink();
    JsonNode id = JsonNodeFactory.instance.numberNode(1);
    RequestContext ctx =
        RequestContext.of(
            new RequestMeta(ProtocolVersion.CURRENT, JsonNodeFactory.instance.objectNode(), null));
    context
        .getBean(ClewEngine.class)
        .handle(
            new JsonRpcRequest(id, "tools/call", JSON.readTree("{\"name\":\"" + name + "\"}")),
            ctx,
            sink);
    assertThat(sink.responses).hasSize(1);
    return sink.responses.get(0);
  }

  /**
   * Handles a request as the stdio transport does: on a fresh virtual thread, whose holder is
   * empty, with a context that carries no headers and no identity.
   */
  private static JsonRpcResponse overStdio(
      AssertableApplicationContext context, String method, String params)
      throws InterruptedException {
    CapturingSink sink = new CapturingSink();
    AtomicReference<Authentication> after = new AtomicReference<>();
    RequestContext ctx =
        RequestContext.of(
                new RequestMeta(
                    ProtocolVersion.CURRENT, JsonNodeFactory.instance.objectNode(), null))
            .withoutHeaders();
    JsonRpcRequest request =
        new JsonRpcRequest(JsonNodeFactory.instance.numberNode(1), method, JSON.readTree(params));
    Thread.ofVirtual()
        .start(() -> {
          context.getBean(ClewEngine.class).handle(request, ctx, sink);
          after.set(HOLDER.getContext().getAuthentication());
        })
        .join();
    assertThat(after.get()).as("the holder after the request").isNull();
    assertThat(sink.responses).hasSize(1);
    return sink.responses.get(0);
  }

  private static JsonRpcResponse callOverStdio(AssertableApplicationContext context, String name)
      throws InterruptedException {
    return overStdio(context, "tools/call", "{\"name\":\"" + name + "\"}");
  }

  private static HandlerGate gateOf(AssertableApplicationContext context, String tool) {
    return context.getBean(ToolRegistry.class).find(tool).orElseThrow().invoker().gate();
  }

  private static GatedCall call(
      AssertableApplicationContext context, String tool, boolean taskRun) {
    return new GatedCall(method(tool), context.getBean(Tools.class), new Object[0], ALICE, taskRun);
  }

  private static Method method(String name) {
    return Arrays.stream(Tools.class.getMethods())
        .filter(m -> m.getName().equals(name))
        .findFirst()
        .orElseThrow();
  }

  /** A body that records what the holder held while it ran. */
  private static Supplier<Object> recording() {
    return () -> {
      SEEN.set(HOLDER.getContext().getAuthentication());
      return "ran";
    };
  }

  private static void signIn(String name) {
    HOLDER
        .getContext()
        .setAuthentication(
            UsernamePasswordAuthenticationToken.authenticated(
                name, null, AuthorityUtils.createAuthorityList("ROLE_USER")));
  }

  // ---------------------------------------------------------------- tests

  @Nested
  class Wiring {

    @Test
    void supplies_the_access_the_identities_and_the_translator() {
      runner.run(context -> {
        assertThat(context).hasNotFailed();
        assertThat(context.getBean("clewHandlerAccess"))
            .isInstanceOf(MethodSecurityHandlerAccess.class);
        assertThat(context.getBean("clewIdentityAuthentications"))
            .isInstanceOf(PlainIdentityAuthentications.class);
        assertThat(context.getBean("clewAccessDeniedTranslator"))
            .isInstanceOf(AccessDeniedTranslator.class);
      });
    }

    @Test
    void every_handler_gets_its_gate() {
      runner
          .withUserConfiguration(ToolsConfig.class)
          .run(context -> {
            assertThat(gateOf(context, "open")).isInstanceOf(CallerGate.class);
            assertThat(gateOf(context, "secured")).isInstanceOf(MethodSecurityGate.class);
          });
    }

    @Test
    void an_application_identities_bean_replaces_clews() {
      runner
          .withUserConfiguration(OwnIdentities.class, ToolsConfig.class)
          .run(context -> {
            assertThat(context).hasSingleBean(IdentityAuthentications.class);
            gateOf(context, "open").invoke(call(context, "open", true), recording());
            assertThat(SEEN.get().getName()).isEqualTo("own:alice");
          });
    }

    @Test
    void mode_global_fails_startup() {
      SecurityContextHolderStrategy original = SecurityContextHolder.getContextHolderStrategy();
      SecurityContextHolder.setStrategyName(SecurityContextHolder.MODE_GLOBAL);
      try {
        runner
            .withUserConfiguration(ToolsConfig.class)
            .run(context ->
                assertThat(context)
                    .getFailure()
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("MODE_GLOBAL")
                    .hasMessageContaining("shares one Authentication across")
                    .hasMessageContaining("Remove MODE_GLOBAL"));
      } finally {
        SecurityContextHolder.setContextHolderStrategy(original);
      }
    }

    @Test
    void backs_off_without_spring_security() {
      runner
          .withClassLoader(new FilteredClassLoader(PreAuthorizeAuthorizationManager.class))
          .withUserConfiguration(ToolsConfig.class)
          .run(context -> {
            assertThat(context)
                .hasNotFailed()
                .doesNotHaveBean(HandlerAccess.class)
                .doesNotHaveBean("clewAccessDeniedTranslator");
            assertThat(gateOf(context, "open")).isSameAs(HandlerGate.OPEN);
            assertThat(gateOf(context, "secured")).isSameAs(HandlerGate.OPEN);
          });
    }
  }

  @Nested
  class Rebuild {

    private final IdentityAuthentications plain = new PlainIdentityAuthentications();

    @Test
    void anonymous_rebuilds_to_anonymous_token() {
      Authentication anonymous = plain.rebuild(ClewIdentity.ANONYMOUS);

      assertThat(anonymous).isInstanceOf(AnonymousAuthenticationToken.class);
      assertThat(anonymous.getName()).isEqualTo("anonymousUser");
      assertThat(AuthorityUtils.authorityListToSet(anonymous.getAuthorities()))
          .containsExactly("ROLE_ANONYMOUS");
    }

    @Test
    void issuer_less_identity_rebuilds_without_authorities() {
      Authentication alice = plain.rebuild(ALICE);

      assertThat(alice).isInstanceOf(UsernamePasswordAuthenticationToken.class);
      assertThat(alice.isAuthenticated()).isTrue();
      assertThat(alice.getName()).isEqualTo("alice");
      assertThat(alice.getAuthorities()).isEmpty();
    }
  }

  @Nested
  class Who_a_call_runs_as {

    @Test
    void live_context_is_used_for_plain_calls() {
      runner
          .withUserConfiguration(ToolsConfig.class)
          .run(context -> {
            for (String tool : List.of("open", "secured")) {
              signIn("carol");
              Authentication live = HOLDER.getContext().getAuthentication();

              gateOf(context, tool).invoke(call(context, tool, false), recording());

              assertThat(SEEN.get()).as(tool).isSameAs(live);
              assertThat(HOLDER.getContext().getAuthentication()).as(tool).isSameAs(live);
              HOLDER.clearContext();
            }
          });
    }

    @Test
    void empty_holder_gets_the_rebuilt_authentication_during_the_call_only() {
      runner
          .withUserConfiguration(ToolsConfig.class)
          .run(context -> {
            for (String tool : List.of("open", "secured")) {
              gateOf(context, tool).invoke(call(context, tool, false), recording());

              assertThat(SEEN.get().getName()).as(tool).isEqualTo("alice");
              assertThat(HOLDER.getContext().getAuthentication()).as(tool).isNull();
            }
          });
    }

    @Test
    void task_run_replaces_any_inherited_context() {
      runner
          .withUserConfiguration(ToolsConfig.class)
          .run(context -> {
            for (String tool : List.of("open", "secured")) {
              signIn("mallory");
              Authentication stale = HOLDER.getContext().getAuthentication();

              gateOf(context, tool).invoke(call(context, tool, true), recording());

              assertThat(SEEN.get().getName()).as(tool).isEqualTo("alice");
              assertThat(HOLDER.getContext().getAuthentication()).as(tool).isSameAs(stale);
              HOLDER.clearContext();
            }
          });
    }

    @Test
    void a_task_run_of_an_unannotated_tool_lets_downstream_beans_see_the_owner() {
      runner
          .withUserConfiguration(ToolsConfig.class, DownstreamConfig.class)
          .run(context -> {
            Downstream downstream = context.getBean(Downstream.class);
            signIn("mallory");
            Supplier<Object> body = downstream::forAlice;

            assertThat(gateOf(context, "open").invoke(call(context, "open", true), body))
                .isEqualTo("for alice");
          });
    }

    @Test
    void the_previous_context_is_restored_when_the_body_throws() {
      runner
          .withUserConfiguration(ToolsConfig.class)
          .run(context -> {
            signIn("mallory");
            Authentication stale = HOLDER.getContext().getAuthentication();
            HandlerGate gate = gateOf(context, "open");
            GatedCall run = call(context, "open", true);
            Supplier<Object> failing =
                () -> {
                  throw new IllegalStateException("boom");
                };

            assertThatThrownBy(() -> gate.invoke(run, failing)).hasMessage("boom");

            assertThat(HOLDER.getContext().getAuthentication()).isSameAs(stale);
          });
    }
  }

  @Nested
  class Over_stdio {

    @Test
    void a_secured_tool_is_not_listed() {
      runner
          .withUserConfiguration(ToolsConfig.class)
          .run(context -> {
            JsonRpcResult list = (JsonRpcResult) overStdio(context, "tools/list", "{}");

            assertThat(list.result().get("tools").valueStream().map(t -> t.get("name").asString()))
                .contains("open")
                .doesNotContain("secured");
          });
    }

    @Test
    void calling_a_secured_tool_gets_the_error_of_a_name_that_never_existed() {
      runner
          .withUserConfiguration(ToolsConfig.class)
          .run(context -> {
            String secured = JSON.writeValueAsString(callOverStdio(context, "secured"));
            String unknown = JSON.writeValueAsString(callOverStdio(context, "deruces"));

            assertThat(secured)
                .isEqualTo(unknown.replace("deruces", "secured"))
                .contains("Unknown tool: secured");
          });
    }

    @Test
    void an_open_tool_runs_as_an_anonymous_token() {
      runner
          .withUserConfiguration(ToolsConfig.class)
          .run(context -> {
            SEEN.set(null);

            assertThat(callOverStdio(context, "open")).isInstanceOf(JsonRpcResult.class);

            assertThat(SEEN.get()).isInstanceOf(AnonymousAuthenticationToken.class);
          });
    }
  }

  @Nested
  class Errors {

    @Test
    void access_denied_maps_to_forbidden() {
      runner
          .withUserConfiguration(ToolsConfig.class)
          .run(context -> {
            for (String tool : List.of("refuses", "denied")) {
              JsonRpcResponse response = callTool(context, tool);

              assertThat(response).isInstanceOf(JsonRpcError.class);
              JsonRpcError error = (JsonRpcError) response;
              assertThat(error.code()).isEqualTo(ErrorCodes.FORBIDDEN).isEqualTo(-32001);
              assertThat(error.message()).isEqualTo("Forbidden");
              // No data of its own: only the _meta every clew error carries.
              assertThat(error.data().propertyNames()).containsExactly("_meta");
              assertThat(JSON.writeValueAsString(response)).doesNotContain(SECRET);
            }
          });
    }

    @Test
    void application_translator_outranks_clews() {
      runner
          .withUserConfiguration(ToolsConfig.class, OwnTranslator.class)
          .run(context -> {
            JsonRpcError error = (JsonRpcError) callTool(context, "refuses");

            assertThat(error.code()).isEqualTo(-32099);
            assertThat(error.message()).isEqualTo("Not for you");
          });
    }

    @Test
    void an_unordered_application_translator_outranks_clews() {
      runner
          .withUserConfiguration(ToolsConfig.class, UnorderedTranslator.class)
          .run(context -> {
            JsonRpcError error = (JsonRpcError) callTool(context, "refuses");

            assertThat(error.code()).isEqualTo(-32098);
          });
    }

    @Test
    void the_translator_takes_spring_security_refusals_of_every_kind() {
      AccessDeniedTranslator translator = new AccessDeniedTranslator();

      assertThat(translator.exceptionType()).isEqualTo(AccessDeniedException.class);
      assertThat(AccessDeniedException.class).isAssignableFrom(AuthorizationDeniedException.class);
      assertThat(translator.translate(new AccessDeniedException(SECRET)))
          .isEqualTo(ProtocolError.of(ErrorCodes.FORBIDDEN, ErrorCodes.FORBIDDEN_MESSAGE));
    }
  }

  @Nested
  class Native_hints {

    @Test
    void pre_post_authorize_hints_are_contributed() {
      runner
          .withUserConfiguration(PolicyConfig.class)
          .run(context -> {
            // Spring's registrar grants every declared method of the named bean's class; the
            // predicate's onMethodInvocation would demand INVOKE_PUBLIC_METHODS for a public one.
            RuntimeHints hints = new RuntimeHints();
            context
                .getBeanProvider(SecurityHintsRegistrar.class)
                .forEach(registrar -> registrar.registerHints(hints, context.getBeanFactory()));

            assertThat(context.getBean(SecurityHintsRegistrar.class))
                .isInstanceOf(PrePostAuthorizeHintsRegistrar.class);
            assertThat(hints)
                .matches(
                    RuntimeHintsPredicates.reflection()
                        .onType(Policy.class)
                        .withMemberCategory(MemberCategory.INVOKE_DECLARED_METHODS));
          });
    }
  }

  @Nested
  class Probes {

    @Test
    void every_class_this_package_probes_is_a_native_hint() {
      assertThat(ProbedNames.all())
          .contains(
              ClewOAuth2AutoConfiguration.DISPATCHER_SERVLET_PATH,
              MethodSecurityHandlerAccess.ROLES_ALLOWED,
              MethodSecurityHandlerAccess.GRANTED_AUTHORITY_DEFAULTS);
    }
  }
}
