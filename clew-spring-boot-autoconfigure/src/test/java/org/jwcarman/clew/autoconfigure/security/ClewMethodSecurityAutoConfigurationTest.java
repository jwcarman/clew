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
import static org.jwcarman.clew.autoconfigure.Received.asReceived;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.aopalliance.intercept.MethodInvocation;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewClaims;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.completion.ClewCompletion;
import org.jwcarman.clew.api.error.ClewExceptionTranslator;
import org.jwcarman.clew.api.error.ProtocolError;
import org.jwcarman.clew.api.prompt.ClewPrompt;
import org.jwcarman.clew.api.resource.ClewResource;
import org.jwcarman.clew.api.resource.ClewResourceTemplate;
import org.jwcarman.clew.api.tool.ClewTask;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.autoconfigure.ClewEngineAutoConfiguration;
import org.jwcarman.clew.autoconfigure.ClewTestRunners;
import org.jwcarman.clew.autoconfigure.aot.ProbedNames;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.ResponseSink;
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
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.annotation.Secured;
import org.springframework.security.access.prepost.PostAuthorize;
import org.springframework.security.access.prepost.PostFilter;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.access.prepost.PreFilter;
import org.springframework.security.aot.hint.SecurityHintsRegistrar;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.security.authorization.AuthorizationEventPublisher;
import org.springframework.security.authorization.AuthorizationResult;
import org.springframework.security.authorization.SpringAuthorizationEventPublisher;
import org.springframework.security.authorization.event.AuthorizationDeniedEvent;
import org.springframework.security.authorization.method.HandleAuthorizationDenied;
import org.springframework.security.authorization.method.MethodAuthorizationDeniedHandler;
import org.springframework.security.authorization.method.PreAuthorizeAuthorizationManager;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.security.util.SimpleMethodInvocation;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/** The method-security auto-configuration: its beans, who a call runs as, and the error mapping. */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewMethodSecurityAutoConfigurationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final ClewIdentity ALICE = new ClewIdentity(null, "alice", ClewClaims.NONE);

  private static final String SECRET = "the secret reason";

  private static final SecurityContextHolderStrategy HOLDER =
      SecurityContextHolder.getContextHolderStrategy();

  private final ApplicationContextRunner runner =
      ClewTestRunners.applicationContext()
          .withConfiguration(
              AutoConfigurations.of(
                  ClewEngineAutoConfiguration.class, ClewMethodSecurityAutoConfiguration.class));

  /** The runner with the method-security proxy startup requires for annotated handlers. */
  private final ApplicationContextRunner proxied =
      runner.withUserConfiguration(MethodSecurity.class);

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

  @Configuration(proxyBeanMethods = false)
  @EnableMethodSecurity
  static class MethodSecurity {}

  /** A downstream bean; its proxy comes from {@link MethodSecurity}. */
  @Configuration(proxyBeanMethods = false)
  static class DownstreamConfig {
    @Bean
    Downstream downstream() {
      return new Downstream();
    }
  }

  /**
   * Counts how often Spring evaluates an expression that calls it, and how often a handler body
   * runs. It is not proxied, so its fields can be read directly.
   */
  public static class Counter {
    final AtomicInteger runs = new AtomicInteger();
    final AtomicInteger toolChecks = new AtomicInteger();
    final AtomicInteger resourceChecks = new AtomicInteger();
    final AtomicInteger ownerChecks = new AtomicInteger();

    public boolean allowsTool() {
      toolChecks.incrementAndGet();
      return true;
    }

    public boolean allowsResource() {
      resourceChecks.incrementAndGet();
      return true;
    }

    public boolean owns(String owner, Authentication authentication) {
      ownerChecks.incrementAndGet();
      return owner.equals(authentication.getName());
    }
  }

  /** Handlers whose checks only Spring's proxy applies around the call; each counts its runs. */
  public static class Enforced {
    private final AtomicInteger runs;

    public Enforced(Counter counter) {
      this.runs = counter.runs;
    }

    @ClewTool(description = "Owned")
    @PreAuthorize("@counter.owns(#owner, authentication)")
    public String owned(@Schema(description = "The owner") String owner) {
      runs.incrementAndGet();
      return owner;
    }

    @ClewTool(description = "Counted")
    @PreAuthorize("@counter.allowsTool()")
    public String counted() {
      runs.incrementAndGet();
      return "counted";
    }

    @ClewResource(uri = "test://counted", description = "Counted")
    @PreAuthorize("@counter.allowsResource()")
    public String countedResource() {
      runs.incrementAndGet();
      return "counted resource";
    }

    @ClewTool(description = "Result")
    @PostAuthorize("returnObject == authentication.name")
    public String result() {
      runs.incrementAndGet();
      return "nobody";
    }

    @ClewTool(description = "X only")
    @PreAuthorize("hasAuthority('X')")
    public String xOnly() {
      runs.incrementAndGet();
      return "x";
    }

    @ClewTask
    @ClewTool(description = "X task")
    @PreAuthorize("hasAuthority('X')")
    public String xTask() {
      runs.incrementAndGet();
      return "x task";
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class EnforcedConfig {
    @Bean
    Counter counter() {
      return new Counter();
    }

    @Bean
    Enforced enforced(Counter counter) {
      return new Enforced(counter);
    }
  }

  /** Hands a refused caller a substitute value instead of a refusal. */
  public static class Substitute implements MethodAuthorizationDeniedHandler {
    @Override
    public Object handleDeniedInvocation(
        MethodInvocation invocation, AuthorizationResult authorizationResult) {
      return "substitute";
    }
  }

  /**
   * Handlers whose checks clew once refused at startup, which the proxy now applies. Spring's
   * filters clear the collection and refill it, so every filtered one is a mutable list.
   */
  public static class Lifted {

    @ClewTool(description = "Echoes the values the caller may pass")
    @PreFilter("filterObject != 'secret'")
    public List<String> echo(@Schema(description = "The values") List<String> values) {
      return values;
    }

    @ClewTool(description = "Lists what the caller may see")
    @PostFilter("filterObject != 'secret'")
    public List<String> listed() {
      return new ArrayList<>(List.of("a", "secret"));
    }

    @ClewTask
    @ClewTool(description = "Result task")
    @PostAuthorize("returnObject == authentication.name")
    public String resultTask() {
      return "nobody";
    }

    @ClewTask
    @ClewTool(description = "Owned task")
    @PreAuthorize("#owner == authentication.name")
    public String ownedTask(@Schema(description = "The owner") String owner) {
      return owner;
    }

    @ClewTask
    @ClewTool(description = "Listed task")
    @PostFilter("filterObject != 'secret'")
    public List<String> listedTask() {
      return new ArrayList<>(List.of("a", "secret"));
    }

    @ClewTool(description = "Substituted")
    @PreAuthorize("hasAuthority('X')")
    @HandleAuthorizationDenied(handlerClass = Substitute.class)
    public String substituted() {
      return "secret";
    }
  }

  /**
   * Handlers that ask for a substitute value. Spring does not substitute a {@code @Secured}
   * refusal, so the secured prompt and template stay hidden from a refused caller; it does
   * substitute a {@code @PreAuthorize} refusal, so the handled prompt is listed, but a completion
   * never calls it, so its completions stay hidden.
   */
  public static class SecuredHandled {

    @ClewPrompt(name = "handled_prompt", description = "For admins, or a substitute")
    @PreAuthorize("hasRole('ADMIN')")
    @HandleAuthorizationDenied(handlerClass = Substitute.class)
    public String handledPrompt(@Schema(description = "The code") String code) {
      return code;
    }

    @ClewPrompt(name = "admin_prompt", description = "For admins")
    @Secured("ROLE_ADMIN")
    @HandleAuthorizationDenied(handlerClass = Substitute.class)
    public String adminPrompt(@Schema(description = "The code") String code) {
      return code;
    }

    @ClewResourceTemplate(uriTemplate = "admin://{+path}", description = "For admins")
    @Secured("ROLE_ADMIN")
    @HandleAuthorizationDenied(handlerClass = Substitute.class)
    public String adminDoc(@Schema(description = "The path") String path) {
      return path;
    }
  }

  /** Completes the arguments of {@link SecuredHandled}'s prompts and template. */
  public static class SecuredHandledCompleter {

    @ClewCompletion(prompt = "admin_prompt", argument = "code")
    public List<String> codes(String code) {
      return List.of(code);
    }

    @ClewCompletion(prompt = "handled_prompt", argument = "code")
    public List<String> handledCodes(String code) {
      return List.of(code);
    }

    @ClewCompletion(resourceTemplate = "admin://{+path}", argument = "path")
    public List<String> paths(String path) {
      return List.of(path);
    }
  }

  @Configuration(proxyBeanMethods = false)
  @EnableMethodSecurity(securedEnabled = true)
  static class SecuredHandledConfig {
    @Bean
    Substitute substitute() {
      return new Substitute();
    }

    @Bean
    SecuredHandled securedHandled() {
      return new SecuredHandled();
    }

    @Bean
    SecuredHandledCompleter securedHandledCompleter() {
      return new SecuredHandledCompleter();
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class LiftedConfig {
    @Bean
    Substitute substitute() {
      return new Substitute();
    }

    @Bean
    Lifted lifted() {
      return new Lifted();
    }
  }

  /** Publishes refusals as Spring Security's own publisher does, and records each one. */
  @Configuration(proxyBeanMethods = false)
  static class DeniedEvents {

    final List<AuthorizationDeniedEvent<?>> denied = new CopyOnWriteArrayList<>();

    @Bean
    AuthorizationEventPublisher authorizationEventPublisher(ApplicationEventPublisher events) {
      return new SpringAuthorizationEventPublisher(events);
    }

    @EventListener
    void on(AuthorizationDeniedEvent<?> event) {
      denied.add(event);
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

  /**
   * Handles a request through the engine, on this thread, as {@code identity} from a client that
   * supports tasks.
   */
  private static JsonRpcResponse send(
      AssertableApplicationContext context, String method, String params, ClewIdentity identity) {
    CapturingSink sink = new CapturingSink();
    ObjectNode capabilities = JsonNodeFactory.instance.objectNode();
    capabilities.putObject("extensions").putObject("io.modelcontextprotocol/tasks");
    RequestContext ctx =
        RequestContext.of(new RequestMeta(ProtocolVersion.CURRENT, capabilities, null))
            .withIdentity(identity);
    context
        .getBean(ClewEngine.class)
        .handle(
            new JsonRpcRequest(
                JsonNodeFactory.instance.numberNode(1), method, JSON.readTree(params)),
            ctx,
            sink);
    assertThat(sink.responses).hasSize(1);
    return sink.responses.get(0);
  }

  private static JsonRpcResponse callTool(
      AssertableApplicationContext context, String name, String arguments) {
    return send(
        context,
        "tools/call",
        "{\"name\":\"" + name + "\",\"arguments\":" + arguments + "}",
        ALICE);
  }

  private static int errorCode(JsonRpcResponse response) {
    assertThat(response).isInstanceOf(JsonRpcError.class);
    return ((JsonRpcError) response).code();
  }

  /** Polls {@code tasks/get} until the task leaves {@code working}, for up to ten seconds. */
  private static JsonNode awaitSettled(AssertableApplicationContext context, String taskId) {
    String params = "{\"taskId\":\"" + taskId + "\"}";
    return Awaitility.await()
        .atMost(Duration.ofSeconds(10))
        .until(
            () -> ((JsonRpcResult) send(context, "tasks/get", params, ALICE)).result(),
            task -> !"working".equals(task.get("status").asString()));
  }

  /** The names {@code tools/list} shows {@code identity}. */
  private static List<String> toolNames(
      AssertableApplicationContext context, ClewIdentity identity) {
    JsonRpcResult list = (JsonRpcResult) send(context, "tools/list", "{}", identity);
    return asReceived(list.result())
        .get("tools")
        .valueStream()
        .map(t -> t.get("name").asString())
        .toList();
  }

  /** Calls {@code tool} as a task and returns the task once it has settled. */
  private static JsonNode runTask(
      AssertableApplicationContext context, String tool, String arguments) {
    JsonRpcResponse created = callTool(context, tool, arguments);
    assertThat(created).isInstanceOf(JsonRpcResult.class);
    return awaitSettled(context, ((JsonRpcResult) created).result().get("taskId").asString());
  }

  /** Asks {@code completion/complete} for a completion of {@code ref}'s first argument. */
  private static JsonRpcResponse complete(
      AssertableApplicationContext context, String type, String ref) {
    String key = "ref/prompt".equals(type) ? "name" : "uri";
    String argument = "ref/prompt".equals(type) ? "code" : "path";
    return send(
        context,
        "completion/complete",
        "{\"ref\":{\"type\":\""
            + type
            + "\",\""
            + key
            + "\":\""
            + ref
            + "\"},\"argument\":{\"name\":\""
            + argument
            + "\",\"value\":\"a\"}}",
        ALICE);
  }

  /** The structured content of a tool result. */
  private static JsonNode structured(JsonNode result) {
    return result.get("structuredContent");
  }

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
      proxied
          .withUserConfiguration(ToolsConfig.class)
          .run(context -> {
            assertThat(gateOf(context, "open")).isInstanceOf(CallerGate.class);
            assertThat(gateOf(context, "secured")).isInstanceOf(MethodSecurityGate.class);
          });
    }

    @Test
    void an_application_identities_bean_replaces_clews() {
      proxied
          .withUserConfiguration(OwnIdentities.class, ToolsConfig.class)
          .run(context -> {
            assertThat(context).hasSingleBean(IdentityAuthentications.class);
            gateOf(context, "open").invoke(ALICE, true, recording());
            assertThat(SEEN.get().getName()).isEqualTo("own:alice");
          });
    }

    @Test
    void mode_global_fails_startup() {
      SecurityContextHolderStrategy original = SecurityContextHolder.getContextHolderStrategy();
      SecurityContextHolder.setStrategyName(SecurityContextHolder.MODE_GLOBAL);
      try {
        proxied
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
      proxied
          .withUserConfiguration(ToolsConfig.class)
          .run(context -> {
            for (String tool : List.of("open", "secured")) {
              signIn("carol");
              Authentication live = HOLDER.getContext().getAuthentication();

              gateOf(context, tool).invoke(ALICE, false, recording());

              assertThat(SEEN.get()).as(tool).isSameAs(live);
              assertThat(HOLDER.getContext().getAuthentication()).as(tool).isSameAs(live);
              HOLDER.clearContext();
            }
          });
    }

    @Test
    void empty_holder_gets_the_rebuilt_authentication_during_the_call_only() {
      proxied
          .withUserConfiguration(ToolsConfig.class)
          .run(context -> {
            for (String tool : List.of("open", "secured")) {
              gateOf(context, tool).invoke(ALICE, false, recording());

              assertThat(SEEN.get().getName()).as(tool).isEqualTo("alice");
              assertThat(HOLDER.getContext().getAuthentication()).as(tool).isNull();
            }
          });
    }

    @Test
    void task_run_replaces_any_inherited_context() {
      proxied
          .withUserConfiguration(ToolsConfig.class)
          .run(context -> {
            for (String tool : List.of("open", "secured")) {
              signIn("mallory");
              Authentication stale = HOLDER.getContext().getAuthentication();

              gateOf(context, tool).invoke(ALICE, true, recording());

              assertThat(SEEN.get().getName()).as(tool).isEqualTo("alice");
              assertThat(HOLDER.getContext().getAuthentication()).as(tool).isSameAs(stale);
              HOLDER.clearContext();
            }
          });
    }

    @Test
    void a_task_run_of_an_unannotated_tool_lets_downstream_beans_see_the_owner() {
      proxied
          .withUserConfiguration(ToolsConfig.class, DownstreamConfig.class)
          .run(context -> {
            Downstream downstream = context.getBean(Downstream.class);
            signIn("mallory");
            Supplier<Object> body = downstream::forAlice;

            assertThat(gateOf(context, "open").invoke(ALICE, true, body)).isEqualTo("for alice");
          });
    }

    @Test
    void the_previous_context_is_restored_when_the_body_throws() {
      proxied
          .withUserConfiguration(ToolsConfig.class)
          .run(context -> {
            signIn("mallory");
            Authentication stale = HOLDER.getContext().getAuthentication();
            HandlerGate gate = gateOf(context, "open");
            Supplier<Object> failing =
                () -> {
                  throw new IllegalStateException("boom");
                };

            assertThatThrownBy(() -> gate.invoke(ALICE, true, failing)).hasMessage("boom");

            assertThat(HOLDER.getContext().getAuthentication()).isSameAs(stale);
          });
    }
  }

  @Nested
  class Over_stdio {

    @Test
    void a_secured_tool_is_not_listed() {
      proxied
          .withUserConfiguration(ToolsConfig.class)
          .run(context -> {
            JsonRpcResult list = (JsonRpcResult) overStdio(context, "tools/list", "{}");

            assertThat(
                    asReceived(list.result())
                        .get("tools")
                        .valueStream()
                        .map(t -> t.get("name").asString()))
                .contains("open")
                .doesNotContain("secured");
          });
    }

    @Test
    void calling_a_secured_tool_gets_the_error_of_a_name_that_never_existed() {
      proxied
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
      proxied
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
      proxied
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
      proxied
          .withUserConfiguration(ToolsConfig.class, OwnTranslator.class)
          .run(context -> {
            JsonRpcError error = (JsonRpcError) callTool(context, "refuses");

            assertThat(error.code()).isEqualTo(-32099);
            assertThat(error.message()).isEqualTo("Not for you");
          });
    }

    @Test
    void an_unordered_application_translator_outranks_clews() {
      proxied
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
  class Spring_enforces {

    private final ApplicationContextRunner enforced =
        proxied.withUserConfiguration(EnforcedConfig.class, DeniedEvents.class);

    @Test
    void an_argument_dependent_check_runs_once_per_call() {
      enforced.run(context -> {
        signIn("alice");

        JsonRpcResponse response = callTool(context, "owned", "{\"owner\":\"bob\"}");

        assertThat(errorCode(response)).isEqualTo(ErrorCodes.FORBIDDEN);
        assertThat(context.getBean(Counter.class).ownerChecks).hasValue(1);
        assertThat(context.getBean(Counter.class).runs).hasValue(0);
      });
    }

    @Test
    void an_argument_free_check_runs_at_the_call_start_and_in_the_proxy() {
      enforced.run(context -> {
        signIn("alice");
        Counter counter = context.getBean(Counter.class);

        assertThat(callTool(context, "counted", "{}")).isInstanceOf(JsonRpcResult.class);
        assertThat(send(context, "resources/read", "{\"uri\":\"test://counted\"}", ALICE))
            .isInstanceOf(JsonRpcResult.class);

        assertThat(counter.toolChecks).hasValue(2);
        assertThat(counter.resourceChecks).hasValue(3);
        assertThat(context.getBean(Counter.class).runs).hasValue(2);
      });
    }

    @Test
    void post_authorize_is_applied_by_the_proxy() {
      enforced.run(context -> {
        signIn("alice");

        JsonRpcResponse response = callTool(context, "result", "{}");

        assertThat(errorCode(response)).isEqualTo(ErrorCodes.FORBIDDEN);
        assertThat(context.getBean(Counter.class).runs).hasValue(1);
      });
    }

    @Test
    void a_proxy_refusal_is_published_once() {
      enforced.run(context -> {
        signIn("alice");

        callTool(context, "owned", "{\"owner\":\"bob\"}");

        assertThat(context.getBean(DeniedEvents.class).denied)
            .singleElement()
            .satisfies(event ->
                assertThat(event.getSource())
                    .isInstanceOf(MethodInvocation.class)
                    .isNotInstanceOf(SimpleMethodInvocation.class));
      });
    }

    @Test
    void a_hidden_tool_called_by_name_never_reaches_the_proxy() {
      enforced.run(context -> {
        signIn("alice");

        String hidden = JSON.writeValueAsString(callTool(context, "x_only", "{}"));
        String absent = JSON.writeValueAsString(callTool(context, "y_only", "{}"));

        assertThat(hidden)
            .isEqualTo(absent.replace("y_only", "x_only"))
            .contains("Unknown tool: x_only");
        assertThat(context.getBean(Counter.class).runs).hasValue(0);
        assertThat(context.getBean(DeniedEvents.class).denied)
            .singleElement()
            .satisfies(
                event -> assertThat(event.getSource()).isInstanceOf(SimpleMethodInvocation.class));
      });
    }

    @Test
    void a_task_run_installs_the_rebuilt_caller_for_the_proxy() {
      enforced.run(context -> {
        HOLDER
            .getContext()
            .setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                    "alice", null, AuthorityUtils.createAuthorityList("X")));
        JsonRpcResponse created = callTool(context, "x_task", "{}");

        assertThat(created).isInstanceOf(JsonRpcResult.class);
        String taskId = ((JsonRpcResult) created).result().get("taskId").asString();
        JsonNode task = awaitSettled(context, taskId);
        assertThat(task.get("status").asString()).isEqualTo("failed");
        assertThat(task.get("error").get("code").asInt()).isEqualTo(ErrorCodes.FORBIDDEN);
        assertThat(context.getBean(Counter.class).runs).hasValue(0);
      });
    }
  }

  @Nested
  class Filters {

    private final ApplicationContextRunner lifted =
        proxied.withUserConfiguration(LiftedConfig.class);

    @Test
    void pre_filter_filters_the_bound_argument() {
      lifted.run(context -> {
        signIn("alice");

        JsonRpcResult result =
            (JsonRpcResult) callTool(context, "echo", "{\"values\":[\"a\",\"secret\"]}");

        assertThat(structured(result.result())).isEqualTo(JSON.readTree("[\"a\"]"));
      });
    }

    @Test
    void post_filter_filters_the_result() {
      lifted.run(context -> {
        signIn("alice");

        JsonRpcResult result = (JsonRpcResult) callTool(context, "listed", "{}");

        assertThat(structured(result.result())).isEqualTo(JSON.readTree("[\"a\"]"));
      });
    }

    @Test
    void a_filter_only_handler_is_visible_to_all() {
      lifted.run(context -> {
        assertThat(gateOf(context, "listed").visibleToAll()).isTrue();
        assertThat(toolNames(context, ClewIdentity.ANONYMOUS)).contains("echo", "listed");
      });
    }
  }

  @Nested
  class Task_tools {

    private final ApplicationContextRunner lifted =
        proxied.withUserConfiguration(LiftedConfig.class);

    @Test
    void post_authorize_on_a_task_tool_fails_the_task_forbidden() {
      lifted.run(context -> {
        JsonNode task = runTask(context, "result_task", "{}");

        assertThat(task.get("status").asString()).as(task.toString()).isEqualTo("failed");
        assertThat(task.get("error").get("code").asInt()).isEqualTo(ErrorCodes.FORBIDDEN);
      });
    }

    @Test
    void an_argument_dependent_task_tool_is_listed_and_checked_on_each_run() {
      lifted.run(context -> {
        assertThat(toolNames(context, ClewIdentity.ANONYMOUS)).contains("owned_task");

        JsonNode own = runTask(context, "owned_task", "{\"owner\":\"alice\"}");
        JsonNode other = runTask(context, "owned_task", "{\"owner\":\"bob\"}");

        assertThat(own.get("status").asString()).as(own.toString()).isEqualTo("completed");
        assertThat(other.get("status").asString()).as(other.toString()).isEqualTo("failed");
        assertThat(other.get("error").get("code").asInt()).isEqualTo(ErrorCodes.FORBIDDEN);
      });
    }

    @Test
    void post_filter_on_a_task_tool_filters_the_task_result() {
      lifted.run(context -> {
        JsonNode task = runTask(context, "listed_task", "{}");

        assertThat(task.get("status").asString()).as(task.toString()).isEqualTo("completed");
        assertThat(structured(task.get("result"))).isEqualTo(JSON.readTree("[\"a\"]"));
      });
    }
  }

  @Nested
  class Handle_authorization_denied {

    @Test
    void a_handler_with_handle_authorization_denied_is_listed_and_returns_its_substitute() {
      proxied
          .withUserConfiguration(LiftedConfig.class)
          .run(context -> {
            assertThat(toolNames(context, ALICE)).contains("substituted");

            JsonRpcResponse response = callTool(context, "substituted", "{}");

            assertThat(response).isInstanceOf(JsonRpcResult.class);
            assertThat(
                    ((JsonRpcResult) response)
                        .result()
                        .get("content")
                        .get(0)
                        .get("text")
                        .asString())
                .isEqualTo("substitute");
          });
    }

    @Test
    void a_secured_prompt_with_it_gets_no_completions_for_a_refused_caller() {
      runner
          .withUserConfiguration(SecuredHandledConfig.class)
          .run(context -> {
            String hidden =
                JSON.writeValueAsString(complete(context, "ref/prompt", "admin_prompt"));
            String absent = JSON.writeValueAsString(complete(context, "ref/prompt", "nimda"));

            assertThat(hidden)
                .isEqualTo(absent.replace("nimda", "admin_prompt"))
                .contains("Unknown prompt: admin_prompt");
          });
    }

    @Test
    void a_pre_authorize_prompt_with_it_is_listed_but_its_completions_stay_hidden() {
      runner
          .withUserConfiguration(SecuredHandledConfig.class)
          .run(context -> {
            JsonRpcResult prompts = (JsonRpcResult) send(context, "prompts/list", "{}", ALICE);
            assertThat(
                    asReceived(prompts.result())
                        .get("prompts")
                        .valueStream()
                        .map(p -> p.get("name").asString()))
                .contains("handled_prompt")
                .doesNotContain("admin_prompt");

            String hidden =
                JSON.writeValueAsString(complete(context, "ref/prompt", "handled_prompt"));
            String absent = JSON.writeValueAsString(complete(context, "ref/prompt", "nimda"));

            assertThat(hidden)
                .isEqualTo(absent.replace("nimda", "handled_prompt"))
                .contains("Unknown prompt: handled_prompt");
          });
    }

    @Test
    void a_secured_template_with_it_is_neither_completed_nor_read_by_a_refused_caller() {
      runner
          .withUserConfiguration(SecuredHandledConfig.class)
          .run(context -> {
            assertThat(errorCode(complete(context, "ref/resource", "admin://{+path}")))
                .isEqualTo(ErrorCodes.INVALID_PARAMS);
            String hidden =
                JSON.writeValueAsString(
                    send(context, "resources/read", "{\"uri\":\"admin://x\"}", ALICE));
            String absent =
                JSON.writeValueAsString(
                    send(context, "resources/read", "{\"uri\":\"nimda://x\"}", ALICE));

            assertThat(hidden)
                .isEqualTo(absent.replace("nimda://x", "admin://x"))
                .contains("Resource not found");
          });
    }
  }

  @Nested
  class Native_hints {

    @Test
    void clew_contributes_no_security_hints_registrar() {
      runner.run(context -> {
        assertThat(context).hasNotFailed();
        assertThat(context).doesNotHaveBean(SecurityHintsRegistrar.class);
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

    @Test
    void the_method_security_probes_are_introspected_in_an_image() {
      assertThat(ProbedNames.introspected()).contains(MethodSecurityProbes.class.getName());
    }
  }
}
