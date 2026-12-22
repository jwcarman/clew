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
package org.jwcarman.clew.http;

import jakarta.servlet.http.HttpServletRequest;
import java.security.Principal;
import org.jwcarman.clew.api.ClewClaims;
import org.jwcarman.clew.api.ClewIdentity;

/**
 * Turns an HTTP request into the caller's {@link ClewIdentity}, which the handler's context carries
 * and whose {@link ClewIdentity#key()} decides who owns a task or a replay token. The transport
 * calls it once per request, on the servlet thread, after the security filters have run.
 *
 * <p>The default, {@link #fromUserPrincipal()}, reads the servlet request's user principal. A
 * resolver bean in the application context replaces it. A resolver must never put a credential (a
 * token, password or key) into the identity.
 *
 * <p>A resolver makes the identity's claims with {@link ClewClaims#of}, which holds them in the
 * kinds {@link ClewClaims} allows ({@code String}, {@code Boolean}, {@code Long}, {@code Double}
 * and {@code List<String>}). These are the kinds a task stores and gives back, so a handler sees
 * the same claims on a plain call and in a task. Any other value is rejected there; leave such a
 * claim out, or convert it first.
 */
@FunctionalInterface
public interface ClewIdentityResolver {

  /**
   * Resolves the caller of {@code request}.
   *
   * @param request the servlet request
   * @return the caller's identity, {@link ClewIdentity#ANONYMOUS} when unauthenticated; never null
   */
  ClewIdentity resolve(HttpServletRequest request);

  /**
   * Returns the default resolver: anonymous without a user principal, otherwise the principal's
   * name as the subject, with no issuer and no claims, so that its key is {@code [null,"<name>"]}.
   *
   * @return the default resolver
   */
  static ClewIdentityResolver fromUserPrincipal() {
    return request -> {
      Principal principal = request.getUserPrincipal();
      return principal == null
          ? ClewIdentity.ANONYMOUS
          : new ClewIdentity(null, principal.getName(), ClewClaims.NONE);
    };
  }
}
