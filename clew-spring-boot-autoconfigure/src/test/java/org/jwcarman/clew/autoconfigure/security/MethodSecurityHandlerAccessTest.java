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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.annotation.security.DenyAll;
import jakarta.annotation.security.PermitAll;
import jakarta.annotation.security.RolesAllowed;
import java.io.Serializable;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.aopalliance.intercept.MethodInvocation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.ClewTask;
import org.jwcarman.clew.engine.access.GatedCall;
import org.jwcarman.clew.engine.access.HandlerGate;
import org.jwcarman.clew.engine.handler.HandlerMethod;
import org.slf4j.LoggerFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.PermissionEvaluator;
import org.springframework.security.access.annotation.Secured;
import org.springframework.security.access.expression.method.DefaultMethodSecurityExpressionHandler;
import org.springframework.security.access.expression.method.MethodSecurityExpressionHandler;
import org.springframework.security.access.hierarchicalroles.RoleHierarchy;
import org.springframework.security.access.hierarchicalroles.RoleHierarchyImpl;
import org.springframework.security.access.prepost.PostAuthorize;
import org.springframework.security.access.prepost.PostFilter;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.access.prepost.PreFilter;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.security.authorization.AuthorizationEventPublisher;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.AuthorizationManagerFactory;
import org.springframework.security.authorization.AuthorizationResult;
import org.springframework.security.authorization.DefaultAuthorizationManagerFactory;
import org.springframework.security.authorization.SpringAuthorizationEventPublisher;
import org.springframework.security.authorization.event.AuthorizationDeniedEvent;
import org.springframework.security.authorization.method.AuthorizeReturnObject;
import org.springframework.security.authorization.method.MethodInvocationResult;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.core.GrantedAuthorityDefaults;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AnnotationTemplateExpressionDefaults;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.parameters.P;
import org.springframework.security.util.SimpleMethodInvocation;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class MethodSecurityHandlerAccessTest {

  private static final ClewIdentity ALICE = new ClewIdentity(null, "alice", Map.of());

  private final List<AnnotationConfigApplicationContext> contexts = new ArrayList<>();

  @AfterEach
  void tearDown() {
    contexts.forEach(AnnotationConfigApplicationContext::close);
    SecurityContextHolder.clearContext();
  }

  // ---------------------------------------------------------------- fixtures

  /** A bean the expressions call by name. */
  public static class Policy {
    public boolean allows(Authentication authentication) {
      return "alice".equals(authentication.getName());
    }

    public boolean refuse() {
      throw new AccessDeniedException("no");
    }
  }

  @Retention(RetentionPolicy.RUNTIME)
  @Target(ElementType.METHOD)
  @PreAuthorize("hasRole('ADMIN')")
  public @interface IsAdmin {}

  @Retention(RetentionPolicy.RUNTIME)
  @Target(ElementType.METHOD)
  @PreAuthorize("hasRole('{role}')")
  public @interface HasRole {
    String role();
  }

  public static class Handlers {
    public String open() {
      return "open";
    }

    @PreAuthorize("hasRole('ADMIN')")
    public String admin() {
      return "admin";
    }

    @PreAuthorize("hasRole('USER')")
    public String user() {
      return "user";
    }

    @PreAuthorize("hasAuthority('SCOPE_read')")
    public String reader() {
      return "reader";
    }

    @PreAuthorize("@policy.allows(authentication)")
    public String byBean() {
      return "byBean";
    }

    @PreAuthorize("@policy.refuse()")
    public String refused() {
      return "refused";
    }

    @PreAuthorize("isAuthenticated()")
    public String authenticated() {
      return "authenticated";
    }

    @Secured("ROLE_ADMIN")
    public String secured() {
      return "secured";
    }

    @Secured("ROLE_USER")
    public String securedUser() {
      return "securedUser";
    }

    @PreAuthorize("hasRole('USER')")
    @Secured("ROLE_ADMIN")
    public String both() {
      return "both";
    }

    @IsAdmin
    public String meta() {
      return "meta";
    }

    @HasRole(role = "ADMIN")
    public String templated() {
      return "templated";
    }

    @PreAuthorize("#owner == authentication.name")
    public String owned(String owner) {
      return "owned by " + owner;
    }

    @Secured("ROLE_USER")
    @PreAuthorize("#owner == authentication.name")
    public String securedAndOwned(String owner) {
      return "owned by " + owner;
    }

    @PreAuthorize("#who != 'root'")
    public String aliased(@P("who") String owner) {
      return "owned by " + owner;
    }

    @PreAuthorize("#customName != 'root'")
    public String customName(String name) {
      return name;
    }

    @RolesAllowed("ADMIN")
    public String rolesAllowed() {
      return "rolesAllowed";
    }

    @DenyAll
    public String denyAll() {
      return "denyAll";
    }

    @PermitAll
    public String permitAll() {
      return "permitAll";
    }

    @PostAuthorize("returnObject == authentication.name")
    public String checkedResult() {
      return "alice";
    }

    @PreFilter("filterObject != 'x'")
    public String preFiltered(List<String> values) {
      return String.join(",", values);
    }

    @PreFilter(value = "filterObject != 'x'", filterTarget = "values")
    public String preFilteredNamed(List<String> values, String label) {
      return label + String.join(",", values);
    }

    @PreFilter(value = "filterObject != 'x'", filterTarget = "  ")
    public String preFilteredBlank(List<String> values) {
      return String.join(",", values);
    }

    @PreFilter("filterObject != 'x'")
    public String preFilteredTwo(List<String> values, String label) {
      return label + String.join(",", values);
    }

    @PostFilter("filterObject != 'x'")
    public List<String> postFiltered() {
      return new ArrayList<>(List.of("a", "x"));
    }
  }

  @PreAuthorize("hasRole('ADMIN')")
  public static class AdminHandlers {
    public String anything() {
      return "anything";
    }
  }

  public static class BeanHandlers {
    @PreAuthorize("hasPermission('doc', 'read')")
    public String readable() {
      return "readable";
    }

    @PreAuthorize("hasRole('admin')")
    public String admin() {
      return "admin";
    }
  }

  /** A result whose own method is secured, which only a result proxy would enforce. */
  public static class Account {
    @PreAuthorize("hasRole('ADMIN')")
    public String secret() {
      return "secret";
    }
  }

  @Retention(RetentionPolicy.RUNTIME)
  @Target(ElementType.METHOD)
  @AuthorizeReturnObject
  public @interface SecuredResult {}

  public static class ReturnObjectHandlers {
    @AuthorizeReturnObject
    public Account onMethod() {
      return new Account();
    }

    @SecuredResult
    public Account meta() {
      return new Account();
    }

    @AuthorizeReturnObject
    public void nothing() {
      // Spring proxies no result of a void method, so there is nothing to refuse
    }
  }

  @AuthorizeReturnObject
  public static class ReturnObjectClass {
    public Account account() {
      return new Account();
    }
  }

  public static class TaskHandlers {
    @ClewTask
    @PostAuthorize("returnObject != null")
    public String postAuthorized() {
      return "post";
    }

    @ClewTask
    @PostFilter("filterObject != 'x'")
    public List<String> postFiltered() {
      return new ArrayList<>(List.of("a"));
    }

    @ClewTask
    @PreAuthorize("hasRole('USER')")
    public String preAuthorized() {
      return "pre";
    }

    @ClewTask
    @PreFilter("filterObject != 'x'")
    public String preFiltered(List<String> values) {
      return String.join(",", values);
    }
  }

  /** Publishes refusals as Spring Security's own publisher does, and records each one. */
  @Configuration(proxyBeanMethods = false)
  static class Events {

    final List<AuthorizationDeniedEvent<?>> denied = new ArrayList<>();

    @Bean
    AuthorizationEventPublisher authorizationEventPublisher(ApplicationEventPublisher events) {
      return new SpringAuthorizationEventPublisher(events);
    }

    @EventListener
    void on(AuthorizationDeniedEvent<?> event) {
      denied.add(event);
    }
  }

  /** Records refusals with no publisher to send them. */
  @Configuration(proxyBeanMethods = false)
  static class Listener {

    final List<AuthorizationDeniedEvent<?>> denied = new ArrayList<>();

    @EventListener
    void on(AuthorizationDeniedEvent<?> event) {
      denied.add(event);
    }
  }

  /** Grants only the {@code read} permission. */
  static class ReadOnly implements PermissionEvaluator {
    @Override
    public boolean hasPermission(Authentication authentication, Object target, Object permission) {
      return "read".equals(permission);
    }

    @Override
    public boolean hasPermission(
        Authentication authentication, Serializable id, String type, Object permission) {
      return "read".equals(permission);
    }
  }

  @Configuration
  static class Beans {
    @Bean
    Policy policy() {
      return new Policy();
    }
  }

  @Configuration
  static class Hierarchy {
    @Bean
    RoleHierarchy roleHierarchy() {
      return RoleHierarchyImpl.fromHierarchy("ROLE_ADMIN > ROLE_USER");
    }
  }

  @Configuration
  static class Templates {
    @Bean
    AnnotationTemplateExpressionDefaults templateDefaults() {
      return new AnnotationTemplateExpressionDefaults();
    }
  }

  @Configuration
  static class Permissions {
    @Bean
    PermissionEvaluator permissionEvaluator() {
      return new ReadOnly();
    }
  }

  @Configuration
  static class ExpressionHandler {
    @Bean
    MethodSecurityExpressionHandler expressionHandler() {
      DefaultMethodSecurityExpressionHandler handler = new DefaultMethodSecurityExpressionHandler();
      handler.setPermissionEvaluator(new ReadOnly());
      return handler;
    }
  }

  @Configuration
  static class NoRolePrefix {
    @Bean
    AuthorizationManagerFactory<MethodInvocation> authorizationManagerFactory() {
      DefaultAuthorizationManagerFactory<MethodInvocation> factory =
          new DefaultAuthorizationManagerFactory<>();
      factory.setRolePrefix("");
      return factory;
    }
  }

  @Configuration
  static class ScopePrefix {
    @Bean
    static GrantedAuthorityDefaults grantedAuthorityDefaults() {
      return new GrantedAuthorityDefaults("SCOPE_");
    }
  }

  /** No method-security proxy at all. */
  @Configuration
  static class NoProxy {}

  @Configuration
  @EnableMethodSecurity
  static class MethodSecurity {}

  @Configuration
  @EnableMethodSecurity(prePostEnabled = false, securedEnabled = true)
  static class SecuredOnly {}

  // ---------------------------------------------------------------- helpers

  private ApplicationContext context(Class<?>... components) {
    AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(components);
    contexts.add(context);
    return context;
  }

  private static HandlerGate gate(ApplicationContext context, Class<?> type, String name) {
    Object bean = context.getBean(type);
    HandlerMethod handler = HandlerMethod.of(method(type, name), type, "Tool method");
    return new MethodSecurityHandlerAccess(context, new PlainIdentityAuthentications())
        .gate(handler, bean);
  }

  private static Method method(Class<?> type, String name) {
    return Arrays.stream(type.getMethods())
        .filter(m -> m.getName().equals(name))
        .findFirst()
        .orElseThrow();
  }

  private static void signIn(String name, String... authorities) {
    SecurityContextHolder.getContext()
        .setAuthentication(
            UsernamePasswordAuthenticationToken.authenticated(
                name, null, AuthorityUtils.createAuthorityList(authorities)));
  }

  private static GatedCall call(
      ApplicationContext context, Class<?> type, String name, Object... arguments) {
    return new GatedCall(method(type, name), context.getBean(type), arguments, ALICE, false);
  }

  private static Supplier<Object> proceed(AtomicBoolean ran, Object value) {
    return () -> {
      ran.set(true);
      return value;
    };
  }

  // ---------------------------------------------------------------- tests

  @Nested
  class Unannotated {

    @Test
    void unannotated_handler_gets_a_gate_visible_to_all_that_still_runs_as_the_caller() {
      ApplicationContext context = context(Handlers.class);

      HandlerGate gate = gate(context, Handlers.class, "open");

      assertThat(gate).isInstanceOf(CallerGate.class);
      assertThat(gate.isOpen()).isFalse();
      assertThat(gate.visibleToAll()).isTrue();
      assertThat(gate.argumentDependent()).isFalse();
      assertThat(gate.permits(ALICE)).isTrue();
      assertThat(gate.admits(ALICE)).isTrue();
    }
  }

  @Nested
  class Evaluated_by_spring {

    @Test
    void pre_authorize_and_secured_are_evaluated_by_spring() {
      ApplicationContext context = context(Beans.class, Handlers.class);
      signIn("alice", "ROLE_ADMIN", "SCOPE_read");

      assertThat(gate(context, Handlers.class, "admin").permits(ALICE)).isTrue();
      assertThat(gate(context, Handlers.class, "reader").permits(ALICE)).isTrue();
      assertThat(gate(context, Handlers.class, "byBean").permits(ALICE)).isTrue();
      assertThat(gate(context, Handlers.class, "secured").permits(ALICE)).isTrue();
      assertThat(gate(context, Handlers.class, "user").permits(ALICE)).isFalse();
      assertThat(gate(context, Handlers.class, "securedUser").permits(ALICE)).isFalse();

      signIn("bob", "ROLE_USER");

      assertThat(gate(context, Handlers.class, "admin").permits(ALICE)).isFalse();
      assertThat(gate(context, Handlers.class, "reader").permits(ALICE)).isFalse();
      assertThat(gate(context, Handlers.class, "byBean").permits(ALICE)).isFalse();
      assertThat(gate(context, Handlers.class, "secured").permits(ALICE)).isFalse();
      assertThat(gate(context, Handlers.class, "user").permits(ALICE)).isTrue();
    }

    @Test
    void a_role_hierarchy_bean_is_honoured() {
      ApplicationContext context = context(Hierarchy.class, Handlers.class);
      signIn("alice", "ROLE_ADMIN");

      assertThat(gate(context, Handlers.class, "user").permits(ALICE)).isTrue();
      assertThat(gate(context, Handlers.class, "securedUser").permits(ALICE)).isTrue();
    }

    @Test
    void the_gate_is_closed_and_argument_free() {
      HandlerGate gate = gate(context(Handlers.class), Handlers.class, "admin");

      assertThat(gate.isOpen()).isFalse();
      assertThat(gate.argumentDependent()).isFalse();
    }

    @Test
    void an_access_denied_exception_from_the_expression_refuses() {
      ApplicationContext context = context(Beans.class, Handlers.class);
      signIn("alice", "ROLE_ADMIN");

      assertThat(gate(context, Handlers.class, "refused").permits(ALICE)).isFalse();
    }

    @Test
    void template_defaults_expand_meta_annotation_placeholders() {
      ApplicationContext context = context(Templates.class, Handlers.class);
      HandlerGate gate = gate(context, Handlers.class, "templated");

      signIn("alice", "ROLE_ADMIN");
      assertThat(gate.permits(ALICE)).isTrue();
      assertThat(gate.argumentDependent()).isFalse();

      signIn("bob", "ROLE_USER");
      assertThat(gate.permits(ALICE)).isFalse();
    }

    @Test
    void a_manager_with_no_decision_refuses() {
      Logger logger = (Logger) LoggerFactory.getLogger(MethodSecurityGate.class);
      ListAppender<ILoggingEvent> logs = new ListAppender<>();
      boolean additive = logger.isAdditive();
      logger.setAdditive(false);
      logs.start();
      logger.addAppender(logs);
      AuthorizationManager<MethodInvocation> undecided = (authentication, invocation) -> null;
      Method method = method(Handlers.class, "owned");
      HandlerGate gate =
          new MethodSecurityGate(
              "Handler undecided",
              true,
              new SimpleMethodInvocation(new Handlers(), method, new Object[1]),
              List.of(undecided),
              new CallChecks(null, null, null, undecided, null, null),
              new Callers(
                  SecurityContextHolder.getContextHolderStrategy(),
                  new PlainIdentityAuthentications(),
                  null));
      GatedCall call = new GatedCall(method, new Handlers(), new Object[] {"alice"}, ALICE, false);
      Supplier<Object> body = () -> "never";
      try {
        assertThat(gate.permits(ALICE)).isFalse();
        assertThatThrownBy(() -> gate.invoke(call, body))
            .isInstanceOf(AuthorizationDeniedException.class);
      } finally {
        logger.detachAppender(logs);
        logger.setAdditive(additive);
        logs.stop();
      }
      assertThat(logs.list)
          .filteredOn(event -> event.getLevel() == Level.WARN)
          .hasSize(2)
          .allSatisfy(event -> assertThat(event.getFormattedMessage()).contains("undecided"));
    }
  }

  @Nested
  class Both_annotations {

    @Test
    void both_annotations_must_grant() {
      HandlerGate gate = gate(context(Handlers.class), Handlers.class, "both");

      signIn("alice", "ROLE_USER");
      assertThat(gate.permits(ALICE)).isFalse();

      signIn("alice", "ROLE_ADMIN");
      assertThat(gate.permits(ALICE)).isFalse();

      signIn("alice", "ROLE_USER", "ROLE_ADMIN");
      assertThat(gate.permits(ALICE)).isTrue();
    }

    @Test
    void secured_still_decides_the_argument_free_check_of_an_argument_dependent_handler() {
      HandlerGate gate = gate(context(Handlers.class), Handlers.class, "securedAndOwned");

      signIn("alice", "ROLE_ADMIN");
      assertThat(gate.permits(ALICE)).isFalse();

      signIn("alice", "ROLE_USER");
      assertThat(gate.permits(ALICE)).isTrue();
    }
  }

  @Nested
  class Where_annotations_are_found {

    @Test
    void class_level_and_meta_annotations_count() {
      ApplicationContext context = context(Handlers.class, AdminHandlers.class);
      HandlerGate classLevel = gate(context, AdminHandlers.class, "anything");
      HandlerGate meta = gate(context, Handlers.class, "meta");

      signIn("bob", "ROLE_USER");
      assertThat(classLevel.permits(ALICE)).isFalse();
      assertThat(meta.permits(ALICE)).isFalse();

      signIn("alice", "ROLE_ADMIN");
      assertThat(classLevel.permits(ALICE)).isTrue();
      assertThat(meta.permits(ALICE)).isTrue();
    }
  }

  @Nested
  class Which_authentication {

    @Test
    void an_empty_holder_decides_with_the_rebuilt_caller() {
      HandlerGate gate = gate(context(Handlers.class), Handlers.class, "authenticated");

      assertThat(gate.permits(ALICE)).isTrue();
      assertThat(gate.permits(ClewIdentity.ANONYMOUS)).isFalse();
    }

    @Test
    void the_live_authentication_wins_over_the_caller() {
      HandlerGate gate = gate(context(Handlers.class), Handlers.class, "admin");
      signIn("alice", "ROLE_ADMIN");

      assertThat(gate.permits(ClewIdentity.ANONYMOUS)).isTrue();
    }

    @Test
    void a_task_run_checks_with_the_rebuilt_caller_not_the_live_one() {
      ApplicationContext context = context(Handlers.class);
      HandlerGate gate = gate(context, Handlers.class, "owned");
      signIn("bob");
      GatedCall run =
          new GatedCall(
              method(Handlers.class, "owned"),
              context.getBean(Handlers.class),
              new Object[] {"alice"},
              ALICE,
              true);

      assertThat(gate.invoke(run, () -> "ran")).isEqualTo("ran");
    }
  }

  @Nested
  class Argument_dependent {

    @Test
    void argument_dependent_handler_is_listed_and_checked_with_arguments() {
      ApplicationContext context = context(Handlers.class);
      HandlerGate gate = gate(context, Handlers.class, "owned");
      signIn("alice");
      AtomicBoolean ran = new AtomicBoolean();

      assertThat(gate.argumentDependent()).isTrue();
      assertThat(gate.isOpen()).isFalse();
      assertThat(gate.permits(ClewIdentity.ANONYMOUS)).isTrue();

      GatedCall wrongOwner = call(context, Handlers.class, "owned", "bob");
      Supplier<Object> never = proceed(ran, "never");
      assertThatThrownBy(() -> gate.invoke(wrongOwner, never))
          .isInstanceOf(AuthorizationDeniedException.class);
      assertThat(ran).isFalse();

      GatedCall rightOwner = call(context, Handlers.class, "owned", "alice");
      assertThat(gate.invoke(rightOwner, proceed(ran, "ran"))).isEqualTo("ran");
      assertThat(ran).isTrue();
    }

    @Test
    void an_empty_holder_checks_the_arguments_against_the_rebuilt_caller() {
      ApplicationContext context = context(Handlers.class);
      HandlerGate gate = gate(context, Handlers.class, "owned");
      AtomicBoolean ran = new AtomicBoolean();

      assertThat(gate.invoke(call(context, Handlers.class, "owned", "alice"), proceed(ran, "ran")))
          .isEqualTo("ran");
      GatedCall wrongOwner = call(context, Handlers.class, "owned", "bob");
      Supplier<Object> body = proceed(new AtomicBoolean(), "never");
      assertThatThrownBy(() -> gate.invoke(wrongOwner, body))
          .isInstanceOf(AuthorizationDeniedException.class);
    }

    @Test
    void names_from_p_or_unknown_variables_are_checked_at_the_call() {
      ApplicationContext context = context(Handlers.class);
      HandlerGate aliased = gate(context, Handlers.class, "aliased");
      HandlerGate custom = gate(context, Handlers.class, "customName");
      signIn("alice");

      assertThat(aliased.argumentDependent()).isTrue();
      assertThat(custom.argumentDependent()).isTrue();
      GatedCall root = call(context, Handlers.class, "aliased", "root");
      Supplier<Object> body = () -> "never";
      assertThatThrownBy(() -> aliased.invoke(root, body))
          .isInstanceOf(AuthorizationDeniedException.class);
      assertThat(aliased.invoke(call(context, Handlers.class, "aliased", "bob"), () -> "ran"))
          .isEqualTo("ran");
    }

    @Test
    void invoke_of_an_argument_free_gate_leaves_the_decision_to_permits() {
      ApplicationContext context = context(Handlers.class);
      HandlerGate gate = gate(context, Handlers.class, "admin");

      assertThat(gate.invoke(call(context, Handlers.class, "admin"), () -> "ran")).isEqualTo("ran");
    }
  }

  @Nested
  class Every_annotation_is_enforced {

    @Test
    void an_owner_check_is_enforced_under_a_secured_only_proxy() {
      ApplicationContext context = context(SecuredOnly.class, Handlers.class);
      Handlers bean = context.getBean(Handlers.class);
      HandlerGate gate = gate(context, Handlers.class, "securedAndOwned");
      signIn("alice", "ROLE_USER");
      AtomicBoolean ran = new AtomicBoolean();

      assertThat(AopUtils.isAopProxy(bean)).isTrue();
      assertThat(gate.permits(ALICE)).isTrue();
      GatedCall wrongOwner = call(context, Handlers.class, "securedAndOwned", "bob");
      Supplier<Object> body =
          () -> {
            ran.set(true);
            return bean.securedAndOwned("bob");
          };
      assertThatThrownBy(() -> gate.invoke(wrongOwner, body))
          .isInstanceOf(AuthorizationDeniedException.class);
      assertThat(ran).isFalse();
    }

    @ParameterizedTest
    @ValueSource(classes = {NoProxy.class, MethodSecurity.class, SecuredOnly.class})
    void jsr_250_annotations_are_enforced_with_or_without_a_proxy(Class<?> proxy) {
      ApplicationContext context = context(proxy, Handlers.class);
      HandlerGate rolesAllowed = gate(context, Handlers.class, "rolesAllowed");
      HandlerGate denyAll = gate(context, Handlers.class, "denyAll");
      HandlerGate permitAll = gate(context, Handlers.class, "permitAll");

      signIn("bob", "ROLE_USER");
      assertThat(rolesAllowed.permits(ALICE)).isFalse();
      assertThat(denyAll.permits(ALICE)).isFalse();
      assertThat(permitAll.permits(ALICE)).isTrue();

      signIn("alice", "ROLE_ADMIN");
      assertThat(rolesAllowed.permits(ALICE)).isTrue();
      assertThat(denyAll.permits(ALICE)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(classes = {NoProxy.class, MethodSecurity.class, SecuredOnly.class})
    void post_authorize_refuses_on_the_returned_value_after_the_body_ran(Class<?> proxy) {
      ApplicationContext context = context(proxy, Handlers.class);
      HandlerGate gate = gate(context, Handlers.class, "checkedResult");
      GatedCall call = call(context, Handlers.class, "checkedResult");
      AtomicBoolean ran = new AtomicBoolean();
      Supplier<Object> body = proceed(ran, "alice");

      assertThat(gate.argumentDependent()).isFalse();
      signIn("bob");
      assertThat(gate.permits(ALICE)).isTrue();
      assertThatThrownBy(() -> gate.invoke(call, body))
          .isInstanceOf(AuthorizationDeniedException.class);
      assertThat(ran).isTrue();

      signIn("alice");
      assertThat(gate.invoke(call, body)).isEqualTo("alice");
    }

    @Test
    void pre_filter_filters_the_list_argument_in_place() {
      ApplicationContext context = context(Handlers.class);
      Handlers bean = context.getBean(Handlers.class);
      signIn("alice");
      List<String> values = new ArrayList<>(List.of("a", "x", "b"));

      HandlerGate gate = gate(context, Handlers.class, "preFiltered");
      GatedCall call = call(context, Handlers.class, "preFiltered", values);

      assertThat(gate.invoke(call, () -> bean.preFiltered(values))).isEqualTo("a,b");
      assertThat(values).containsExactly("a", "b");
    }

    @Test
    void pre_filter_finds_the_parameter_its_filter_target_names() {
      ApplicationContext context = context(Handlers.class);
      Handlers bean = context.getBean(Handlers.class);
      signIn("alice");
      List<String> values = new ArrayList<>(List.of("x", "c"));

      HandlerGate gate = gate(context, Handlers.class, "preFilteredNamed");
      GatedCall call = call(context, Handlers.class, "preFilteredNamed", values, "=");

      assertThat(gate.invoke(call, () -> bean.preFilteredNamed(values, "="))).isEqualTo("=c");
    }

    @Test
    void pre_filter_with_a_blank_filter_target_filters_the_only_parameter() {
      ApplicationContext context = context(Handlers.class);
      Handlers bean = context.getBean(Handlers.class);
      signIn("alice");
      List<String> values = new ArrayList<>(List.of("x", "d"));

      HandlerGate gate = gate(context, Handlers.class, "preFilteredBlank");
      GatedCall call = call(context, Handlers.class, "preFilteredBlank", values);

      assertThat(gate.invoke(call, () -> bean.preFilteredBlank(values))).isEqualTo("d");
    }

    @Test
    void pre_filter_without_a_target_on_two_parameters_fails_the_call() {
      ApplicationContext context = context(Handlers.class);
      signIn("alice");
      HandlerGate gate = gate(context, Handlers.class, "preFilteredTwo");
      GatedCall call =
          call(context, Handlers.class, "preFilteredTwo", new ArrayList<>(List.of("a")), "=");
      Supplier<Object> body = () -> "never";

      assertThatThrownBy(() -> gate.invoke(call, body))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("filterTarget");
    }

    @Test
    void pre_filter_refuses_a_null_target() {
      ApplicationContext context = context(Handlers.class);
      signIn("alice");
      HandlerGate gate = gate(context, Handlers.class, "preFiltered");
      GatedCall call = call(context, Handlers.class, "preFiltered", (Object) null);
      Supplier<Object> body = () -> "never";

      assertThatThrownBy(() -> gate.invoke(call, body))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("collection");
    }

    @Test
    void post_filter_filters_the_returned_list() {
      ApplicationContext context = context(Handlers.class);
      Handlers bean = context.getBean(Handlers.class);
      signIn("alice");

      HandlerGate gate = gate(context, Handlers.class, "postFiltered");

      assertThat(gate.invoke(call(context, Handlers.class, "postFiltered"), bean::postFiltered))
          .isEqualTo(List.of("a"));
    }
  }

  @Nested
  class Authorize_return_object {

    @ParameterizedTest
    @ValueSource(strings = {"onMethod", "meta"})
    void on_the_method_or_as_a_meta_annotation_fails_startup(String name) {
      ApplicationContext context = context(ReturnObjectHandlers.class);

      assertThatThrownBy(() -> gate(context, ReturnObjectHandlers.class, name))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(ReturnObjectHandlers.class.getName() + "." + name)
          .hasMessageContaining("@AuthorizeReturnObject")
          .hasMessageContaining("Return a DTO");
    }

    @Test
    void on_the_class_fails_startup() {
      ApplicationContext context = context(ReturnObjectClass.class);

      assertThatThrownBy(() -> gate(context, ReturnObjectClass.class, "account"))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(ReturnObjectClass.class.getName() + ".account")
          .hasMessageContaining("secure the result's consumers");
    }

    @Test
    void on_a_void_method_is_ignored_as_spring_ignores_it() {
      ApplicationContext context = context(ReturnObjectHandlers.class);

      assertThat(gate(context, ReturnObjectHandlers.class, "nothing"))
          .isInstanceOf(CallerGate.class);
    }
  }

  @Nested
  class Task_tools {

    @Test
    void post_authorize_or_post_filter_on_a_task_tool_fails_startup() {
      ApplicationContext context = context(TaskHandlers.class);

      assertThatThrownBy(() -> gate(context, TaskHandlers.class, "postAuthorized"))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(TaskHandlers.class.getName() + ".postAuthorized")
          .hasMessageContaining("task");
      assertThatThrownBy(() -> gate(context, TaskHandlers.class, "postFiltered"))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(TaskHandlers.class.getName() + ".postFiltered");
    }

    @Test
    void pre_filter_on_a_task_tool_fails_startup() {
      ApplicationContext context = context(TaskHandlers.class);

      assertThatThrownBy(() -> gate(context, TaskHandlers.class, "preFiltered"))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(TaskHandlers.class.getName() + ".preFiltered")
          .hasMessageContaining("@PreFilter")
          .hasMessageContaining("every run of the task");
    }

    @Test
    void an_argument_free_task_tool_is_gated() {
      HandlerGate gate = gate(context(TaskHandlers.class), TaskHandlers.class, "preAuthorized");
      signIn("alice", "ROLE_USER");

      assertThat(gate.permits(ALICE)).isTrue();
    }
  }

  @Nested
  class Application_beans {

    @Test
    void a_permission_evaluator_bean_is_used() {
      ApplicationContext context = context(Permissions.class, BeanHandlers.class);
      signIn("alice");

      assertThat(gate(context, BeanHandlers.class, "readable").permits(ALICE)).isTrue();
    }

    @Test
    void an_expression_handler_bean_is_used() {
      ApplicationContext context = context(ExpressionHandler.class, BeanHandlers.class);
      signIn("alice");

      assertThat(gate(context, BeanHandlers.class, "readable").permits(ALICE)).isTrue();
    }

    @Test
    void an_authorization_manager_factory_bean_is_used() {
      ApplicationContext context = context(NoRolePrefix.class, BeanHandlers.class);
      HandlerGate gate = gate(context, BeanHandlers.class, "admin");

      signIn("alice", "admin");
      assertThat(gate.permits(ALICE)).isTrue();

      signIn("alice", "ROLE_admin");
      assertThat(gate.permits(ALICE)).isFalse();
    }

    @Test
    void a_granted_authority_defaults_role_prefix_means_what_it_means_to_spring() {
      ApplicationContext context =
          context(ScopePrefix.class, MethodSecurity.class, BeanHandlers.class);
      BeanHandlers proxy = context.getBean(BeanHandlers.class);
      HandlerGate gate = gate(context, BeanHandlers.class, "admin");

      signIn("alice", "SCOPE_admin");
      assertThat(gate.permits(ALICE)).isTrue();
      assertThat(proxy.admin()).isEqualTo("admin");

      signIn("alice", "ROLE_admin");
      assertThat(gate.permits(ALICE)).isFalse();
      assertThatThrownBy(proxy::admin).isInstanceOf(AccessDeniedException.class);
    }
  }

  @Nested
  class Visibility {

    @Test
    void a_gate_with_only_call_checks_is_visible_to_all() {
      ApplicationContext context = context(Handlers.class, AdminHandlers.class);

      assertThat(gate(context, Handlers.class, "owned").visibleToAll()).isTrue();
      assertThat(gate(context, Handlers.class, "postFiltered").visibleToAll()).isTrue();
      assertThat(gate(context, AdminHandlers.class, "anything").visibleToAll()).isFalse();
    }
  }

  @Nested
  class Denial_events {

    @Test
    void a_refused_call_is_published_and_a_hidden_list_entry_is_not() {
      ApplicationContext context = context(Events.class, AdminHandlers.class);
      Events events = context.getBean(Events.class);
      signIn("alice");
      HandlerGate gate = gate(context, AdminHandlers.class, "anything");

      assertThat(gate.permits(ALICE)).isFalse();
      assertThat(events.denied).isEmpty();
      assertThat(gate.admits(ALICE)).isFalse();
      assertThat(events.denied)
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getAuthentication().get().getName()).isEqualTo("alice");
            assertThat(event.getAuthorizationResult().isGranted()).isFalse();
            assertThat(event.getObject()).isInstanceOf(MethodInvocation.class);
          });
    }

    @Test
    void a_call_refused_on_its_arguments_is_published() {
      ApplicationContext context = context(Events.class, Handlers.class);
      Events events = context.getBean(Events.class);
      signIn("alice");
      HandlerGate gate = gate(context, Handlers.class, "owned");
      GatedCall wrongOwner = call(context, Handlers.class, "owned", "bob");
      Supplier<Object> body = () -> "never";

      assertThatThrownBy(() -> gate.invoke(wrongOwner, body))
          .isInstanceOf(AuthorizationDeniedException.class);
      assertThat(events.denied).hasSize(1);
    }

    @Test
    void a_result_refused_after_the_call_is_published() {
      ApplicationContext context = context(Events.class, Handlers.class);
      Events events = context.getBean(Events.class);
      signIn("bob");
      HandlerGate gate = gate(context, Handlers.class, "checkedResult");
      GatedCall call = call(context, Handlers.class, "checkedResult");
      Supplier<Object> body = () -> "alice";

      assertThatThrownBy(() -> gate.invoke(call, body))
          .isInstanceOf(AuthorizationDeniedException.class);
      assertThat(events.denied)
          .singleElement()
          .satisfies(
              event -> assertThat(event.getObject()).isInstanceOf(MethodInvocationResult.class));
    }

    @Test
    void an_undecided_refusal_is_published_as_a_denial() {
      AuthorizationManager<MethodInvocation> undecided = (_, _) -> null;
      List<Object> published = new ArrayList<>();
      AuthorizationEventPublisher publisher =
          new AuthorizationEventPublisher() {
            @Override
            public <T> void publishAuthorizationEvent(
                Supplier<Authentication> authentication, T object, AuthorizationResult result) {
              published.add(result);
            }
          };
      Method method = method(AdminHandlers.class, "anything");
      Logger logger = (Logger) LoggerFactory.getLogger(MethodSecurityGate.class);
      Level level = logger.getLevel();
      logger.setLevel(Level.ERROR);
      try {
        HandlerGate gate =
            new MethodSecurityGate(
                "Handler undecided",
                false,
                new SimpleMethodInvocation(new AdminHandlers(), method, new Object[0]),
                List.of(undecided),
                new CallChecks(null, null, null, null, null, null),
                new Callers(
                    SecurityContextHolder.getContextHolderStrategy(),
                    new PlainIdentityAuthentications(),
                    publisher));

        assertThat(gate.admits(ALICE)).isFalse();
      } finally {
        logger.setLevel(level);
      }
      assertThat(published)
          .singleElement()
          .isInstanceOfSatisfying(
              AuthorizationResult.class, result -> assertThat(result.isGranted()).isFalse());
    }

    @Test
    void without_a_publisher_bean_nothing_is_published() {
      ApplicationContext context = context(Listener.class, AdminHandlers.class);
      signIn("alice");

      assertThat(gate(context, AdminHandlers.class, "anything").admits(ALICE)).isFalse();
      assertThat(context.getBean(Listener.class).denied).isEmpty();
    }
  }
}
