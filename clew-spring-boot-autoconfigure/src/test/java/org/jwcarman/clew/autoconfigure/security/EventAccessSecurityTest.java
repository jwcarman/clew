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
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.jwcarman.clew.autoconfigure.Received.asReceived;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.ClewClaims;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.error.ClewExceptionTranslator;
import org.jwcarman.clew.api.error.ProtocolError;
import org.jwcarman.clew.api.event.ClewEventAccess;
import org.jwcarman.clew.api.event.ClewEventContext;
import org.jwcarman.clew.api.event.ClewEventPage;
import org.jwcarman.clew.api.event.ClewEventPredicate;
import org.jwcarman.clew.api.event.ClewEventReadContext;
import org.jwcarman.clew.api.event.ClewEventSource;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.autoconfigure.ClewEngineAutoConfiguration;
import org.jwcarman.clew.autoconfigure.ClewTestRunners;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.ResponseSink;
import org.jwcarman.clew.engine.access.HandlerAccess;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.encryption.EncryptionKeys;
import org.jwcarman.clew.engine.encryption.Sealer;
import org.jwcarman.clew.engine.event.EventAppender;
import org.jwcarman.clew.engine.event.EventBean;
import org.jwcarman.clew.engine.event.EventCatalog;
import org.jwcarman.clew.engine.event.EventCursors;
import org.jwcarman.clew.engine.event.EventDeclaration;
import org.jwcarman.clew.engine.event.EventHandlers;
import org.jwcarman.clew.engine.event.EventSettings;
import org.jwcarman.clew.engine.event.HostedPoll;
import org.jwcarman.clew.engine.event.InMemoryEventStore;
import org.jwcarman.clew.engine.event.SourcedPoll;
import org.jwcarman.clew.engine.handler.ExceptionTranslators;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcError;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcRequest;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import org.jwcarman.clew.engine.observe.ClewObservations;
import org.jwcarman.clew.engine.tool.ToolSchemaGenerator;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.springframework.aop.framework.AopProxyUtils;
import org.springframework.aop.support.AopUtils;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

/**
 * Events whose access beans, predicates and sources use Spring Security, with real method-security
 * proxies and clew's own {@link MethodSecurityHandlerAccess}.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EventAccessSecurityTest {

  private static final ClewIdentity ALICE = new ClewIdentity(null, "alice", ClewClaims.NONE);
  private static final String EVENT = "incident_opened";
  private static final String SECRET = "the secret reason";

  private final JsonMapper wire = JsonRpcCodec.wireMapper();
  private final JsonMapper binding = JsonMapper.builder().build();
  private final Clock clock = Clock.systemUTC();
  private final List<AnnotationConfigApplicationContext> contexts = new ArrayList<>();

  /** The application's translators; clew's own always follows, as the auto-configuration has it. */
  private final List<ClewExceptionTranslator<?>> translators = new ArrayList<>();

  private Class<?> payloadType = IncidentOpened.class;
  private MethodRegistry methods;
  private EventAppender appender;

  @AfterEach
  void tearDown() {
    contexts.forEach(AnnotationConfigApplicationContext::close);
    SecurityContextHolder.clearContext();
  }

  // ---------------------------------------------------------------- fixtures

  record IncidentOpened(String id, String team) {}

  record ByTeam(String team) {}

  /** A payload whose accessor gives the caller's name, or what was published if there is none. */
  record Viewed(String viewer) {
    public String viewer() {
      Authentication caller = SecurityContextHolder.getContext().getAuthentication();
      return caller == null ? viewer : caller.getName();
    }
  }

  /** A payload no caller may read; publishing it, with none, works. */
  record Withheld(String id) {
    public String id() {
      if (SecurityContextHolder.getContext().getAuthentication() != null) {
        throw denied();
      }
      return id;
    }
  }

  @Configuration(proxyBeanMethods = false)
  @EnableMethodSecurity
  static class JdkProxies {}

  @Configuration(proxyBeanMethods = false)
  @EnableMethodSecurity(proxyTargetClass = true)
  static class CglibProxies {}

  @Configuration(proxyBeanMethods = false)
  static class NoMethodSecurity {}

  /** Reads the arguments, so only the proxy can decide. */
  static class TeamAccess implements ClewEventAccess<IncidentOpened, ByTeam> {
    @Override
    @PreAuthorize("hasAuthority('team:' + #subscription.team())")
    public boolean allows(ByTeam subscription, ClewEventContext ctx) {
      return true;
    }
  }

  /** Lets a caller see only the team named as they are. */
  static class NamesakeAccess implements ClewEventAccess<IncidentOpened, ByTeam> {
    @Override
    @PreAuthorize("#subscription.team() == authentication.name")
    public boolean allows(ByTeam subscription, ClewEventContext ctx) {
      return true;
    }
  }

  static class OnCallAccess implements ClewEventAccess<IncidentOpened, ByTeam> {
    @Override
    @PreAuthorize("hasRole('ONCALL')")
    public boolean allows(ByTeam subscription, ClewEventContext ctx) {
      return true;
    }
  }

  @PreAuthorize("hasRole('ONCALL')")
  static class OnCallClassAccess implements ClewEventAccess<IncidentOpened, ByTeam> {
    @Override
    public boolean allows(ByTeam subscription, ClewEventContext ctx) {
      return true;
    }
  }

  abstract static class AnyOnCallAccess<E, S> implements ClewEventAccess<E, S> {
    @Override
    @PreAuthorize("hasRole('ONCALL')")
    public boolean allows(S subscription, ClewEventContext ctx) {
      return true;
    }
  }

  static class InheritedOnCallAccess extends AnyOnCallAccess<IncidentOpened, ByTeam> {}

  interface OnCallContract extends ClewEventAccess<IncidentOpened, ByTeam> {
    @Override
    @PreAuthorize("hasRole('ONCALL')")
    boolean allows(ByTeam subscription, ClewEventContext ctx);
  }

  static class ContractOnCallAccess implements OnCallContract {
    @Override
    public boolean allows(ByTeam subscription, ClewEventContext ctx) {
      return true;
    }
  }

  static class CodeAccess implements ClewEventAccess<IncidentOpened, ByTeam> {
    @Override
    public boolean allows(ByTeam subscription, ClewEventContext ctx) {
      return subscription.team().equals("payments");
    }
  }

  /** A service of the application, secured on its own. */
  static class Teams {
    @PreAuthorize("hasAuthority('team:' + #subscription.team())")
    public boolean mayFollow(ByTeam subscription, ClewEventContext ctx) {
      return true;
    }
  }

  /** A source whose {@code head} or {@code read} is refused. */
  private record RefusingSource(boolean refusesHead)
      implements ClewEventSource<IncidentOpened, ByTeam, Long> {

    @Override
    public Long head(ByTeam subscription, ClewEventContext ctx) {
      if (refusesHead) {
        throw denied();
      }
      return 1L;
    }

    @Override
    public ClewEventPage<IncidentOpened, Long> read(
        Long after, ByTeam subscription, ClewEventReadContext ctx) {
      throw denied();
    }
  }

  static class OnCallPredicate implements ClewEventPredicate<IncidentOpened, ByTeam> {
    @Override
    @PreAuthorize("hasRole('ONCALL')")
    public boolean accepts(IncidentOpened event, ByTeam subscription, ClewEventContext ctx) {
      return true;
    }
  }

  @PreAuthorize("hasRole('ONCALL')")
  static class OnCallClassPredicate implements ClewEventPredicate<IncidentOpened, ByTeam> {
    @Override
    public boolean accepts(IncidentOpened event, ByTeam subscription, ClewEventContext ctx) {
      return true;
    }
  }

  /** Its types are known only where a bean of it is declared. */
  static class AnyOnCallPredicate<E, S> implements ClewEventPredicate<E, S> {
    @Override
    @PreAuthorize("hasRole('ONCALL')")
    public boolean accepts(E event, S subscription, ClewEventContext ctx) {
      return true;
    }
  }

  static class OnCallHeadSource implements ClewEventSource<IncidentOpened, ByTeam, Long> {
    @Override
    @PreAuthorize("hasRole('ONCALL')")
    public Long head(ByTeam subscription, ClewEventContext ctx) {
      return 1L;
    }

    @Override
    public ClewEventPage<IncidentOpened, Long> read(
        Long after, ByTeam subscription, ClewEventReadContext ctx) {
      return ClewEventPage.of(List.of(), after);
    }
  }

  static class OnCallReadSource implements ClewEventSource<IncidentOpened, ByTeam, Long> {
    @Override
    public Long head(ByTeam subscription, ClewEventContext ctx) {
      return 1L;
    }

    @Override
    @PreAuthorize("hasRole('ONCALL')")
    public ClewEventPage<IncidentOpened, Long> read(
        Long after, ByTeam subscription, ClewEventReadContext ctx) {
      return ClewEventPage.of(List.of(), after);
    }
  }

  /** A service of the application that checks only who calls. */
  static class Reports {
    @PreAuthorize("authentication.name == 'alice'")
    public void forAlice() {
      // the proxy decides
    }

    @PreAuthorize("authentication.name == 'bob'")
    public void forBob() {
      // the proxy decides
    }
  }

  private static AuthorizationDeniedException denied() {
    return new AuthorizationDeniedException(SECRET, new AuthorizationDecision(false));
  }

  // ---------------------------------------------------------------- helpers

  private AnnotationConfigApplicationContext context(Class<?> security) {
    AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
    contexts.add(context);
    context.register(security);
    return context;
  }

  /** The {@code type} bean of a context with {@code security}: its proxy when it has one. */
  private Object bean(Class<?> security, Class<?> type) {
    AnnotationConfigApplicationContext context = context(security);
    context.registerBean("bean", type);
    context.refresh();
    return context.getBean("bean");
  }

  /** As {@link #bean(Class, Class)}, for a bean that {@code supplier} makes, such as a lambda. */
  private <T> Object bean(Class<?> security, Class<T> type, Supplier<T> supplier) {
    AnnotationConfigApplicationContext context = context(security);
    context.registerBean("bean", type, supplier);
    context.refresh();
    return context.getBean("bean");
  }

  private static <T> EventBean<T> eventBean(T bean, Class<?> beanClass) {
    return bean == null ? null : new EventBean<>(bean, beanClass, ByTeam.class);
  }

  private void serve(
      ClewEventAccess<?, ?> access,
      Class<?> accessClass,
      ClewEventPredicate<?, ?> predicate,
      ClewEventSource<?, ?, ?> source) {
    if (contexts.isEmpty()) {
      context(JdkProxies.class).refresh();
    }
    HandlerAccess security =
        new MethodSecurityHandlerAccess(contexts.getLast(), new PlainIdentityAuthentications());
    EventDeclaration declaration =
        new EventDeclaration(
            payloadType,
            EVENT,
            null,
            "An incident was opened",
            ByTeam.class,
            source == null ? Duration.ofHours(1) : null,
            Duration.ofSeconds(30),
            eventBean(access, accessClass),
            predicate == null
                ? null
                : eventBean(predicate, AopProxyUtils.ultimateTargetClass(predicate)),
            source == null ? null : eventBean(source, AopProxyUtils.ultimateTargetClass(source)),
            source == null ? null : Long.class);
    EventCatalog catalog =
        EventCatalog.of(List.of(declaration), new ToolSchemaGenerator(binding), security);
    List<ClewExceptionTranslator<?>> registered = new ArrayList<>(translators);
    registered.add(new AccessDeniedTranslator());
    HandlerFailures failures =
        new HandlerFailures(new ExceptionTranslators(registered), wire, binding);
    byte[] key = new byte[32];
    new SecureRandom().nextBytes(key);
    EventCursors cursors =
        new EventCursors(
            new Sealer(EncryptionKeys.of(Base64.getEncoder().encodeToString(key), List.of())),
            wire);
    EventSettings settings = new EventSettings(100, 1000, 10_000);
    InMemoryEventStore store = new InMemoryEventStore(clock, 100);
    appender = new EventAppender(catalog, store, binding, clock, ClewObservations.NOOP);
    methods = new MethodRegistry();
    new EventHandlers(
            catalog,
            new HostedPoll(
                store, cursors, settings, binding, clock, failures, ClewObservations.NOOP),
            new SourcedPoll(cursors, settings, binding, clock, failures, ClewObservations.NOOP),
            binding,
            failures,
            ClewObservations.NOOP,
            null)
        .registerWith(methods);
  }

  /** Serves the event with an access bean, which may be a proxy. */
  private void serve(Object bean) {
    serve((ClewEventAccess<?, ?>) bean, AopUtils.getTargetClass(bean), null, null);
  }

  private void serveLambda(ClewEventAccess<IncidentOpened, ByTeam> lambda) {
    serve(bean(JdkProxies.class, ClewEventAccess.class, () -> lambda));
  }

  private JsonNode send(String method, String params) {
    return methods
        .find(method)
        .orElseThrow()
        .handle(
            wire.readTree(params), new RequestContext(null, ALICE, null, null), new IgnoringSink());
  }

  private List<String> listed() {
    return asReceived(send("events/list", "{}"))
        .required("events")
        .valueStream()
        .map(event -> event.required("name").stringValue())
        .toList();
  }

  private JsonNode poll(String team, String cursor) {
    return send(
        "events/poll",
        "{\"name\":\"%s\",\"arguments\":{\"team\":\"%s\"},\"cursor\":%s}"
            .formatted(EVENT, team, cursor == null ? "null" : '"' + cursor + '"'));
  }

  private String start(String team) {
    return poll(team, null).required("cursor").stringValue();
  }

  private JsonRpcException refusal(String team, String cursor) {
    return catchThrowableOfType(JsonRpcException.class, () -> poll(team, cursor));
  }

  private static void assertForbidden(JsonRpcException refused) {
    assertThat(refused.code()).isEqualTo(-32024);
    assertThat(refused).hasMessage("Forbidden");
    assertThat(refused.data()).isNull();
  }

  private static void signIn(String... authorities) {
    SecurityContextHolder.getContext()
        .setAuthentication(
            UsernamePasswordAuthenticationToken.authenticated(
                "alice", null, AuthorityUtils.createAuthorityList(authorities)));
  }

  private static final class IgnoringSink implements ResponseSink {
    @Override
    public void notify(JsonRpcNotification notification) {
      // events send none
    }

    @Override
    public void respond(JsonRpcResponse response) {
      // the handler returns its result
    }
  }

  // ---------------------------------------------------------------- tests

  @Nested
  class An_annotated_access_bean {

    static Stream<Arguments> on_call_beans() {
      return Stream.of(
              OnCallAccess.class,
              OnCallClassAccess.class,
              InheritedOnCallAccess.class,
              ContractOnCallAccess.class)
          .flatMap(type ->
              Stream.of(
                  Arguments.of(JdkProxies.class, type), Arguments.of(CglibProxies.class, type)));
    }

    private Object proxied(Class<?> security, Class<?> type) {
      Object bean = bean(security, type);
      assertThat(AopUtils.isJdkDynamicProxy(bean)).isEqualTo(security == JdkProxies.class);
      assertThat(AopUtils.isCglibProxy(bean)).isEqualTo(security == CglibProxies.class);
      return bean;
    }

    @ParameterizedTest
    @ValueSource(classes = {JdkProxies.class, CglibProxies.class})
    void pre_authorize_reading_the_subscription_denies_with_32024(Class<?> security) {
      serve(proxied(security, TeamAccess.class));
      signIn("team:payments");

      assertThat(listed()).containsExactly(EVENT);
      assertThat(poll("payments", null).required("events")).isEmpty();
      assertForbidden(refusal("search", null));
    }

    @ParameterizedTest
    @MethodSource("on_call_beans")
    void an_argument_free_pre_authorize_hides_the_event_from_lists_and_polls_are_not_found(
        Class<?> security, Class<?> type) {
      serve(proxied(security, type));
      signIn("ROLE_USER");

      assertThat(listed()).isEmpty();
      JsonRpcException refused = refusal("payments", null);
      assertThat(refused.code()).isEqualTo(-32023);
      assertThat(refused.data()).hasToString("{\"kind\":\"event\"}");

      signIn("ROLE_ONCALL");

      assertThat(listed()).containsExactly(EVENT);
      assertThat(poll("payments", null).required("events")).isEmpty();
    }

    @Test
    void without_a_live_authentication_it_is_checked_as_the_requests_caller() {
      serve(proxied(JdkProxies.class, NamesakeAccess.class));

      assertThat(poll("alice", null).required("events")).isEmpty();
      assertForbidden(refusal("bob", null));
      assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void an_annotated_allows_without_a_security_proxy_fails_startup() {
      Object bean = bean(NoMethodSecurity.class, TeamAccess.class);

      assertThatThrownBy(() -> serve(bean))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage(
              "Handler %s.allows carries @PreAuthorize, which no Spring Security method-security"
                      .formatted(TeamAccess.class.getName())
                  + " proxy applies to it, so the check would be skipped. Annotate a"
                  + " @Configuration class with @EnableMethodSecurity (prePostEnabled must stay"
                  + " true), in its default proxy mode (not AdviceMode.ASPECTJ).");
    }

    @Test
    void a_jdk_proxys_own_class_is_refused_rather_than_left_open() {
      var bean = (ClewEventAccess<?, ?>) proxied(JdkProxies.class, OnCallAccess.class);
      Class<?> proxyClass = bean.getClass();

      assertThatThrownBy(() -> serve(bean, proxyClass, null, null))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessageContaining("has no allows method for " + ByTeam.class.getName());
    }
  }

  @Nested
  class An_access_bean_with_only_code {

    @Test
    void a_code_only_access_bean_lists_the_event_and_denies_with_32024() {
      serve(bean(JdkProxies.class, CodeAccess.class));

      assertThat(listed()).containsExactly(EVENT);
      assertThat(poll("payments", null).required("events")).isEmpty();
      assertForbidden(refusal("search", null));
    }

    @Test
    void a_lambda_sees_the_live_authentication() {
      serveLambda((subscription, ctx) -> {
        Authentication caller = SecurityContextHolder.getContext().getAuthentication();
        return caller != null
            && AuthorityUtils.authorityListToSet(caller.getAuthorities())
                .contains("team:" + subscription.team());
      });
      signIn("team:payments");

      assertThat(listed()).containsExactly(EVENT);
      assertThat(poll("payments", null).required("events")).isEmpty();
      assertForbidden(refusal("search", null));
    }

    @Test
    void a_method_reference_to_a_secured_bean_is_checked_by_its_proxy() {
      Teams teams = (Teams) bean(CglibProxies.class, Teams.class);
      serveLambda(teams::mayFollow);
      signIn("team:payments");

      assertThat(poll("payments", null).required("events")).isEmpty();
      assertForbidden(refusal("search", null));
    }

    @Test
    void a_lambda_of_an_annotated_interface_fails_startup() {
      OnCallContract lambda = (subscription, ctx) -> true;
      Object bean = bean(JdkProxies.class, OnCallContract.class, () -> lambda);

      assertThatThrownBy(() -> serve(bean))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessageContaining(OnCallContract.class.getName())
          .hasMessageEndingWith("write the access bean as a class");
    }
  }

  @Nested
  class An_annotated_predicate_or_source {

    private void serveBean(Object bean) {
      if (bean instanceof ClewEventPredicate<?, ?> predicate) {
        serve(null, null, predicate, null);
      } else {
        serve(null, null, null, (ClewEventSource<?, ?, ?>) bean);
      }
    }

    @ParameterizedTest
    @CsvSource({
      "OnCallPredicate, accepts",
      "OnCallClassPredicate, accepts",
      "AnyOnCallPredicate, accepts",
      "OnCallHeadSource, head",
      "OnCallReadSource, read"
    })
    void without_a_security_proxy_fails_startup(String type, String method)
        throws ClassNotFoundException {
      Class<?> beanClass = Class.forName(EventAccessSecurityTest.class.getName() + "$" + type);
      Object bean = bean(NoMethodSecurity.class, beanClass);

      assertThatThrownBy(() -> serveBean(bean))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith(
              "Handler %s.%s carries @PreAuthorize, which no Spring Security method-security"
                  .formatted(beanClass.getName(), method));
    }

    @ParameterizedTest
    @ValueSource(classes = {JdkProxies.class, CglibProxies.class})
    void a_proxied_predicate_starts_and_is_enforced(Class<?> security) {
      serveBean(bean(security, OnCallPredicate.class));
      signIn("ROLE_ONCALL");
      String cursor = start("payments");
      appender.append(
          List.of(appender.toNewEvent(new IncidentOpened("INC-1", "payments")).orElseThrow()));

      assertThat(poll("payments", cursor).required("events")).hasSize(1);

      signIn("ROLE_USER");

      assertForbidden(refusal("payments", cursor));
    }

    @ParameterizedTest
    @ValueSource(classes = {JdkProxies.class, CglibProxies.class})
    void a_proxied_source_starts_and_is_enforced(Class<?> security) {
      serveBean(bean(security, OnCallHeadSource.class));
      signIn("ROLE_ONCALL");

      assertThat(poll("payments", null).required("events")).isEmpty();

      signIn("ROLE_USER");

      assertForbidden(refusal("payments", null));
    }
  }

  @Nested
  class A_denial_thrown_during_a_poll {

    @Test
    void from_a_predicate_is_forbidden() {
      ClewEventPredicate<IncidentOpened, ByTeam> refusing =
          (event, subscription, ctx) -> {
            throw denied();
          };
      serve(null, null, refusing, null);
      String cursor = start("payments");
      appender.append(
          List.of(appender.toNewEvent(new IncidentOpened("INC-1", "payments")).orElseThrow()));

      assertForbidden(refusal("payments", cursor));
    }

    @Test
    void from_a_sources_head_is_forbidden() {
      serve(null, null, null, new RefusingSource(true));

      assertForbidden(refusal("payments", null));
    }

    @Test
    void from_a_sources_read_is_forbidden() {
      serve(null, null, null, new RefusingSource(false));

      assertForbidden(refusal("payments", start("payments")));
    }

    @Test
    void an_app_translator_for_access_denied_wins_on_events() {
      translators.add(
          ClewExceptionTranslator.of(
              AccessDeniedException.class, _ -> ProtocolError.of(-32099, "Not for you")));
      serve(bean(JdkProxies.class, TeamAccess.class));
      signIn("team:payments");

      JsonRpcException refused = refusal("search", null);

      assertThat(refused.code()).isEqualTo(-32099);
      assertThat(refused).hasMessage("Not for you");
    }

    @Test
    void an_authentication_failure_is_no_denial_as_in_a_tool() {
      serveLambda((subscription, ctx) -> {
        throw new BadCredentialsException(SECRET);
      });

      JsonRpcException failed = refusal("payments", null);

      assertThat(failed.code()).isEqualTo(-32603);
      assertThat(failed).hasMessage("Internal error");
    }
  }

  /** The application code a poll can run, none of it with a security annotation of its own. */
  enum Code {
    LAMBDA_ACCESS,
    PREDICATE,
    SOURCE_HEAD,
    SOURCE_READ
  }

  @Nested
  class Code_with_no_annotation {

    private final List<Authentication> seen = new ArrayList<>();

    /** Serves the event with beans that run {@code action} where {@code code} says. */
    private void serveRunning(Code code, Runnable action) {
      switch (code) {
        case LAMBDA_ACCESS -> {
          ClewEventAccess<IncidentOpened, ByTeam> access =
              (subscription, ctx) -> {
                action.run();
                return true;
              };
          serve(access, access.getClass(), null, null);
        }
        case PREDICATE -> {
          ClewEventPredicate<IncidentOpened, ByTeam> predicate =
              (event, subscription, ctx) -> {
                action.run();
                return true;
              };
          serve(null, null, predicate, null);
        }
        case SOURCE_HEAD -> serve(null, null, null, new RunningSource(action, () -> {}));
        case SOURCE_READ -> serve(null, null, null, new RunningSource(() -> {}, action));
      }
    }

    private record RunningSource(Runnable onHead, Runnable onRead)
        implements ClewEventSource<IncidentOpened, ByTeam, Long> {

      @Override
      public Long head(ByTeam subscription, ClewEventContext ctx) {
        onHead.run();
        return 1L;
      }

      @Override
      public ClewEventPage<IncidentOpened, Long> read(
          Long after, ByTeam subscription, ClewEventReadContext ctx) {
        onRead.run();
        return ClewEventPage.of(List.of(), after);
      }
    }

    /** The cursor of a poll that reaches {@code code}. */
    private String cursorFor(Code code) {
      return switch (code) {
        case LAMBDA_ACCESS, SOURCE_HEAD -> null;
        case SOURCE_READ -> start("payments");
        case PREDICATE -> {
          String cursor = start("payments");
          IncidentOpened opened = new IncidentOpened("INC-1", "payments");
          appender.append(List.of(appender.toNewEvent(opened).orElseThrow()));
          yield cursor;
        }
      };
    }

    private void see() {
      seen.add(SecurityContextHolder.getContext().getAuthentication());
    }

    private void assertHolderEmpty() {
      assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @ParameterizedTest
    @EnumSource
    void sees_the_requests_caller_without_a_live_authentication(Code code) {
      serveRunning(code, this::see);

      poll("payments", cursorFor(code));

      assertThat(seen).singleElement().extracting(Authentication::getName).isEqualTo("alice");
      assertHolderEmpty();
    }

    @ParameterizedTest
    @EnumSource
    void sees_the_live_authentication_when_there_is_one(Code code) {
      signIn("team:payments");
      Authentication live = SecurityContextHolder.getContext().getAuthentication();
      serveRunning(code, this::see);

      poll("payments", cursorFor(code));

      assertThat(seen).singleElement().isSameAs(live);
      assertThat(SecurityContextHolder.getContext().getAuthentication()).isSameAs(live);
    }

    @ParameterizedTest
    @EnumSource
    void may_call_a_secured_bean_as_the_caller(Code code) {
      Reports reports = (Reports) bean(CglibProxies.class, Reports.class);
      serveRunning(code, reports::forAlice);

      assertThat(poll("payments", cursorFor(code)).has("cursor")).isTrue();
      assertHolderEmpty();
    }

    @ParameterizedTest
    @EnumSource
    void is_refused_by_a_secured_bean_for_another_caller(Code code) {
      Reports reports = (Reports) bean(CglibProxies.class, Reports.class);
      serveRunning(code, reports::forBob);
      String cursor = cursorFor(code);

      assertForbidden(refusal("payments", cursor));
      assertHolderEmpty();
    }

    @ParameterizedTest
    @EnumSource
    void leaves_no_caller_behind_when_it_throws(Code code) {
      serveRunning(
          code,
          () -> {
            see();
            throw new IllegalStateException(SECRET);
          });
      String cursor = cursorFor(code);

      assertThat(refusal("payments", cursor).code()).isEqualTo(-32603);
      assertThat(seen).singleElement().isNotNull();
      assertHolderEmpty();
    }

    @ParameterizedTest
    @EnumSource
    void leaves_the_list_as_it_was_built_at_startup(Code code) {
      serveRunning(code, this::see);

      assertThat(send("events/list", "{}")).isSameAs(send("events/list", "{}"));
      assertThat(listed()).containsExactly(EVENT);
    }
  }

  @Nested
  class A_payload_accessor {

    /** Publishes {@code payload}, and gives a cursor from before it. */
    private String publish(Object payload) {
      payloadType = payload.getClass();
      ClewEventPredicate<Object, ByTeam> all = (event, subscription, ctx) -> true;
      serve(null, null, all, null);
      String cursor = start("payments");
      appender.append(List.of(appender.toNewEvent(payload).orElseThrow()));
      return cursor;
    }

    @Test
    void sees_the_caller() {
      String cursor = publish(new Viewed("nobody"));

      assertThat(poll("payments", cursor).at("/events/0/data/viewer").stringValue())
          .isEqualTo("alice");
      assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void that_is_refused_is_forbidden() {
      String cursor = publish(new Withheld("INC-1"));

      assertForbidden(refusal("payments", cursor));
    }
  }

  /** A tool that is refused. */
  static class RefusedTool {
    @ClewTool(description = "Refuses")
    public String refuses() {
      throw denied();
    }
  }

  @Nested
  class With_the_auto_configured_beans {

    private int codeOfRefusedTool(ClewEngine engine) {
      List<JsonRpcResponse> responses = new ArrayList<>();
      ResponseSink sink =
          new ResponseSink() {
            @Override
            public void notify(JsonRpcNotification notification) {
              // only the response is looked at
            }

            @Override
            public void respond(JsonRpcResponse response) {
              responses.add(response);
            }
          };
      RequestMeta meta =
          new RequestMeta(ProtocolVersion.CURRENT, JsonNodeFactory.instance.objectNode(), null);
      JsonNode params = wire.readTree("{\"name\":\"refuses\"}");
      engine.handle(
          new JsonRpcRequest(JsonNodeFactory.instance.numberNode(1), "tools/call", params),
          RequestContext.of(meta),
          sink);
      return ((JsonRpcError) responses.getFirst()).code();
    }

    @Test
    void tools_still_answer_32001() {
      ClewTestRunners.applicationContext()
          .withConfiguration(
              AutoConfigurations.of(
                  ClewEngineAutoConfiguration.class, ClewMethodSecurityAutoConfiguration.class))
          .withBean(RefusedTool.class)
          .run(context -> {
            HandlerFailures failures = context.getBean(HandlerFailures.class);
            HandlerFailures events = failures.forEvents();

            assertThat(codeOfRefusedTool(context.getBean(ClewEngine.class))).isEqualTo(-32001);
            assertThat(failures.toProtocolFailure("prompt 'x'", denied()).code()).isEqualTo(-32001);
            assertForbidden(events.toProtocolFailure("event 'x'", denied()));
          });
    }
  }
}
