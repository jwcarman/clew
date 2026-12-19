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

import java.util.List;
import java.util.function.Supplier;
import org.aopalliance.intercept.MethodInvocation;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.engine.access.GatedCall;
import org.jwcarman.clew.engine.access.HandlerGate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.expression.EvaluationContext;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.AuthorizationResult;
import org.springframework.security.authorization.method.MethodInvocationResult;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.security.util.SimpleMethodInvocation;

/**
 * One secured handler's gate, built once by {@link MethodSecurityHandlerAccess} with everything it
 * decided at startup, so a call only evaluates.
 *
 * <ul>
 *   <li>{@link #permits} asks every argument-free manager ({@code @Secured}, the JSR-250
 *       annotations and an argument-free {@code @PreAuthorize}) with an invocation built at startup
 *       whose arguments are all null.
 *   <li>{@link #invoke} applies the {@link CallChecks}, which need the arguments or the result, to
 *       the bound call; it does not repeat what {@link #permits} decided.
 * </ul>
 *
 * <p>The caller is the live {@link Authentication} of the holder for a live request that has one,
 * and otherwise, as for every task run, the {@link ClewIdentity} rebuilt by {@link
 * IdentityAuthentications}. A manager that returns no decision for an annotation clew found counts
 * as a refusal: the two lookups disagree, and clew fails closed.
 */
final class MethodSecurityGate implements HandlerGate {

  private static final Logger LOG = LoggerFactory.getLogger(MethodSecurityGate.class);

  private static final String ACCESS_DENIED = "Access Denied";

  private final String name;

  private final boolean argumentDependent;

  private final MethodInvocation listInvocation;

  private final List<AuthorizationManager<MethodInvocation>> argumentFree;

  private final CallChecks checks;

  private final SecurityContextHolderStrategy holder;

  private final IdentityAuthentications identities;

  /**
   * Creates the gate of one handler.
   *
   * @param name names the handler in logs
   * @param argumentDependent whether its {@code @PreAuthorize} may read the arguments
   * @param listInvocation the handler's method on its bean, with null arguments
   * @param argumentFree the managers {@link #permits} asks, every one of which must grant
   * @param checks what {@link #invoke} applies around the call
   * @param holder where the live authentication is
   * @param identities rebuilds a caller with no live authentication
   */
  MethodSecurityGate(
      String name,
      boolean argumentDependent,
      MethodInvocation listInvocation,
      List<AuthorizationManager<MethodInvocation>> argumentFree,
      CallChecks checks,
      SecurityContextHolderStrategy holder,
      IdentityAuthentications identities) {
    this.name = name;
    this.argumentDependent = argumentDependent;
    this.listInvocation = listInvocation;
    this.argumentFree = List.copyOf(argumentFree);
    this.checks = checks;
    this.holder = holder;
    this.identities = identities;
  }

  @Override
  public boolean isOpen() {
    return false;
  }

  @Override
  public boolean argumentDependent() {
    return argumentDependent;
  }

  @Override
  public boolean permits(ClewIdentity caller) {
    if (argumentFree.isEmpty()) {
      return true;
    }
    Authentication authentication = authentication(caller, false);
    Supplier<Authentication> supplier = () -> authentication;
    try {
      for (AuthorizationManager<MethodInvocation> manager : argumentFree) {
        if (!granted(manager.authorize(supplier, listInvocation))) {
          LOG.debug("{} is not available to the caller", name);
          return false;
        }
      }
      return true;
    } catch (AccessDeniedException e) {
      LOG.debug("{} is not available to the caller: {}", name, e.getClass().getName());
      return false;
    }
  }

  @Override
  public Object invoke(GatedCall call, Supplier<Object> proceed) {
    if (checks.isEmpty()) {
      return proceed.get();
    }
    Authentication authentication = authentication(call.caller(), call.taskRun());
    Supplier<Authentication> supplier = () -> authentication;
    MethodInvocation invocation =
        new SimpleMethodInvocation(call.bean(), call.method(), call.arguments());
    if (checks.preFilter() != null) {
      EvaluationContext context =
          checks.expressions().createEvaluationContext(supplier, invocation);
      checks
          .expressions()
          .filter(preFilterTarget(context, invocation), checks.preFilter(), context);
    }
    if (checks.preAuthorize() != null) {
      require(checks.preAuthorize().authorize(supplier, invocation), "the call's arguments");
    }
    Object result = proceed.get();
    if (checks.postFilter() != null) {
      EvaluationContext context =
          checks.expressions().createEvaluationContext(supplier, invocation);
      result = checks.expressions().filter(result, checks.postFilter(), context);
    }
    if (checks.postAuthorize() != null) {
      require(
          checks
              .postAuthorize()
              .authorize(supplier, new MethodInvocationResult(invocation, result)),
          "the call's result");
    }
    return result;
  }

  /**
   * The collection {@code @PreFilter} filters in place, found as Spring's interceptor finds it: the
   * parameter its {@code filterTarget} names, or else the method's only parameter.
   */
  private Object preFilterTarget(EvaluationContext context, MethodInvocation invocation) {
    Object target;
    if (checks.preFilterTarget().isEmpty()) {
      Object[] arguments = invocation.getArguments();
      if (arguments.length != 1) {
        throw new IllegalStateException(
            name + ": @PreFilter needs a filterTarget on a method with more than one parameter");
      }
      target = arguments[0];
    } else {
      target = context.lookupVariable(checks.preFilterTarget());
    }
    if (target == null || target.getClass().isArray()) {
      throw new IllegalStateException(
          name + ": @PreFilter's target must be a collection, not null or an array");
    }
    return target;
  }

  private void require(AuthorizationResult result, String what) {
    if (!granted(result)) {
      LOG.debug("{} refused {}", name, what);
      throw result == null
          ? new AuthorizationDeniedException(ACCESS_DENIED)
          : new AuthorizationDeniedException(ACCESS_DENIED, result);
    }
  }

  private boolean granted(AuthorizationResult result) {
    if (result == null) {
      LOG.warn("{}: Spring Security found no annotation where clew found one; refusing", name);
      return false;
    }
    return result.isGranted();
  }

  private Authentication authentication(ClewIdentity caller, boolean taskRun) {
    if (!taskRun) {
      Authentication live = holder.getContext().getAuthentication();
      if (live != null) {
        return live;
      }
    }
    return identities.rebuild(caller);
  }
}
