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

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.aopalliance.intercept.MethodInvocation;
import org.jwcarman.clew.api.ClewTask;
import org.jwcarman.clew.engine.access.HandlerAccess;
import org.jwcarman.clew.engine.access.HandlerGate;
import org.jwcarman.clew.engine.handler.HandlerMethod;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationContext;
import org.springframework.core.ResolvableType;
import org.springframework.core.annotation.MergedAnnotations;
import org.springframework.core.annotation.MergedAnnotations.SearchStrategy;
import org.springframework.security.access.PermissionEvaluator;
import org.springframework.security.access.annotation.Secured;
import org.springframework.security.access.expression.method.DefaultMethodSecurityExpressionHandler;
import org.springframework.security.access.expression.method.MethodSecurityExpressionHandler;
import org.springframework.security.access.hierarchicalroles.RoleHierarchy;
import org.springframework.security.access.prepost.PostAuthorize;
import org.springframework.security.access.prepost.PostFilter;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.access.prepost.PreFilter;
import org.springframework.security.authorization.AuthoritiesAuthorizationManager;
import org.springframework.security.authorization.AuthorizationEventPublisher;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.AuthorizationManagerFactory;
import org.springframework.security.authorization.DefaultAuthorizationManagerFactory;
import org.springframework.security.authorization.method.AuthorizeReturnObject;
import org.springframework.security.authorization.method.Jsr250AuthorizationManager;
import org.springframework.security.authorization.method.PostAuthorizeAuthorizationManager;
import org.springframework.security.authorization.method.PreAuthorizeAuthorizationManager;
import org.springframework.security.authorization.method.SecuredAuthorizationManager;
import org.springframework.security.config.core.GrantedAuthorityDefaults;
import org.springframework.security.core.annotation.AnnotationTemplateExpressionDefaults;
import org.springframework.security.core.annotation.SecurityAnnotationScanner;
import org.springframework.security.core.annotation.SecurityAnnotationScanners;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.security.util.SimpleMethodInvocation;
import org.springframework.util.ClassUtils;

/**
 * Gives each handler a gate that enforces every Spring method-security annotation on it, with
 * Spring's own authorization managers and expression handler, configured as
 * {@code @EnableMethodSecurity} would be from the application's beans: its {@link
 * MethodSecurityExpressionHandler}, or else a default one with its {@code
 * AuthorizationManagerFactory}, or its {@link RoleHierarchy} and {@code GrantedAuthorityDefaults}
 * role prefix, and its {@link PermissionEvaluator}; its {@link
 * AnnotationTemplateExpressionDefaults}; and the context, for {@code @bean} references.
 *
 * <p>The annotations clew does not apply, {@code @PreFilter}, {@code @PostFilter} and
 * {@code @AuthorizeReturnObject}, fail startup rather than being ignored.
 *
 * <p>Each annotation it finds must also be applied by a Spring Security method-security proxy on
 * the bean, or startup fails ({@link AdvisorCoverage}). clew enforces the annotations too, so the
 * proxy checks the call a second time, to the same outcome.
 *
 * <p>Everything a gate needs is worked out here, once per handler: which annotations apply (found
 * as Spring finds them, on the method, its class, interfaces and meta-annotations), and whether the
 * {@code @PreAuthorize} expression may read the arguments. A handler with no method-security
 * annotation gets a gate that admits everyone, so its lists stay prebuilt, but still runs each call
 * as its caller (see {@link Callers}).
 *
 * <p>A refused call is published through the application's {@link AuthorizationEventPublisher},
 * when it has exactly one.
 */
final class MethodSecurityHandlerAccess implements HandlerAccess {

  /** Probed by name; {@code ClewRuntimeHints} lists it for a native image. */
  static final String GRANTED_AUTHORITY_DEFAULTS =
      "org.springframework.security.config.core.GrantedAuthorityDefaults";

  /** Probed by name; {@code ClewRuntimeHints} lists it for a native image. */
  static final String ROLES_ALLOWED = "jakarta.annotation.security.RolesAllowed";

  /** The JSR-250 annotation that admits everyone, by name: Jakarta Annotations is optional. */
  static final String PERMIT_ALL = "jakarta.annotation.security.PermitAll";

  /** The JSR-250 annotation that refuses everyone, by name: Jakarta Annotations is optional. */
  static final String DENY_ALL = "jakarta.annotation.security.DenyAll";

  /** What a handler method is called when the access checks describe it. */
  private static final String HANDLER = "Handler";

  /** The JSR-250 annotations, by type name: Jakarta Annotations is optional. */
  static final List<String> JSR_250 = List.of(ROLES_ALLOWED, PERMIT_ALL, DENY_ALL);

  private final PreAuthorizeAuthorizationManager preAuthorize;

  private final PostAuthorizeAuthorizationManager postAuthorize;

  private final SecuredAuthorizationManager secured;

  /** Null when Jakarta Annotations is absent, so no handler can carry a JSR-250 annotation. */
  private final AuthorizationManager<MethodInvocation> jsr250;

  private final SecurityAnnotationScanner<PreAuthorize> preAuthorizeScanner;

  private final SecurityAnnotationScanner<PostAuthorize> postAuthorizeScanner;

  private final SecurityAnnotationScanner<PreFilter> preFilterScanner;

  private final SecurityAnnotationScanner<PostFilter> postFilterScanner;

  private final SecurityAnnotationScanner<Secured> securedScanner =
      SecurityAnnotationScanners.requireUnique(Secured.class);

  private final SecurityAnnotationScanner<AuthorizeReturnObject> returnObjectScanner =
      SecurityAnnotationScanners.requireUnique(AuthorizeReturnObject.class);

  private final AdvisorCoverage coverage = new AdvisorCoverage();

  private final Callers callers;

  private final HandlerGate unannotated;

  /**
   * Configures the managers from {@code context}'s beans.
   *
   * @param context the application context: its method-security beans, and its beans for {@code
   *     @bean} references in expressions
   * @param identities rebuilds a caller with no live authentication
   */
  MethodSecurityHandlerAccess(ApplicationContext context, IdentityAuthentications identities) {
    this.callers =
        new Callers(
            context
                .getBeanProvider(SecurityContextHolderStrategy.class)
                .getIfUnique(SecurityContextHolder::getContextHolderStrategy),
            identities,
            context.getBeanProvider(AuthorizationEventPublisher.class).getIfUnique());
    this.unannotated = new CallerGate(callers);
    RoleHierarchy roleHierarchy = context.getBeanProvider(RoleHierarchy.class).getIfUnique();
    String rolePrefix = rolePrefix(context);
    AnnotationTemplateExpressionDefaults templateDefaults =
        context.getBeanProvider(AnnotationTemplateExpressionDefaults.class).getIfUnique();
    MethodSecurityExpressionHandler expressions =
        context
            .getBeanProvider(MethodSecurityExpressionHandler.class)
            .getIfUnique(() -> defaultExpressionHandler(context, roleHierarchy, rolePrefix));

    this.preAuthorize = new PreAuthorizeAuthorizationManager();
    preAuthorize.setExpressionHandler(expressions);
    preAuthorize.setApplicationContext(context);
    this.postAuthorize = new PostAuthorizeAuthorizationManager();
    postAuthorize.setExpressionHandler(expressions);
    postAuthorize.setApplicationContext(context);
    if (templateDefaults != null) {
      preAuthorize.setTemplateDefaults(templateDefaults);
      postAuthorize.setTemplateDefaults(templateDefaults);
    }
    this.preAuthorizeScanner = scanner(PreAuthorize.class, templateDefaults);
    this.postAuthorizeScanner = scanner(PostAuthorize.class, templateDefaults);
    this.preFilterScanner = scanner(PreFilter.class, templateDefaults);
    this.postFilterScanner = scanner(PostFilter.class, templateDefaults);

    this.secured = new SecuredAuthorizationManager();
    secured.setAuthoritiesAuthorizationManager(authorities(roleHierarchy));
    this.jsr250 =
        ClassUtils.isPresent(ROLES_ALLOWED, context.getClassLoader())
            ? jsr250(roleHierarchy, rolePrefix)
            : null;
  }

  private static <A extends Annotation> SecurityAnnotationScanner<A> scanner(
      Class<A> type, AnnotationTemplateExpressionDefaults templateDefaults) {
    return templateDefaults == null
        ? SecurityAnnotationScanners.requireUnique(type)
        : SecurityAnnotationScanners.requireUnique(type, templateDefaults);
  }

  private static AuthoritiesAuthorizationManager authorities(RoleHierarchy roleHierarchy) {
    AuthoritiesAuthorizationManager authorities = new AuthoritiesAuthorizationManager();
    if (roleHierarchy != null) {
      authorities.setRoleHierarchy(roleHierarchy);
    }
    return authorities;
  }

  private static AuthorizationManager<MethodInvocation> jsr250(
      RoleHierarchy roleHierarchy, String rolePrefix) {
    Jsr250AuthorizationManager manager = new Jsr250AuthorizationManager();
    manager.setAuthoritiesAuthorizationManager(authorities(roleHierarchy));
    if (rolePrefix != null) {
      manager.setRolePrefix(rolePrefix);
    }
    return manager;
  }

  /**
   * The role prefix of the application's {@code GrantedAuthorityDefaults} bean, which lives in
   * spring-security-config and so is looked for only when that is present; null for none.
   */
  private static String rolePrefix(ApplicationContext context) {
    if (!ClassUtils.isPresent(GRANTED_AUTHORITY_DEFAULTS, context.getClassLoader())) {
      return null;
    }
    return RolePrefix.of(context);
  }

  /**
   * The expression handler {@code @EnableMethodSecurity} would build: the application's {@link
   * AuthorizationManagerFactory}, or a default one with its {@link RoleHierarchy} and role prefix,
   * and its {@link PermissionEvaluator}.
   */
  private static MethodSecurityExpressionHandler defaultExpressionHandler(
      ApplicationContext context, RoleHierarchy roleHierarchy, String rolePrefix) {
    DefaultMethodSecurityExpressionHandler handler = new DefaultMethodSecurityExpressionHandler();
    handler.setApplicationContext(context);
    ObjectProvider<AuthorizationManagerFactory<MethodInvocation>> factories =
        context.getBeanProvider(
            ResolvableType.forClassWithGenerics(
                AuthorizationManagerFactory.class, MethodInvocation.class));
    handler.setAuthorizationManagerFactory(
        factories.getIfUnique(() -> defaultAuthorizationManagerFactory(roleHierarchy, rolePrefix)));
    context.getBeanProvider(PermissionEvaluator.class).ifUnique(handler::setPermissionEvaluator);
    return handler;
  }

  private static AuthorizationManagerFactory<MethodInvocation> defaultAuthorizationManagerFactory(
      RoleHierarchy roleHierarchy, String rolePrefix) {
    DefaultAuthorizationManagerFactory<MethodInvocation> factory =
        new DefaultAuthorizationManagerFactory<>();
    if (roleHierarchy != null) {
      factory.setRoleHierarchy(roleHierarchy);
    }
    if (rolePrefix != null) {
      factory.setRolePrefix(rolePrefix);
    }
    return factory;
  }

  /**
   * Returns the gate of {@code handler}.
   *
   * @throws IllegalStateException if the handler carries {@code @AuthorizeReturnObject},
   *     {@code @PreFilter} or {@code @PostFilter}, which clew does not apply; if no Spring Security
   *     method-security proxy on {@code bean} applies an annotation it carries; or if a
   *     {@code @ClewTask} tool carries {@code @PostAuthorize} or a {@code @PreAuthorize} that reads
   *     its arguments, which clew cannot apply to a task
   */
  @Override
  public HandlerGate gate(HandlerMethod handler, Object bean) {
    Method method = handler.method();
    Class<?> userClass = handler.beanClass();
    requireNoReturnObjectAuthorization(method, userClass);
    requireNoFilter(method, userClass);
    PreAuthorize pre = preAuthorizeScanner.scan(method, userClass);
    PostAuthorize post = postAuthorizeScanner.scan(method, userClass);
    Secured roles = securedScanner.scan(method, userClass);
    List<String> jsrTypes = jsr250 == null ? List.of() : jsr250Types(method, userClass);
    boolean jsr = !jsrTypes.isEmpty();
    String name = HandlerMethod.describe(HANDLER, method, userClass);
    Set<String> annotationTypes = annotationTypes(pre, post, roles, jsrTypes);
    if (!annotationTypes.isEmpty()) {
      coverage.require(name, method, userClass, bean, annotationTypes);
    }
    if (pre == null && post == null && roles == null && !jsr) {
      return unannotated;
    }
    boolean argumentDependent = pre != null && ArgumentReferences.references(pre.value());
    if (method.isAnnotationPresent(ClewTask.class)) {
      requireTaskCompatible(name, post != null, argumentDependent);
    }

    List<AuthorizationManager<MethodInvocation>> argumentFree = new ArrayList<>(3);
    if (pre != null && !argumentDependent) {
      argumentFree.add(preAuthorize);
    }
    if (roles != null) {
      argumentFree.add(secured);
    }
    if (jsr) {
      argumentFree.add(jsr250);
    }
    CallChecks checks =
        new CallChecks(
            argumentDependent ? preAuthorize : null, post == null ? null : postAuthorize);
    Object[] noValues = new Object[method.getParameterCount()];
    MethodInvocation listInvocation = new SimpleMethodInvocation(bean, method, noValues);
    return new MethodSecurityGate(name, listInvocation, argumentFree, checks, callers);
  }

  /**
   * Fails startup for a task tool with a check clew cannot apply to a task: {@code @PostAuthorize}
   * would judge a result that reaches the caller later, through the task, and a
   * {@code @PreAuthorize} that reads the arguments could not refuse a task that starts before they
   * are bound.
   */
  private static void requireTaskCompatible(
      String name, boolean onResult, boolean argumentDependent) {
    if (argumentDependent) {
      throw new IllegalStateException(
          ("%s is a task tool whose access depends on its arguments. A task tool may hand off to"
                  + " a task before its arguments are bound, so it can only be checked on its own:"
                  + " use an expression that does not name an argument (such as hasRole or"
                  + " hasAuthority), or check the argument inside the tool.")
              .formatted(name));
    }
    if (onResult) {
      throw new IllegalStateException(
          ("%s is a task tool with @PostAuthorize, which clew cannot apply: a task's result"
                  + " reaches the caller later, through the task. Check the result inside the tool"
                  + " instead.")
              .formatted(name));
    }
  }

  /**
   * Fails startup for a handler with {@code @PreFilter} or {@code @PostFilter}, found as Spring
   * finds them (the method, its class, interfaces and meta-annotations): clew does not filter a
   * handler's arguments or result, and refuses the annotation rather than ignore it.
   */
  private void requireNoFilter(Method method, Class<?> userClass) {
    String filter = null;
    if (preFilterScanner.scan(method, userClass) != null) {
      filter = "@PreFilter";
    } else if (postFilterScanner.scan(method, userClass) != null) {
      filter = "@PostFilter";
    }
    if (filter == null) {
      return;
    }
    throw new IllegalStateException(
        ("%s carries %s, which clew does not apply: it would be ignored, and the caller would see"
                + " what it filters out. Remove it, and filter the collection in the handler body"
                + " instead.")
            .formatted(HandlerMethod.describe(HANDLER, method, userClass), filter));
  }

  /**
   * Fails startup for a handler that asks for its result to be secured by
   * {@code @AuthorizeReturnObject}, found as Spring finds it (a non-void method, then its class,
   * interfaces and meta-annotations): clew does not proxy a handler's result, so the result's own
   * method-security annotations would be ignored when it is written to the caller.
   */
  private void requireNoReturnObjectAuthorization(Method method, Class<?> userClass) {
    if (ClassUtils.isVoidType(method.getReturnType())
        || returnObjectScanner.scan(method, userClass) == null) {
      return;
    }
    throw new IllegalStateException(
        ("%s carries @AuthorizeReturnObject, which clew does not apply: the result is written to"
                + " the caller as it is, so the method-security annotations on its own methods"
                + " are not checked. Return a DTO that holds only what the caller may see,"
                + " check the result with @PostAuthorize on this handler, or filter it in the"
                + " handler body.")
            .formatted(HandlerMethod.describe(HANDLER, method, userClass)));
  }

  /** The names of the annotation types found, for the proxy-coverage check. */
  private static Set<String> annotationTypes(
      PreAuthorize pre, PostAuthorize post, Secured roles, List<String> jsrTypes) {
    Set<String> types = new HashSet<>(jsrTypes);
    if (pre != null) {
      types.add(PreAuthorize.class.getName());
    }
    if (post != null) {
      types.add(PostAuthorize.class.getName());
    }
    if (roles != null) {
      types.add(Secured.class.getName());
    }
    return types;
  }

  /** The JSR-250 annotation types on the method or its class, found as Spring finds them. */
  private static List<String> jsr250Types(Method method, Class<?> userClass) {
    MergedAnnotations onMethod = MergedAnnotations.from(method, SearchStrategy.TYPE_HIERARCHY);
    MergedAnnotations onClass = MergedAnnotations.from(userClass, SearchStrategy.TYPE_HIERARCHY);
    return JSR_250.stream()
        .filter(type -> onMethod.isPresent(type) || onClass.isPresent(type))
        .toList();
  }

  /** Reads {@code GrantedAuthorityDefaults}; loaded only once that class is known to be present. */
  private static final class RolePrefix {

    private RolePrefix() {}

    static String of(ApplicationContext context) {
      GrantedAuthorityDefaults defaults =
          context.getBeanProvider(GrantedAuthorityDefaults.class).getIfUnique();
      return defaults == null ? null : defaults.getRolePrefix();
    }
  }
}
