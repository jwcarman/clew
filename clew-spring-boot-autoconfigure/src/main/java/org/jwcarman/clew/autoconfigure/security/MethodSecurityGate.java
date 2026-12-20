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
import org.jwcarman.clew.engine.access.HandlerGate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.AuthorizationResult;
import org.springframework.security.core.Authentication;

/**
 * One secured handler's gate, built once by {@link MethodSecurityHandlerAccess} with everything it
 * decided at startup, so a call only evaluates.
 *
 * <ul>
 *   <li>{@link #permits} (for a list or a resource read) and {@link #admits} (at the start of a
 *       call) ask every argument-free manager ({@code @Secured}, the JSR-250 annotations and an
 *       argument-free {@code @PreAuthorize}) with an invocation built at startup whose arguments
 *       are all null; for a handler with {@code @HandleAuthorizationDenied}, all but the
 *       {@code @PreAuthorize} one, whose refusal the proxy turns into the handler's value.
 *   <li>{@link #permitsWithoutCalling} (for a completion of the handler's arguments) always asks
 *       every argument-free manager: no proxy runs there to substitute a value.
 *   <li>{@link #invoke} only runs the call as its caller, through the {@link CallerGate} it shares
 *       with every unannotated handler. The method-security proxy on the bean checks around the
 *       call: every annotation, with the arguments and the result.
 * </ul>
 *
 * <p>Who the caller is, and when its authentication is installed for the call, is {@link Callers}'s
 * rule. A call refused at its start is reported through {@link Callers#refused}, and one refused
 * around the call by the proxy, through the proxy's own publisher; an entry hidden from the caller
 * is not. A manager that returns no decision for an annotation clew found counts as a refusal: the
 * two lookups disagree, and clew fails closed.
 */
final class MethodSecurityGate implements HandlerGate {

  private static final Logger LOG = LoggerFactory.getLogger(MethodSecurityGate.class);

  /** The refusal of a manager that returned no decision. */
  private static final AuthorizationResult UNDECIDED = new AuthorizationDecision(false);

  private final String name;

  private final MethodInvocation listInvocation;

  private final List<AuthorizationManager<MethodInvocation>> argumentFree;

  private final List<AuthorizationManager<MethodInvocation>> withoutCalling;

  private final Callers callers;

  private final CallerGate calls;

  /**
   * Creates the gate of one handler.
   *
   * @param name names the handler in logs
   * @param listInvocation the handler's method on its bean, with null arguments
   * @param argumentFree the managers {@link #permits} and {@link #admits} ask, every one of which
   *     must grant
   * @param withoutCalling the managers {@link #permitsWithoutCalling} asks: every argument-free
   *     one, including any {@code argumentFree} leaves to the proxy's substitute value
   * @param callers who the caller is, and where refusals are reported
   * @param calls runs each call as its caller
   */
  MethodSecurityGate(
      String name,
      MethodInvocation listInvocation,
      List<AuthorizationManager<MethodInvocation>> argumentFree,
      List<AuthorizationManager<MethodInvocation>> withoutCalling,
      Callers callers,
      CallerGate calls) {
    this.name = name;
    this.listInvocation = listInvocation;
    this.argumentFree = List.copyOf(argumentFree);
    this.withoutCalling = List.copyOf(withoutCalling);
    this.callers = callers;
    this.calls = calls;
  }

  /**
   * True when nothing is decided without arguments, as for a handler whose only check reads them or
   * its result, which the proxy applies during the call: every caller may see it, so its lists stay
   * prebuilt.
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
    return permits(caller, argumentFree);
  }

  /**
   * The visibility check for what a completion reveals without calling the handler: every
   * argument-free manager, so a refusal the proxy would turn into a value during a call still hides
   * the handler's completions, where no proxy runs.
   */
  @Override
  public boolean permitsWithoutCalling(ClewIdentity caller) {
    return permits(caller, withoutCalling);
  }

  private boolean permits(
      ClewIdentity caller, List<AuthorizationManager<MethodInvocation>> managers) {
    try {
      return decide(caller, managers, false);
    } catch (RuntimeException e) {
      LOG.warn(
          "{} is hidden from the caller: its check failed with {}", name, e.getClass().getName());
      return false;
    }
  }

  @Override
  public boolean admits(ClewIdentity caller) {
    return decide(caller, argumentFree, true);
  }

  /**
   * The argument-free decision of {@code managers}; {@code reported} says whether a refusal is a
   * refused call.
   */
  private boolean decide(
      ClewIdentity caller,
      List<AuthorizationManager<MethodInvocation>> managers,
      boolean reported) {
    if (managers.isEmpty()) {
      return true;
    }
    Authentication authentication = callers.live(caller);
    Supplier<Authentication> supplier = () -> authentication;
    AuthorizationResult refusal;
    try {
      refusal = firstRefusal(managers, supplier);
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
  private AuthorizationResult firstRefusal(
      List<AuthorizationManager<MethodInvocation>> managers, Supplier<Authentication> supplier) {
    for (AuthorizationManager<MethodInvocation> manager : managers) {
      AuthorizationResult result = manager.authorize(supplier, listInvocation);
      if (!granted(result)) {
        return result == null ? UNDECIDED : result;
      }
    }
    return null;
  }

  @Override
  public Object invoke(ClewIdentity caller, boolean taskRun, Supplier<Object> proceed) {
    return calls.invoke(caller, taskRun, proceed);
  }

  private boolean granted(AuthorizationResult result) {
    if (result == null) {
      LOG.warn("{}: Spring Security found no annotation where clew found one; refusing", name);
      return false;
    }
    return result.isGranted();
  }
}
