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
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.AuthorizationResult;
import org.springframework.security.authorization.method.MethodInvocationResult;
import org.springframework.security.core.Authentication;
import org.springframework.security.util.SimpleMethodInvocation;

/**
 * One secured handler's gate, built once by {@link MethodSecurityHandlerAccess} with everything it
 * decided at startup, so a call only evaluates.
 *
 * <ul>
 *   <li>{@link #permits} (for a list, a resource read or a completion) and {@link #admits} (at the
 *       start of a call) ask every argument-free manager ({@code @Secured}, the JSR-250 annotations
 *       and an argument-free {@code @PreAuthorize}) with an invocation built at startup whose
 *       arguments are all null.
 *   <li>{@link #invoke} applies the {@link CallChecks}, which need the arguments or the result, to
 *       the bound call; it does not repeat what {@link #admits} decided.
 * </ul>
 *
 * <p>Who the caller is, and when its authentication is installed for the call, is {@link Callers}'s
 * rule. A refused call, at its start or around it, is reported through {@link Callers#refused}; an
 * entry hidden from the caller is not. A manager that returns no decision for an annotation clew
 * found counts as a refusal: the two lookups disagree, and clew fails closed.
 */
final class MethodSecurityGate implements HandlerGate {

  private static final Logger LOG = LoggerFactory.getLogger(MethodSecurityGate.class);

  private static final String ACCESS_DENIED = "Access Denied";

  /** The refusal of a manager that returned no decision. */
  private static final AuthorizationResult UNDECIDED = new AuthorizationDecision(false);

  private final String name;

  private final MethodInvocation listInvocation;

  private final List<AuthorizationManager<MethodInvocation>> argumentFree;

  private final CallChecks checks;

  private final Callers callers;

  /**
   * Creates the gate of one handler.
   *
   * @param name names the handler in logs
   * @param listInvocation the handler's method on its bean, with null arguments
   * @param argumentFree the managers {@link #permits} asks, every one of which must grant
   * @param checks what {@link #invoke} applies around the call
   * @param callers who the caller is, and where refusals are reported
   */
  MethodSecurityGate(
      String name,
      MethodInvocation listInvocation,
      List<AuthorizationManager<MethodInvocation>> argumentFree,
      CallChecks checks,
      Callers callers) {
    this.name = name;
    this.listInvocation = listInvocation;
    this.argumentFree = List.copyOf(argumentFree);
    this.checks = checks;
    this.callers = callers;
  }

  /**
   * True when nothing is decided without arguments, as for a handler whose only check reads them or
   * its result: every caller may see it, so its lists stay prebuilt.
   */
  @Override
  public boolean visibleToAll() {
    return argumentFree.isEmpty();
  }

  /**
   * The visibility check, for a list, a resource read or a completion. A check that fails rather
   * than decides hides this entry from the caller with a WARN naming the handler, and never the
   * failure's message, which may carry what the expression read; the rest of the list is still
   * answered.
   */
  @Override
  public boolean permits(ClewIdentity caller) {
    try {
      return decide(caller, false);
    } catch (RuntimeException e) {
      LOG.warn(
          "{} is hidden from the caller: its check failed with {}", name, e.getClass().getName());
      return false;
    }
  }

  @Override
  public boolean admits(ClewIdentity caller) {
    return decide(caller, true);
  }

  /** The argument-free decision; {@code reported} says whether a refusal is a refused call. */
  private boolean decide(ClewIdentity caller, boolean reported) {
    if (argumentFree.isEmpty()) {
      return true;
    }
    Authentication authentication = callers.live(caller);
    Supplier<Authentication> supplier = () -> authentication;
    AuthorizationResult refusal;
    try {
      refusal = firstRefusal(supplier);
      if (refusal == null) {
        return true;
      }
      LOG.debug("{} is not available to the caller", name);
    } catch (AccessDeniedException e) {
      LOG.debug("{} is not available to the caller: {}", name, e.getClass().getName());
      refusal = e instanceof AuthorizationDeniedException denied ? denied : null;
    }
    if (reported) {
      callers.refused(supplier, listInvocation, refusal);
    }
    return false;
  }

  /**
   * Asks each argument-free manager in turn, and returns the first refusal, or null when every one
   * grants. A manager with no decision refuses with {@link #UNDECIDED}.
   */
  private AuthorizationResult firstRefusal(Supplier<Authentication> supplier) {
    for (AuthorizationManager<MethodInvocation> manager : argumentFree) {
      AuthorizationResult result = manager.authorize(supplier, listInvocation);
      if (!granted(result)) {
        return result == null ? UNDECIDED : result;
      }
    }
    return null;
  }

  @Override
  public Object invoke(GatedCall call, Supplier<Object> proceed) {
    return callers.runAs(call, authentication -> check(call, authentication, proceed));
  }

  /** Applies the call checks around the body, as {@code authentication}. */
  private Object check(GatedCall call, Authentication authentication, Supplier<Object> proceed) {
    if (checks.isEmpty()) {
      return proceed.get();
    }
    Supplier<Authentication> supplier = () -> authentication;
    MethodInvocation invocation =
        new SimpleMethodInvocation(call.bean(), call.method(), call.arguments());
    if (checks.preAuthorize() != null) {
      require(
          checks.preAuthorize().authorize(supplier, invocation),
          supplier,
          invocation,
          "the call's arguments");
    }
    Object result = proceed.get();
    if (checks.postAuthorize() != null) {
      MethodInvocationResult returned = new MethodInvocationResult(invocation, result);
      require(
          checks.postAuthorize().authorize(supplier, returned),
          supplier,
          returned,
          "the call's result");
    }
    return result;
  }

  private void require(
      AuthorizationResult result,
      Supplier<Authentication> authentication,
      Object secured,
      String what) {
    if (!granted(result)) {
      LOG.debug("{} refused {}", name, what);
      callers.refused(authentication, secured, result);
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
}
