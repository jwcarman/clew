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

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.List;
import org.aopalliance.intercept.MethodInvocation;
import org.jwcarman.clew.engine.access.HandlerAccess;
import org.jwcarman.clew.engine.access.HandlerGate;
import org.jwcarman.clew.engine.handler.HandlerMethod;
import org.springframework.aop.Advisor;
import org.springframework.aop.Pointcut;
import org.springframework.aop.PointcutAdvisor;
import org.springframework.aop.framework.Advised;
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
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.AuthorizationManagerFactory;
import org.springframework.security.authorization.DefaultAuthorizationManagerFactory;
import org.springframework.security.authorization.method.AuthorizationAdvisor;
import org.springframework.security.authorization.method.PreAuthorizeAuthorizationManager;
import org.springframework.security.authorization.method.SecuredAuthorizationManager;
import org.springframework.security.core.annotation.AnnotationTemplateExpressionDefaults;
import org.springframework.security.core.annotation.SecurityAnnotationScanner;
import org.springframework.security.core.annotation.SecurityAnnotationScanners;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.security.core.parameters.P;
import org.springframework.security.util.SimpleMethodInvocation;

/**
 * Gives each handler a gate that Spring Security's own {@link PreAuthorizeAuthorizationManager} and
 * {@link SecuredAuthorizationManager} decide, configured as {@code @EnableMethodSecurity} would be
 * from the application's beans: its {@link MethodSecurityExpressionHandler}, or else a default one
 * with its {@code AuthorizationManagerFactory} or {@link RoleHierarchy}, and its {@link
 * PermissionEvaluator}; its {@link AnnotationTemplateExpressionDefaults}; and the context, for
 * {@code @bean} references.
 *
 * <p>Everything a gate needs is worked out here, once per handler: which annotations apply (found
 * as Spring finds them, on the method, its class, interfaces and meta-annotations), whether the
 * {@code @PreAuthorize} expression reads the arguments, and whether a method-security proxy around
 * the bean checks the method already. A handler with no security annotation gets {@link
 * HandlerGate#OPEN}.
 *
 * <p>{@code @PostAuthorize}, {@code @PreFilter}, {@code @PostFilter} and the Jakarta annotations
 * need the proxy, so a handler carrying one that no proxy covers fails startup.
 */
final class MethodSecurityHandlerAccess implements HandlerAccess {

  /** The annotations only a method-security proxy enforces, by type name. */
  private static final List<String> PROXY_ONLY =
      List.of(
          PostAuthorize.class.getName(),
          PreFilter.class.getName(),
          PostFilter.class.getName(),
          "jakarta.annotation.security.RolesAllowed",
          "jakarta.annotation.security.PermitAll",
          "jakarta.annotation.security.DenyAll");

  private final PreAuthorizeAuthorizationManager preAuthorize;

  private final SecuredAuthorizationManager secured;

  private final SecurityAnnotationScanner<PreAuthorize> preAuthorizeScanner;

  private final SecurityAnnotationScanner<Secured> securedScanner =
      SecurityAnnotationScanners.requireUnique(Secured.class);

  private final IdentityAuthentications identities;

  private final SecurityContextHolderStrategy holder;

  /**
   * Configures the managers from {@code context}'s beans.
   *
   * @param context the application context: its method-security beans, and its beans for {@code
   *     @bean} references in expressions
   * @param identities rebuilds a caller with no live authentication
   */
  MethodSecurityHandlerAccess(ApplicationContext context, IdentityAuthentications identities) {
    this.identities = identities;
    this.holder =
        context
            .getBeanProvider(SecurityContextHolderStrategy.class)
            .getIfUnique(SecurityContextHolder::getContextHolderStrategy);
    RoleHierarchy roleHierarchy = context.getBeanProvider(RoleHierarchy.class).getIfUnique();
    AnnotationTemplateExpressionDefaults templateDefaults =
        context.getBeanProvider(AnnotationTemplateExpressionDefaults.class).getIfUnique();
    MethodSecurityExpressionHandler expressionHandler =
        context
            .getBeanProvider(MethodSecurityExpressionHandler.class)
            .getIfUnique(() -> defaultExpressionHandler(context, roleHierarchy));

    this.preAuthorize = new PreAuthorizeAuthorizationManager();
    preAuthorize.setExpressionHandler(expressionHandler);
    preAuthorize.setApplicationContext(context);
    if (templateDefaults == null) {
      preAuthorizeScanner = SecurityAnnotationScanners.requireUnique(PreAuthorize.class);
    } else {
      preAuthorize.setTemplateDefaults(templateDefaults);
      preAuthorizeScanner =
          SecurityAnnotationScanners.requireUnique(PreAuthorize.class, templateDefaults);
    }

    this.secured = new SecuredAuthorizationManager();
    if (roleHierarchy != null) {
      AuthoritiesAuthorizationManager authorities = new AuthoritiesAuthorizationManager();
      authorities.setRoleHierarchy(roleHierarchy);
      secured.setAuthoritiesAuthorizationManager(authorities);
    }
  }

  /**
   * The expression handler {@code @EnableMethodSecurity} would build: the application's {@link
   * AuthorizationManagerFactory}, or a default one with its {@link RoleHierarchy}, and its {@link
   * PermissionEvaluator}.
   */
  private static MethodSecurityExpressionHandler defaultExpressionHandler(
      ApplicationContext context, RoleHierarchy roleHierarchy) {
    DefaultMethodSecurityExpressionHandler handler = new DefaultMethodSecurityExpressionHandler();
    handler.setApplicationContext(context);
    ObjectProvider<AuthorizationManagerFactory<MethodInvocation>> factories =
        context.getBeanProvider(
            ResolvableType.forClassWithGenerics(
                AuthorizationManagerFactory.class, MethodInvocation.class));
    handler.setAuthorizationManagerFactory(
        factories.getIfUnique(() -> defaultAuthorizationManagerFactory(roleHierarchy)));
    context.getBeanProvider(PermissionEvaluator.class).ifUnique(handler::setPermissionEvaluator);
    return handler;
  }

  private static AuthorizationManagerFactory<MethodInvocation> defaultAuthorizationManagerFactory(
      RoleHierarchy roleHierarchy) {
    DefaultAuthorizationManagerFactory<MethodInvocation> factory =
        new DefaultAuthorizationManagerFactory<>();
    if (roleHierarchy != null) {
      factory.setRoleHierarchy(roleHierarchy);
    }
    return factory;
  }

  /**
   * Returns the gate of {@code handler}.
   *
   * @throws IllegalStateException if the handler carries an annotation only a method-security proxy
   *     enforces and no such proxy covers it
   */
  @Override
  public HandlerGate gate(HandlerMethod handler, Object bean) {
    Method method = handler.method();
    Class<?> userClass = handler.beanClass();
    PreAuthorize pre = preAuthorizeScanner.scan(method, userClass);
    Secured roles = securedScanner.scan(method, userClass);
    List<String> proxyOnly = proxyOnly(method, userClass);
    if (pre == null && roles == null && proxyOnly.isEmpty()) {
      return HandlerGate.OPEN;
    }
    String name = HandlerMethod.describe("Handler", method, userClass);
    boolean proxied = proxied(bean, method, userClass);
    if (!proxied && !proxyOnly.isEmpty()) {
      throw new IllegalStateException(
          ("%s carries %s, which only Spring's method-security proxy enforces, and no such proxy"
                  + " covers it. Enable it with @EnableMethodSecurity (jsr250Enabled = true for"
                  + " the Jakarta annotations), or remove the annotation.")
              .formatted(name, String.join(", ", proxyOnly)));
    }
    boolean argumentDependent =
        pre != null && ArgumentReferences.references(pre.value(), parameterNames(method));

    List<AuthorizationManager<MethodInvocation>> argumentFree = new ArrayList<>(2);
    if (pre != null && !argumentDependent) {
      argumentFree.add(preAuthorize);
    }
    if (roles != null) {
      argumentFree.add(secured);
    }
    // A proxy around the bean checks the arguments itself, so clew leaves that check to it.
    AuthorizationManager<MethodInvocation> withArguments =
        argumentDependent && !proxied ? preAuthorize : null;
    MethodInvocation listInvocation =
        new SimpleMethodInvocation(bean, method, new Object[method.getParameterCount()]);
    return new MethodSecurityGate(
        name, argumentDependent, listInvocation, argumentFree, withArguments, holder, identities);
  }

  /** The proxy-only annotations on the method or its class, as {@code @Name}. */
  private static List<String> proxyOnly(Method method, Class<?> userClass) {
    MergedAnnotations onMethod = MergedAnnotations.from(method, SearchStrategy.TYPE_HIERARCHY);
    MergedAnnotations onClass = MergedAnnotations.from(userClass, SearchStrategy.TYPE_HIERARCHY);
    List<String> found = new ArrayList<>();
    for (String type : PROXY_ONLY) {
      if (onMethod.isPresent(type) || onClass.isPresent(type)) {
        found.add("@" + type.substring(type.lastIndexOf('.') + 1));
      }
    }
    return found;
  }

  /**
   * Whether {@code bean} is a proxy with a Spring Security {@link AuthorizationAdvisor}, or an
   * advisor whose advice is one, whose pointcut matches the method: then the proxy checks each call
   * itself.
   */
  private static boolean proxied(Object bean, Method method, Class<?> userClass) {
    if (!(bean instanceof Advised advised)) {
      return false;
    }
    for (Advisor advisor : advised.getAdvisors()) {
      // @EnableMethodSecurity registers each of its advisors wrapped, so look at the advice too.
      if (advisor instanceof PointcutAdvisor pointcutAdvisor
          && (advisor instanceof AuthorizationAdvisor
              || advisor.getAdvice() instanceof AuthorizationAdvisor)
          && matches(pointcutAdvisor.getPointcut(), method, userClass)) {
        return true;
      }
    }
    return false;
  }

  private static boolean matches(Pointcut pointcut, Method method, Class<?> userClass) {
    return pointcut.getClassFilter().matches(userClass)
        && pointcut.getMethodMatcher().matches(method, userClass);
  }

  /**
   * The names an expression gives the parameters, in order: the name in a parameter's {@link P @P},
   * as Spring's parameter name discovery prefers, or else its own.
   */
  private static List<String> parameterNames(Method method) {
    List<String> names = new ArrayList<>(method.getParameterCount());
    for (Parameter parameter : method.getParameters()) {
      P alias = parameter.getAnnotation(P.class);
      names.add(alias == null ? parameter.getName() : alias.value());
    }
    return names;
  }
}
