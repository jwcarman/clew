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
import org.jwcarman.clew.api.ClewIdentity;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.AuthorityUtils;

/**
 * Rebuilds an identity with what it alone holds: the anonymous caller becomes an {@link
 * AnonymousAuthenticationToken} (key {@code clew}, principal {@code anonymousUser}, {@code
 * ROLE_ANONYMOUS}), and any other an authenticated {@link UsernamePasswordAuthenticationToken}
 * whose principal is the subject, with no authorities.
 */
public final class PlainIdentityAuthentications implements IdentityAuthentications {

  private static final String ANONYMOUS_KEY = "clew";

  private static final String ANONYMOUS_PRINCIPAL = "anonymousUser";

  private static final List<GrantedAuthority> ANONYMOUS_AUTHORITIES =
      AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS");

  @Override
  public Authentication rebuild(ClewIdentity identity) {
    if (identity.isAnonymous()) {
      return new AnonymousAuthenticationToken(
          ANONYMOUS_KEY, ANONYMOUS_PRINCIPAL, ANONYMOUS_AUTHORITIES);
    }
    return UsernamePasswordAuthenticationToken.authenticated(identity.subject(), null, List.of());
  }
}
