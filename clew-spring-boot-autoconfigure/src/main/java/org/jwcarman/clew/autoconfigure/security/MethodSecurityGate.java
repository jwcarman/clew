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
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.AuthorizationResult;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.security.util.SimpleMethodInvocation;

/**
 * One secured handler's gate, built once by {@link MethodSecurityHandlerAccess} with everything it
 * decided at startup, so a call only evaluates.
 *
 * <ul>
 *   <li>{@link #permits} asks every argument-free manager, with an invocation built at startup
 *       whose arguments are all null. It grants an argument-dependent {@code @PreAuthorize}, which
 *       a list cannot decide.
 *   <li>{@link #invoke} checks an argument-dependent {@code @PreAuthorize} with the bound
 *       arguments, unless a method-security proxy around the bean checks it, or the call is a task
 *       run, which was decided when the task was accepted. Everything else was decided by {@link
 *       #permits}.
 * </ul>
 *
 * <p>The caller is the live {@link Authentication} of the holder when there is one, and otherwise
 * the {@link ClewIdentity} rebuilt by {@link IdentityAuthentications}.
 */
final class MethodSecurityGate implements HandlerGate {

  private static final Logger LOG = LoggerFactory.getLogger(MethodSecurityGate.class);

  private static final String ACCESS_DENIED = "Access Denied";

  private final String name;

  private final boolean argumentDependent;

  private final MethodInvocation listInvocation;

  private final List<AuthorizationManager<MethodInvocation>> argumentFree;

  private final AuthorizationManager<MethodInvocation> withArguments;

  private final SecurityContextHolderStrategy holder;

  private final IdentityAuthentications identities;

  /**
   * Creates the gate of one handler.
   *
   * @param name names the handler in logs
   * @param argumentDependent whether its {@code @PreAuthorize} reads the arguments
   * @param listInvocation the handler's method on its bean, with null arguments
   * @param argumentFree the managers {@link #permits} asks, every one of which must grant
   * @param withArguments the manager {@link #invoke} asks with the bound arguments; null for none
   * @param holder where the live authentication is
   * @param identities rebuilds a caller with no live authentication
   */
  MethodSecurityGate(
      String name,
      boolean argumentDependent,
      MethodInvocation listInvocation,
      List<AuthorizationManager<MethodInvocation>> argumentFree,
      AuthorizationManager<MethodInvocation> withArguments,
      SecurityContextHolderStrategy holder,
      IdentityAuthentications identities) {
    this.name = name;
    this.argumentDependent = argumentDependent;
    this.listInvocation = listInvocation;
    this.argumentFree = List.copyOf(argumentFree);
    this.withArguments = withArguments;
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
    Authentication authentication = authentication(caller);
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
    if (withArguments != null && !call.taskRun()) {
      Authentication authentication = authentication(call.caller());
      MethodInvocation invocation =
          new SimpleMethodInvocation(call.bean(), call.method(), call.arguments());
      AuthorizationResult result = withArguments.authorize(() -> authentication, invocation);
      if (!granted(result)) {
        LOG.debug("{} refused the call's arguments", name);
        throw new AuthorizationDeniedException(ACCESS_DENIED, result);
      }
    }
    return proceed.get();
  }

  /** No result means the manager found nothing to check, which Spring treats as granted too. */
  private static boolean granted(AuthorizationResult result) {
    return result == null || result.isGranted();
  }

  private Authentication authentication(ClewIdentity caller) {
    Authentication live = holder.getContext().getAuthentication();
    return live != null ? live : identities.rebuild(caller);
  }
}
