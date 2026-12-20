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
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.observation.ObservationRegistry;
import jakarta.annotation.security.DenyAll;
import jakarta.annotation.security.PermitAll;
import jakarta.annotation.security.RolesAllowed;
import java.lang.annotation.Annotation;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.engine.handler.HandlerMethod;
import org.slf4j.LoggerFactory;
import org.springframework.aop.Advisor;
import org.springframework.aop.Pointcut;
import org.springframework.aop.framework.AopProxyUtils;
import org.springframework.aop.framework.autoproxy.DefaultAdvisorAutoProxyCreator;
import org.springframework.aop.support.AopUtils;
import org.springframework.aop.support.DefaultPointcutAdvisor;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.aop.AopAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Role;
import org.springframework.core.PriorityOrdered;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.annotation.Secured;
import org.springframework.security.access.prepost.PostAuthorize;
import org.springframework.security.access.prepost.PostFilter;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.access.prepost.PreFilter;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.method.AuthorizationManagerBeforeMethodInterceptor;
import org.springframework.security.authorization.method.HandleAuthorizationDenied;
import org.springframework.security.authorization.method.NullReturningMethodAuthorizationDeniedHandler;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.annotation.AnnotationTemplateExpressionDefaults;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.util.ReflectionUtils;

/**
 * The startup check that a Spring Security method-security proxy applies each annotation on a
 * handler. Every case builds a real context and, where the check passes, calls through the bean as
 * a refused caller to show the proxy enforces what the check counts as covered; where it fails, the
 * same call shows the annotation would have gone unchecked.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class AdvisorCoverageTest {

  private static final String LABEL = "Tool method";

  /** Spring's warning that a bean was created too early to be proxied. */
  private static final String BPP_CHECKER =
      "org.springframework.context.support.PostProcessorRegistrationDelegate$BeanPostProcessorChecker";

  private static final String PRE_POST_FIX =
      "@EnableMethodSecurity (prePostEnabled must stay true)";

  private static final String SECURED_FIX = "@EnableMethodSecurity(securedEnabled = true)";

  private static final String JSR_250_FIX = "@EnableMethodSecurity(jsr250Enabled = true)";

  private final AdvisorCoverage coverage = new AdvisorCoverage();

  private final List<AnnotationConfigApplicationContext> contexts = new ArrayList<>();

  @AfterEach
  void tearDown() {
    contexts.forEach(AnnotationConfigApplicationContext::close);
    SecurityContextHolder.clearContext();
  }

  // ---------------------------------------------------------------- handlers

  /** What every handler implements, so a JDK proxy can be called too. */
  public interface Api {
    List<String> handle(List<String> items);
  }

  public static class PreAuthorizeOnMethod implements Api {
    @Override
    @PreAuthorize("hasRole('ADMIN')")
    public List<String> handle(List<String> items) {
      return new ArrayList<>(items);
    }
  }

  public static class PostAuthorizeOnMethod implements Api {
    @Override
    @PostAuthorize("hasRole('ADMIN')")
    public List<String> handle(List<String> items) {
      return new ArrayList<>(items);
    }
  }

  public static class PreFilterOnMethod implements Api {
    @Override
    @PreFilter("filterObject == 'keep'")
    public List<String> handle(List<String> items) {
      return new ArrayList<>(items);
    }
  }

  public static class PostFilterOnMethod implements Api {
    @Override
    @PostFilter("filterObject == 'keep'")
    public List<String> handle(List<String> items) {
      return new ArrayList<>(items);
    }
  }

  public static class SecuredOnMethod implements Api {
    @Override
    @Secured("ROLE_ADMIN")
    public List<String> handle(List<String> items) {
      return new ArrayList<>(items);
    }
  }

  public static class RolesAllowedOnMethod implements Api {
    @Override
    @RolesAllowed("ADMIN")
    public List<String> handle(List<String> items) {
      return new ArrayList<>(items);
    }
  }

  public static class PermitAllOnMethod implements Api {
    @Override
    @PermitAll
    public List<String> handle(List<String> items) {
      return new ArrayList<>(items);
    }
  }

  public static class DenyAllOnMethod implements Api {
    @Override
    @DenyAll
    public List<String> handle(List<String> items) {
      return new ArrayList<>(items);
    }
  }

  public static class Unannotated implements Api {
    @Override
    public List<String> handle(List<String> items) {
      return new ArrayList<>(items);
    }
  }

  /** Three families on one handler. */
  public static class ThreeFamilies implements Api {
    @Override
    @PreAuthorize("hasRole('ADMIN')")
    @Secured("ROLE_ADMIN")
    @RolesAllowed("ADMIN")
    public List<String> handle(List<String> items) {
      return new ArrayList<>(items);
    }
  }

  /** 7a's failure case: a secured-only proxy matches the method, but not its owner check. */
  public static class SecuredAndOwned {
    @Secured("ROLE_USER")
    @PreAuthorize("#owner == authentication.name")
    public String handle(String owner) {
      return "owned by " + owner;
    }
  }

  /** A covered check whose denial the proxy answers with null. */
  public static class GracefulPreAuthorize implements Api {
    @Override
    @PreAuthorize("hasRole('ADMIN')")
    @HandleAuthorizationDenied(handlerClass = NullReturningMethodAuthorizationDeniedHandler.class)
    public List<String> handle(List<String> items) {
      return new ArrayList<>(items);
    }
  }

  /** An uncovered check beside a denial handler. */
  public static class GracefulSecured implements Api {
    @Override
    @Secured("ROLE_ADMIN")
    @HandleAuthorizationDenied(handlerClass = NullReturningMethodAuthorizationDeniedHandler.class)
    public List<String> handle(List<String> items) {
      return new ArrayList<>(items);
    }
  }

  // ---------------------------------------------------------------- placements

  /** Declares the guard of {@link InterfaceMethod}. */
  public interface ArchiveApi extends Api {
    @Override
    @PreAuthorize("hasRole('ADMIN')")
    List<String> handle(List<String> items);
  }

  public static class InterfaceMethod implements ArchiveApi {
    @Override
    public List<String> handle(List<String> items) {
      return new ArrayList<>(items);
    }
  }

  /** Declares the guard of {@link SuperInterfaceMethod}, two interfaces up. */
  public interface LedgerApi extends Api {
    @Override
    @PreAuthorize("hasRole('ADMIN')")
    List<String> handle(List<String> items);
  }

  public interface AuditedLedgerApi extends LedgerApi {}

  public static class SuperInterfaceMethod implements AuditedLedgerApi {
    @Override
    public List<String> handle(List<String> items) {
      return new ArrayList<>(items);
    }
  }

  /** Declares the guard of {@link ThroughAbstractBase}, on an interface no class names. */
  public interface VaultApi extends Api {
    @Override
    @PreAuthorize("hasRole('ADMIN')")
    List<String> handle(List<String> items);
  }

  public interface AuditedVaultApi extends VaultApi {}

  public abstract static class VaultBase implements AuditedVaultApi {}

  public static class ThroughAbstractBase extends VaultBase {
    @Override
    public List<String> handle(List<String> items) {
      return new ArrayList<>(items);
    }
  }

  /** Declares the guard of {@link OverriddenSuperclassMethod}. */
  public abstract static class CacheBase implements Api {
    @Override
    @Secured("ROLE_ADMIN")
    public abstract List<String> handle(List<String> items);
  }

  public static class OverriddenSuperclassMethod extends CacheBase {
    @Override
    public List<String> handle(List<String> items) {
      return new ArrayList<>(items);
    }
  }

  @RolesAllowed("ADMIN")
  public static class ClassLevel implements Api {
    @Override
    public List<String> handle(List<String> items) {
      return new ArrayList<>(items);
    }
  }

  @RolesAllowed("ADMIN")
  public abstract static class AdminsOnly implements Api {}

  public static class SuperclassClassLevel extends AdminsOnly {
    @Override
    public List<String> handle(List<String> items) {
      return new ArrayList<>(items);
    }
  }

  @Retention(RetentionPolicy.RUNTIME)
  @Target(ElementType.METHOD)
  @PreAuthorize("hasRole('ADMIN')")
  public @interface AdminOnly {}

  public static class MetaAnnotation implements Api {
    @Override
    @AdminOnly
    public List<String> handle(List<String> items) {
      return new ArrayList<>(items);
    }
  }

  @Retention(RetentionPolicy.RUNTIME)
  @Target(ElementType.METHOD)
  @PreAuthorize("hasRole('{role}')")
  public @interface HasRole {
    String role();
  }

  public static class TemplateMetaAnnotation implements Api {
    @Override
    @HasRole(role = "ADMIN")
    public List<String> handle(List<String> items) {
      return new ArrayList<>(items);
    }
  }

  @PreAuthorize("hasRole('ADMIN')")
  public interface GuardedTypeApi extends Api {}

  public static class InterfaceType implements GuardedTypeApi {
    @Override
    public List<String> handle(List<String> items) {
      return new ArrayList<>(items);
    }
  }

  // ---------------------------------------------------------------- annotations

  enum Family {
    PRE_POST,
    SECURED,
    JSR_250
  }

  /** Each annotation the check knows, with a handler carrying it on its method. */
  enum Guard {
    PRE_AUTHORIZE(PreAuthorize.class, Family.PRE_POST, PreAuthorizeOnMethod.class),
    POST_AUTHORIZE(PostAuthorize.class, Family.PRE_POST, PostAuthorizeOnMethod.class),
    PRE_FILTER(PreFilter.class, Family.PRE_POST, PreFilterOnMethod.class),
    POST_FILTER(PostFilter.class, Family.PRE_POST, PostFilterOnMethod.class),
    SECURED(Secured.class, Family.SECURED, SecuredOnMethod.class),
    ROLES_ALLOWED(RolesAllowed.class, Family.JSR_250, RolesAllowedOnMethod.class),
    PERMIT_ALL(PermitAll.class, Family.JSR_250, PermitAllOnMethod.class),
    DENY_ALL(DenyAll.class, Family.JSR_250, DenyAllOnMethod.class);

    final Class<? extends Annotation> type;

    final Family family;

    final Class<? extends Api> handler;

    Guard(Class<? extends Annotation> type, Family family, Class<? extends Api> handler) {
      this.type = type;
      this.family = family;
      this.handler = handler;
    }

    /** Whether a refused caller is turned away, so the proxy's enforcement shows. */
    boolean refuses() {
      return this != PERMIT_ALL;
    }

    /** The fix the message names when this annotation alone is uncovered. */
    String fix() {
      return switch (family) {
        case PRE_POST -> PRE_POST_FIX;
        case SECURED -> SECURED_FIX;
        case JSR_250 -> JSR_250_FIX;
      };
    }
  }

  // ---------------------------------------------------------------- setups

  @Configuration(proxyBeanMethods = false)
  static class NoMethodSecurity {}

  /** Class proxies, which clew's scanner requires, with Spring's default flags. */
  @Configuration(proxyBeanMethods = false)
  @EnableMethodSecurity(proxyTargetClass = true)
  static class DefaultFlags {}

  @Configuration(proxyBeanMethods = false)
  @EnableMethodSecurity(prePostEnabled = false, securedEnabled = true, proxyTargetClass = true)
  static class SecuredOnly {}

  @Configuration(proxyBeanMethods = false)
  @EnableMethodSecurity(prePostEnabled = false, jsr250Enabled = true, proxyTargetClass = true)
  static class Jsr250Only {}

  @Configuration(proxyBeanMethods = false)
  @EnableMethodSecurity(securedEnabled = true, jsr250Enabled = true, proxyTargetClass = true)
  static class EveryFlag {}

  /** Every flag, with interface proxies wherever the bean has an interface. */
  @Configuration(proxyBeanMethods = false)
  @EnableMethodSecurity(securedEnabled = true, jsr250Enabled = true)
  static class EveryFlagJdk {}

  /** Every flag, and the template defaults a template meta-annotation needs. */
  @Configuration(proxyBeanMethods = false)
  @EnableMethodSecurity(securedEnabled = true, jsr250Enabled = true, proxyTargetClass = true)
  static class EveryFlagWithTemplates {
    @Bean
    static AnnotationTemplateExpressionDefaults templateDefaults() {
      return new AnnotationTemplateExpressionDefaults();
    }
  }

  @Configuration(proxyBeanMethods = false)
  @EnableMethodSecurity(proxyTargetClass = true)
  static class Observed {
    @Bean
    ObservationRegistry observationRegistry() {
      return ObservationRegistry.create();
    }
  }

  /** Spring's reference guide: pre/post off, and its own {@code @PreAuthorize} advisor. */
  @Configuration(proxyBeanMethods = false)
  @EnableMethodSecurity(prePostEnabled = false, proxyTargetClass = true)
  static class CustomPreAuthorize {
    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    static Advisor preAuthorize() {
      return AuthorizationManagerBeforeMethodInterceptor.preAuthorize();
    }
  }

  /** A proxy creator for every advisor, and a plain advisor that matches every method. */
  @Configuration(proxyBeanMethods = false)
  static class PlainCatchAll {
    @Bean
    static DefaultAdvisorAutoProxyCreator proxyCreator() {
      DefaultAdvisorAutoProxyCreator creator = new DefaultAdvisorAutoProxyCreator();
      creator.setProxyTargetClass(true);
      return creator;
    }

    @Bean
    static DefaultPointcutAdvisor everything() {
      return new DefaultPointcutAdvisor(
          Pointcut.TRUE, (MethodInterceptor) MethodInvocation::proceed);
    }
  }

  /** A proxy creator for every advisor, and an authorization advisor that matches every method. */
  @Configuration(proxyBeanMethods = false)
  static class AuthorizationCatchAll {
    @Bean
    static DefaultAdvisorAutoProxyCreator proxyCreator() {
      DefaultAdvisorAutoProxyCreator creator = new DefaultAdvisorAutoProxyCreator();
      creator.setProxyTargetClass(true);
      return creator;
    }

    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    static AuthorizationManagerBeforeMethodInterceptor catchAll() {
      AuthorizationManager<MethodInvocation> grants = (_, _) -> new AuthorizationDecision(true);
      return new AuthorizationManagerBeforeMethodInterceptor(Pointcut.TRUE, grants);
    }
  }

  /** Spring's default flags, and the denial handler a graceful handler names. */
  @Configuration(proxyBeanMethods = false)
  @EnableMethodSecurity(proxyTargetClass = true)
  static class DefaultFlagsWithDenialHandler {
    @Bean
    NullReturningMethodAuthorizationDeniedHandler nullReturning() {
      return new NullReturningMethodAuthorizationDeniedHandler();
    }
  }

  /** Secured on, with a plain advisor beside Spring's. */
  @Configuration(proxyBeanMethods = false)
  @EnableMethodSecurity(securedEnabled = true)
  static class SecuredWithForeignAdvisor {
    @Bean
    static DefaultPointcutAdvisor everything() {
      return new DefaultPointcutAdvisor(
          Pointcut.TRUE, (MethodInterceptor) MethodInvocation::proceed);
    }
  }

  /** Creates the handler while it is itself registered, before the auto-proxy creator. */
  @Configuration(proxyBeanMethods = false)
  @EnableMethodSecurity(proxyTargetClass = true)
  static class EarlyHandler {
    @Bean
    static EarlyProcessor early(PreAuthorizeOnMethod handler) {
      return new EarlyProcessor(handler);
    }
  }

  /**
   * Priority-ordered, and declared as such, so it and its dependency are created before the ordered
   * auto-proxy creator is registered.
   */
  record EarlyProcessor(Object handler) implements BeanPostProcessor, PriorityOrdered {
    @Override
    public int getOrder() {
      return 0;
    }
  }

  // ---------------------------------------------------------------- helpers

  /** Returns the {@code handler} bean of a context of {@code configs} and the handler type. */
  private Object bean(Class<?> handlerType, Class<?>... configs) {
    AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
    contexts.add(context);
    context.register(configs);
    context.registerBean("handler", handlerType);
    context.refresh();
    return context.getBean("handler");
  }

  private static Method handle(Class<?> userClass) {
    return Arrays.stream(userClass.getMethods())
        .filter(m -> m.getName().equals("handle"))
        .findFirst()
        .orElseThrow();
  }

  private static String describe(Object bean) {
    Class<?> userClass = AopProxyUtils.ultimateTargetClass(bean);
    return HandlerMethod.describe(LABEL, handle(userClass), userClass);
  }

  /** Runs the check on {@code bean}'s {@code handle} method, for {@code types}. */
  private void require(Object bean, Class<?>... types) {
    Class<?> userClass = AopProxyUtils.ultimateTargetClass(bean);
    Set<String> names = Arrays.stream(types).map(Class::getName).collect(Collectors.toSet());
    coverage.require(describe(bean), handle(userClass), userClass, bean, names);
  }

  /** The message the check fails with, with the handler's class named as {@code Handler}. */
  private String failure(Object bean, Class<?>... types) {
    String handler = AopProxyUtils.ultimateTargetClass(bean).getName();
    IllegalStateException failure =
        catchThrowableOfType(IllegalStateException.class, () -> require(bean, types));
    assertThat(failure).as("the check's failure").isNotNull();
    return failure.getMessage().replace(handler, "Handler");
  }

  private static void signIn(String name, String... authorities) {
    SecurityContextHolder.getContext()
        .setAuthentication(
            UsernamePasswordAuthenticationToken.authenticated(
                name, null, AuthorityUtils.createAuthorityList(authorities)));
  }

  /**
   * Whether the proxy turns a refused caller away: every guarded handler demands {@code ADMIN} or
   * filters out {@code "drop"}, and the caller is only a {@code USER}.
   */
  private static boolean enforced(Object bean) {
    signIn("alice", "ROLE_USER");
    try {
      List<String> out = ((Api) bean).handle(new ArrayList<>(List.of("keep", "drop")));
      return !out.contains("drop");
    } catch (AccessDeniedException denied) {
      return true;
    } finally {
      SecurityContextHolder.clearContext();
    }
  }

  private void assertCovered(Guard guard, Class<?> config) {
    Object bean = bean(guard.handler, config);

    assertThatNoException().isThrownBy(() -> require(bean, guard.type));
    if (guard.refuses()) {
      assertThat(enforced(bean)).as("the proxy enforces %s", guard).isTrue();
    }
  }

  private void assertUncovered(Guard guard, Class<?> config) {
    Object bean = bean(guard.handler, config);

    assertThatThrownBy(() -> require(bean, guard.type))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining(describe(bean))
        .hasMessageContaining("carries @" + guard.type.getSimpleName() + ",")
        .hasMessageContaining("Annotate a @Configuration class with " + guard.fix() + ",");
    assertThat(enforced(bean)).as("nothing enforces %s", guard).isFalse();
  }

  // ---------------------------------------------------------------- tests

  @Nested
  class Without_method_security {

    @ParameterizedTest
    @EnumSource(Guard.class)
    void each_annotation_fails_startup_naming_the_handler_the_annotation_and_the_fix(Guard guard) {
      Object bean = bean(guard.handler, NoMethodSecurity.class);

      assertThatThrownBy(() -> require(bean, guard.type))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(describe(bean))
          .hasMessageContaining("carries @" + guard.type.getSimpleName() + ",")
          .hasMessageContaining("Annotate a @Configuration class with " + guard.fix() + ",");
    }

    @Test
    void an_unannotated_handler_needs_no_proxy() {
      Object bean = bean(Unannotated.class, NoMethodSecurity.class);

      assertThatNoException().isThrownBy(() -> require(bean));
    }

    @Test
    void a_plain_advisor_matching_everything_does_not_count() {
      Object bean = bean(PreAuthorizeOnMethod.class, PlainCatchAll.class);

      assertThat(AopUtils.isAopProxy(bean)).isTrue();
      assertThatThrownBy(() -> require(bean, PreAuthorize.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("carries @PreAuthorize,");
    }

    @Test
    void an_authorization_advisor_matching_everything_does_not_count() {
      Object bean = bean(PreAuthorizeOnMethod.class, AuthorizationCatchAll.class);

      assertThat(AopUtils.isAopProxy(bean)).isTrue();
      assertThatThrownBy(() -> require(bean, PreAuthorize.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("carries @PreAuthorize,");
    }

    @Test
    void the_message_lists_every_uncovered_annotation_and_one_fix() {
      Object bean = bean(ThreeFamilies.class, NoMethodSecurity.class);

      assertThatThrownBy(() -> require(bean, RolesAllowed.class, Secured.class, PreAuthorize.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage(
              describe(bean)
                  + " carries @PreAuthorize, @Secured and @RolesAllowed, which no Spring Security"
                  + " method-security proxy applies to it, so the check would be skipped. Annotate"
                  + " a @Configuration class with @EnableMethodSecurity(securedEnabled = true,"
                  + " jsr250Enabled = true) (prePostEnabled must stay true), in its default proxy"
                  + " mode (not AdviceMode.ASPECTJ).");
    }

    @Test
    void every_probe_carries_the_annotation_it_is_named_for() {
      assertThat(AdvisorCoverage.PROBES).hasSize(Guard.values().length);
      AdvisorCoverage.PROBES.forEach((type, name) -> {
        Method probe = ReflectionUtils.findMethod(MethodSecurityProbes.class, name);
        assertThat(probe).as(name).isNotNull();
        assertThat(probe.getDeclaredAnnotations())
            .as(name)
            .singleElement()
            .satisfies(
                annotation -> assertThat(annotation.annotationType().getName()).isEqualTo(type));
      });
      assertThat(ReflectionUtils.findMethod(MethodSecurityProbes.class, "none").getAnnotations())
          .isEmpty();
      assertThat(MethodSecurityProbes.class.getAnnotations()).isEmpty();
      assertThat(MethodSecurityProbes.NAME).isEqualTo(MethodSecurityProbes.class.getName());
    }
  }

  @Nested
  class With_default_enable_method_security {

    @ParameterizedTest
    @EnumSource(
        value = Guard.class,
        names = {"PRE_AUTHORIZE", "POST_AUTHORIZE", "PRE_FILTER", "POST_FILTER"})
    void pre_and_post_annotations_are_covered(Guard guard) {
      assertCovered(guard, DefaultFlags.class);
    }

    @Test
    void secured_fails_naming_secured_enabled() {
      assertUncovered(Guard.SECURED, DefaultFlags.class);
    }

    @ParameterizedTest
    @EnumSource(
        value = Guard.class,
        names = {"ROLES_ALLOWED", "PERMIT_ALL", "DENY_ALL"})
    void jsr_250_fails_naming_jsr250_enabled(Guard guard) {
      Object bean = bean(guard.handler, DefaultFlags.class);

      assertThatThrownBy(() -> require(bean, guard.type))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("carries @" + guard.type.getSimpleName() + ",")
          .hasMessageContaining("Annotate a @Configuration class with " + JSR_250_FIX + ",");
      if (guard.refuses()) {
        assertThat(enforced(bean)).isFalse();
      }
    }
  }

  @Nested
  class With_secured_only {

    @Test
    void secured_is_covered() {
      assertCovered(Guard.SECURED, SecuredOnly.class);
    }

    @Test
    void an_owner_pre_authorize_beside_secured_fails_naming_pre_authorize() {
      Object bean = bean(SecuredAndOwned.class, SecuredOnly.class);

      assertThat(AopUtils.isAopProxy(bean)).isTrue();
      assertThatThrownBy(() -> require(bean, Secured.class, PreAuthorize.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("carries @PreAuthorize,")
          .hasMessageContaining(PRE_POST_FIX)
          .hasMessageNotContaining("@Secured");
      signIn("alice", "ROLE_USER");
      assertThat(((SecuredAndOwned) bean).handle("bob"))
          .as("the proxy applies @Secured, and nothing checks the owner")
          .isEqualTo("owned by bob");
    }
  }

  @Nested
  class With_jsr_250_only {

    @ParameterizedTest
    @EnumSource(
        value = Guard.class,
        names = {"ROLES_ALLOWED", "PERMIT_ALL", "DENY_ALL"})
    void jsr_250_annotations_are_covered(Guard guard) {
      assertCovered(guard, Jsr250Only.class);
    }

    @Test
    void pre_authorize_fails() {
      assertUncovered(Guard.PRE_AUTHORIZE, Jsr250Only.class);
    }
  }

  @Nested
  class With_every_flag {

    @ParameterizedTest
    @EnumSource(Guard.class)
    void every_annotation_is_covered(Guard guard) {
      assertCovered(guard, EveryFlag.class);
    }
  }

  @Nested
  class With_method_observations {

    @Test
    void an_observation_registry_bean_changes_nothing() {
      assertCovered(Guard.PRE_AUTHORIZE, Observed.class);

      String observed = failure(bean(SecuredOnMethod.class, Observed.class), Secured.class);
      String plain = failure(bean(SecuredOnMethod.class, DefaultFlags.class), Secured.class);

      assertThat(observed).isEqualTo(plain);
    }
  }

  @Nested
  class Custom_advisors {

    @Test
    void a_custom_pre_authorize_advisor_bean_counts() {
      assertCovered(Guard.PRE_AUTHORIZE, CustomPreAuthorize.class);
    }
  }

  @Nested
  class Placements {

    /** The placements of the native smoke app's declared guards, and a template. */
    enum Placement {
      INTERFACE_METHOD(InterfaceMethod.class, PreAuthorize.class),
      SUPER_INTERFACE_METHOD(SuperInterfaceMethod.class, PreAuthorize.class),
      INTERFACE_THROUGH_ABSTRACT_BASE(ThroughAbstractBase.class, PreAuthorize.class),
      OVERRIDDEN_SUPERCLASS_METHOD(OverriddenSuperclassMethod.class, Secured.class),
      CLASS_LEVEL(ClassLevel.class, RolesAllowed.class),
      SUPERCLASS_CLASS_LEVEL(SuperclassClassLevel.class, RolesAllowed.class),
      META_ANNOTATION(MetaAnnotation.class, PreAuthorize.class),
      TEMPLATE_META_ANNOTATION(TemplateMetaAnnotation.class, PreAuthorize.class);

      final Class<? extends Api> handler;

      final Class<? extends Annotation> type;

      Placement(Class<? extends Api> handler, Class<? extends Annotation> type) {
        this.handler = handler;
        this.type = type;
      }
    }

    @ParameterizedTest
    @EnumSource(Placement.class)
    void every_declared_placement_is_covered_and_enforced_by_the_proxy(Placement placement) {
      Object bean = bean(placement.handler, EveryFlagWithTemplates.class);

      assertThat(AopUtils.isCglibProxy(bean)).isTrue();
      assertThatNoException().isThrownBy(() -> require(bean, placement.type));
      signIn("alice", "ROLE_USER");
      Api api = (Api) bean;
      List<String> items = List.of("keep");
      assertThatThrownBy(() -> api.handle(items)).isInstanceOf(AccessDeniedException.class);
    }

    @ParameterizedTest
    @ValueSource(
        classes = {
          PreAuthorizeOnMethod.class,
          ClassLevel.class,
          InterfaceMethod.class,
          InterfaceType.class
        })
    void the_rule_holds_for_jdk_proxies(Class<?> handler) {
      Object bean = bean(handler, EveryFlagJdk.class);
      Class<?> type = handler == ClassLevel.class ? RolesAllowed.class : PreAuthorize.class;

      assertThat(AopUtils.isJdkDynamicProxy(bean)).isTrue();
      assertThatNoException().isThrownBy(() -> require(bean, type));
      assertThat(enforced(bean)).isTrue();
    }
  }

  @Nested
  class With_boot_aop_auto_configuration {

    @Test
    void the_rule_holds_under_boot_aop_auto_configuration() {
      Object bean =
          bean(ThreeFamilies.class, AopAutoConfiguration.class, SecuredWithForeignAdvisor.class);

      assertThat(AopUtils.isCglibProxy(bean)).isTrue();
      assertThatNoException().isThrownBy(() -> require(bean, PreAuthorize.class, Secured.class));
      assertThatThrownBy(() -> require(bean, PreAuthorize.class, Secured.class, RolesAllowed.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("carries @RolesAllowed,")
          .hasMessageContaining(JSR_250_FIX);
      assertThat(enforced(bean)).isTrue();
    }
  }

  @Nested
  class Spike_gaps {

    @Test
    void permit_all_and_deny_all_are_covered_with_jsr250() {
      assertCovered(Guard.PERMIT_ALL, Jsr250Only.class);
      assertCovered(Guard.DENY_ALL, Jsr250Only.class);
    }

    @Test
    void handle_authorization_denied_does_not_affect_coverage() {
      Object graceful = bean(GracefulPreAuthorize.class, DefaultFlagsWithDenialHandler.class);

      assertThatNoException().isThrownBy(() -> require(graceful, PreAuthorize.class));
      signIn("alice", "ROLE_USER");
      assertThat(((Api) graceful).handle(List.of("keep")))
          .as("the proxy's graceful denial")
          .isNull();

      String withHandler =
          failure(bean(GracefulSecured.class, DefaultFlagsWithDenialHandler.class), Secured.class);
      String without = failure(bean(SecuredOnMethod.class, DefaultFlags.class), Secured.class);
      assertThat(withHandler).isEqualTo(without);
    }
  }

  @Nested
  class Unprobed_types {

    @Test
    void a_type_with_no_probe_counts_as_uncovered() {
      Object bean = bean(PreAuthorizeOnMethod.class, EveryFlag.class);
      Class<?> userClass = AopProxyUtils.ultimateTargetClass(bean);
      Method method = handle(userClass);
      Set<String> types = Set.of(PreAuthorize.class.getName(), "com.example.Audited");

      assertThatThrownBy(() -> coverage.require(describe(bean), method, userClass, bean, types))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(describe(bean) + " carries @Audited,")
          .hasMessageNotContaining("@PreAuthorize");
    }
  }

  @Nested
  class Not_proxied {

    @Test
    void a_handler_bean_created_before_the_proxy_creator_fails_startup() {
      Logger checker = (Logger) LoggerFactory.getLogger(BPP_CHECKER);
      ListAppender<ILoggingEvent> logs = new ListAppender<>();
      boolean additive = checker.isAdditive();
      checker.setAdditive(false);
      logs.start();
      checker.addAppender(logs);
      Object bean;
      try {
        bean = bean(PreAuthorizeOnMethod.class, EarlyHandler.class);
      } finally {
        checker.detachAppender(logs);
        checker.setAdditive(additive);
        logs.stop();
      }

      assertThat(logs.list)
          .singleElement()
          .satisfies(event ->
              assertThat(event.getFormattedMessage()).contains("not eligible for auto-proxying"));
      assertThat(AopUtils.isAopProxy(bean)).isFalse();
      assertThatThrownBy(() -> require(bean, PreAuthorize.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(describe(bean))
          .hasMessageContaining("carries @PreAuthorize,");
    }
  }
}
