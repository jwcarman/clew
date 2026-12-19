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

import java.util.function.Function;
import java.util.function.Supplier;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.engine.access.GatedCall;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationEventPublisher;
import org.springframework.security.authorization.AuthorizationResult;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolderStrategy;

/**
 * Who a handler's caller is to Spring Security, and where clew's refusals are reported; shared by
 * every gate of one {@link MethodSecurityHandlerAccess}.
 *
 * <ul>
 *   <li>A live request whose thread holds an authentication is that authentication.
 *   <li>A caller with none (a transport with no principal), and every task run (the first run, a
 *       resume or a takeover), is its {@link ClewIdentity} rebuilt by {@link
 *       IdentityAuthentications}, so a task behaves the same on every node.
 *   <li>Around a call, the rebuilt authentication is installed in a fresh {@link SecurityContext}
 *       and the previous one restored afterwards, so downstream method-security beans see the
 *       caller too. A task run replaces whatever context its thread inherited.
 * </ul>
 *
 * <p>A refusal is published through the application's {@link AuthorizationEventPublisher}, as
 * Spring's method-security interceptors publish theirs, when it has one.
 */
final class Callers {

  private static final AuthorizationResult REFUSED = new AuthorizationDecision(false);

  private final SecurityContextHolderStrategy holder;

  private final IdentityAuthentications identities;

  private final AuthorizationEventPublisher publisher;

  /**
   * Creates the callers.
   *
   * @param holder where the live authentication is, and where a rebuilt one is installed
   * @param identities rebuilds a caller with no live authentication
   * @param publisher where refusals are reported; null for nowhere
   */
  Callers(
      SecurityContextHolderStrategy holder,
      IdentityAuthentications identities,
      AuthorizationEventPublisher publisher) {
    this.holder = holder;
    this.identities = identities;
    this.publisher = publisher;
  }

  /**
   * The authentication of a live request: the holder's, or else {@code caller} rebuilt.
   *
   * @param caller the request's identity
   */
  Authentication live(ClewIdentity caller) {
    Authentication live = holder.getContext().getAuthentication();
    return live != null ? live : identities.rebuild(caller);
  }

  /**
   * Runs {@code body} with the caller's authentication. A live request with an authentication runs
   * as it is. Otherwise, and on every task run, the rebuilt caller is installed in a fresh context
   * for the call, and the previous context is restored afterwards.
   *
   * @param call the bound call
   * @param body what runs, given the authentication it runs as
   * @return what {@code body} returned
   */
  Object runAs(GatedCall call, Function<Authentication, Object> body) {
    SecurityContext previous = holder.getContext();
    Authentication live = call.taskRun() ? null : previous.getAuthentication();
    if (live != null) {
      return body.apply(live);
    }
    Authentication rebuilt = identities.rebuild(call.caller());
    SecurityContext installed = holder.createEmptyContext();
    installed.setAuthentication(rebuilt);
    holder.setContext(installed);
    try {
      return body.apply(rebuilt);
    } finally {
      restore(previous);
    }
  }

  /**
   * Puts {@code previous} back; an empty one is cleared instead, as Spring Security's own
   * delegating runnables do, so a pooled thread keeps no context.
   */
  private void restore(SecurityContext previous) {
    if (holder.createEmptyContext().equals(previous)) {
      holder.clearContext();
    } else {
      holder.setContext(previous);
    }
  }

  /**
   * Reports one refusal of {@code secured}.
   *
   * @param authentication who was refused
   * @param secured the refused invocation, or its result
   * @param result why; null when no manager decided, which clew counts as a refusal
   */
  void refused(
      Supplier<Authentication> authentication, Object secured, AuthorizationResult result) {
    if (publisher != null) {
      publisher.publishAuthorizationEvent(
          authentication, secured, result == null ? REFUSED : result);
    }
  }
}
