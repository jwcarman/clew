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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.aopalliance.intercept.MethodInvocation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.engine.access.GatedCall;
import org.jwcarman.clew.engine.access.HandlerGate;
import org.jwcarman.clew.engine.handler.HandlerMethod;
import org.springframework.aop.support.AopUtils;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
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
import org.springframework.security.authorization.AuthorizationManagerFactory;
import org.springframework.security.authorization.DefaultAuthorizationManagerFactory;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AnnotationTemplateExpressionDefaults;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.parameters.P;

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

  /** Counts each evaluation of an argument-dependent expression. */
  public static class Counter {
    private final AtomicInteger evaluations = new AtomicInteger();

    public boolean owns(String owner) {
      evaluations.incrementAndGet();
      return "alice".equals(owner);
    }

    int evaluations() {
      return evaluations.get();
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
  }

  public static class BeanHandlers {
    @PreAuthorize("hasPermission('doc', 'read')")
    public String readable() {
      return "readable";
    }

    @PreAuthorize("hasRole('ADMIN')")
    public String admin() {
      return "admin";
    }

    @PreAuthorize("#who == authentication.name")
    public String aliased(@P("who") String owner) {
      return "owned by " + owner;
    }
  }

  public static class SecuredOnlyProxyHandlers {
    @Secured("ROLE_USER")
    public String secured() {
      return "secured";
    }

    @PostAuthorize("returnObject == 'post'")
    public String post() {
      return "post";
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
  @EnableMethodSecurity(prePostEnabled = false, securedEnabled = true)
  static class SecuredOnly {}

  @PreAuthorize("hasRole('ADMIN')")
  public static class AdminHandlers {
    public String anything() {
      return "anything";
    }
  }

  public static class CountedHandlers {
    @PreAuthorize("@counter.owns(#owner)")
    public String owned(String owner) {
      return "owned by " + owner;
    }

    @PreAuthorize("hasRole('ADMIN')")
    public String admin() {
      return "admin";
    }
  }

  public static class PostAuthorizeHandlers {
    @PostAuthorize("returnObject == 'post'")
    public String post() {
      return "post";
    }
  }

  public static class PreFilterHandlers {
    @PreFilter("filterObject != 'x'")
    public String pre(List<String> values) {
      return String.join(",", values);
    }
  }

  @PostFilter("filterObject != 'x'")
  public static class PostFilterHandlers {
    public List<String> post() {
      return List.of("a");
    }
  }

  @Configuration
  static class Beans {
    @Bean
    Policy policy() {
      return new Policy();
    }

    @Bean
    Counter counter() {
      return new Counter();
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
  @EnableMethodSecurity
  static class MethodSecurity {}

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
    void unannotated_handler_gets_the_open_gate() {
      ApplicationContext context = context(Handlers.class);

      assertThat(gate(context, Handlers.class, "open")).isSameAs(HandlerGate.OPEN);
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
      assertThatThrownBy(() -> gate.invoke(wrongOwner, proceed(ran, "never")))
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
    void a_task_run_is_not_checked_again() {
      ApplicationContext context = context(Handlers.class);
      HandlerGate gate = gate(context, Handlers.class, "owned");
      GatedCall run =
          new GatedCall(
              method(Handlers.class, "owned"),
              context.getBean(Handlers.class),
              new Object[] {"bob"},
              ALICE,
              true);

      assertThat(gate.invoke(run, () -> "ran")).isEqualTo("ran");
    }

    @Test
    void invoke_of_an_argument_free_gate_leaves_the_decision_to_permits() {
      ApplicationContext context = context(Handlers.class);
      HandlerGate gate = gate(context, Handlers.class, "admin");

      assertThat(gate.invoke(call(context, Handlers.class, "admin"), () -> "ran")).isEqualTo("ran");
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

      signIn("alice", "ADMIN");
      assertThat(gate.permits(ALICE)).isTrue();

      signIn("alice", "ROLE_ADMIN");
      assertThat(gate.permits(ALICE)).isFalse();
    }

    @Test
    void a_parameter_named_by_p_is_an_argument() {
      ApplicationContext context = context(BeanHandlers.class);
      HandlerGate gate = gate(context, BeanHandlers.class, "aliased");
      signIn("alice");

      assertThat(gate.argumentDependent()).isTrue();
      GatedCall wrongOwner = call(context, BeanHandlers.class, "aliased", "bob");
      Supplier<Object> body = () -> "never";
      assertThatThrownBy(() -> gate.invoke(wrongOwner, body))
          .isInstanceOf(AuthorizationDeniedException.class);
    }
  }

  @Nested
  class Proxies {

    @Test
    void proxied_handler_is_checked_once() {
      ApplicationContext context =
          context(MethodSecurity.class, Beans.class, CountedHandlers.class);
      CountedHandlers bean = context.getBean(CountedHandlers.class);
      Counter counter = context.getBean(Counter.class);
      HandlerGate gate = gate(context, CountedHandlers.class, "owned");
      signIn("alice");

      assertThat(AopUtils.isAopProxy(bean)).isTrue();
      assertThat(gate.permits(ALICE)).isTrue();
      GatedCall call = call(context, CountedHandlers.class, "owned", "alice");
      assertThat(gate.invoke(call, () -> bean.owned("alice"))).isEqualTo("owned by alice");
      assertThat(counter.evaluations()).isEqualTo(1);

      GatedCall wrongOwner = call(context, CountedHandlers.class, "owned", "bob");
      Supplier<Object> body = () -> bean.owned("bob");
      assertThatThrownBy(() -> gate.invoke(wrongOwner, body))
          .isInstanceOf(AccessDeniedException.class);
      assertThat(counter.evaluations()).isEqualTo(2);
    }

    @Test
    void an_unproxied_handler_is_also_checked_once() {
      ApplicationContext context = context(Beans.class, CountedHandlers.class);
      CountedHandlers bean = context.getBean(CountedHandlers.class);
      Counter counter = context.getBean(Counter.class);
      HandlerGate gate = gate(context, CountedHandlers.class, "owned");
      signIn("alice");

      assertThat(AopUtils.isAopProxy(bean)).isFalse();
      assertThat(gate.permits(ALICE)).isTrue();
      GatedCall call = call(context, CountedHandlers.class, "owned", "alice");
      assertThat(gate.invoke(call, () -> bean.owned("alice"))).isEqualTo("owned by alice");
      assertThat(counter.evaluations()).isEqualTo(1);
    }

    @Test
    void a_proxied_argument_free_handler_is_still_refused_by_permits() {
      ApplicationContext context =
          context(MethodSecurity.class, Beans.class, CountedHandlers.class);
      HandlerGate gate = gate(context, CountedHandlers.class, "admin");
      signIn("bob", "ROLE_USER");

      assertThat(gate.permits(ALICE)).isFalse();
    }

    @Test
    void unsupported_annotation_without_proxy_fails_startup() {
      ApplicationContext context =
          context(PostAuthorizeHandlers.class, PreFilterHandlers.class, PostFilterHandlers.class);

      assertThatThrownBy(() -> gate(context, PostAuthorizeHandlers.class, "post"))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(PostAuthorizeHandlers.class.getName() + ".post")
          .hasMessageContaining("@PostAuthorize")
          .hasMessageContaining("@EnableMethodSecurity");
      assertThatThrownBy(() -> gate(context, PreFilterHandlers.class, "pre"))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("@PreFilter");
      assertThatThrownBy(() -> gate(context, PostFilterHandlers.class, "post"))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("@PostFilter");
    }

    @Test
    void a_proxy_whose_advisors_do_not_cover_the_method_does_not_count() {
      ApplicationContext context = context(SecuredOnly.class, SecuredOnlyProxyHandlers.class);

      assertThat(AopUtils.isAopProxy(context.getBean(SecuredOnlyProxyHandlers.class))).isTrue();
      assertThatThrownBy(() -> gate(context, SecuredOnlyProxyHandlers.class, "post"))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("@PostAuthorize");
    }

    @Test
    void unsupported_annotation_with_proxy_is_allowed() {
      ApplicationContext context = context(MethodSecurity.class, PostAuthorizeHandlers.class);
      PostAuthorizeHandlers bean = context.getBean(PostAuthorizeHandlers.class);
      HandlerGate gate = gate(context, PostAuthorizeHandlers.class, "post");
      signIn("alice");

      assertThat(gate.permits(ALICE)).isTrue();
      assertThat(gate.invoke(call(context, PostAuthorizeHandlers.class, "post"), bean::post))
          .isEqualTo("post");
    }
  }
}
