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
import java.util.Map;
import org.jwcarman.clew.api.ClewIdentity;

/**
 * The default {@link ClewIdentityResolver}: the servlet request's user principal, by name, as the
 * subject, with no issuer and no claims, so that its key is {@code [null,"<name>"]}.
 */
final class PrincipalIdentityResolver implements ClewIdentityResolver {

  static final PrincipalIdentityResolver INSTANCE = new PrincipalIdentityResolver();

  private PrincipalIdentityResolver() {}

  @Override
  public ClewIdentity resolve(HttpServletRequest request) {
    Principal principal = request.getUserPrincipal();
    return principal == null
        ? ClewIdentity.ANONYMOUS
        : new ClewIdentity(null, principal.getName(), Map.of());
  }
}
