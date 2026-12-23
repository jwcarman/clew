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
package org.jwcarman.clew.oauth2;

import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.security.Principal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jwcarman.clew.api.ClewClaims;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.http.ClewIdentityResolver;
import org.springframework.security.authentication.AuthenticationTrustResolver;
import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * Turns the validated JWT of a request into the caller's {@link ClewIdentity}: the token's {@code
 * iss} is the issuer, its {@code sub} the subject, and the claims are a snapshot of the configured
 * claim names only. The token itself is never copied.
 *
 * <p>A claim is copied only when the token has it with a value that {@link ClewClaims} accepts, in
 * the kind it holds it as: a {@code String}, a {@code Boolean}, a {@code Long} for an integral
 * number, a {@code Double} for a fractional one, or a {@code List<String>}. An integer beyond
 * {@code Long}'s range is left out. Before that rule, three of Spring's shapes are put back as the
 * token had them: an instant (Spring turns {@code exp}, {@code iat} and {@code nbf} into instants)
 * becomes its epoch second, a {@code BigDecimal} a {@code Double}, and a collection of strings a
 * list. Any other value, a null one included, is left out. So a handler sees the same claims
 * whether it runs on the request or as a task on another node.
 *
 * <p>The caller is the request's user principal or, when the request has none (a chain that turned
 * off Spring Security's servlet API integration, for one), the authenticated {@code Authentication}
 * in Spring Security's context; an anonymous authentication counts as none. One that is not a JWT
 * authentication keeps the default resolution: its name as the subject, with no issuer and no
 * claims; none at all is anonymous. A token always has an issuer and a subject here: {@link
 * ClewOAuth2Configurer} rejects one without either.
 */
public final class JwtIdentityResolver implements ClewIdentityResolver {

  private static final AuthenticationTrustResolver TRUST = new AuthenticationTrustResolverImpl();

  private final List<String> identityClaims;

  /**
   * Creates a resolver.
   *
   * @param identityClaims the names of the claims to copy into the identity, {@code
   *     clew.oauth2.identity-claims}; copied
   */
  public JwtIdentityResolver(Collection<String> identityClaims) {
    this.identityClaims = List.copyOf(identityClaims);
  }

  @Override
  public ClewIdentity resolve(HttpServletRequest request) {
    Principal principal = principal(request);
    if (principal == null) {
      return ClewIdentity.ANONYMOUS;
    }
    if (!(principal instanceof JwtAuthenticationToken authentication)) {
      return new ClewIdentity(null, principal.getName(), ClewClaims.NONE);
    }
    Jwt jwt = authentication.getToken();
    Map<String, Object> claims = new HashMap<>();
    for (String name : identityClaims) {
      claims.putAll(snapshot(name, jwt.getClaims().get(name)).asMap());
    }
    return new ClewIdentity(
        jwt.getClaimAsString(JwtClaimNames.ISS),
        jwt.getClaimAsString(JwtClaimNames.SUB),
        ClewClaims.of(claims));
  }

  /** Returns the token's {@code exp}; empty if it has none, or the caller has no JWT. */
  @Override
  public Optional<Instant> credentialExpiry(HttpServletRequest request) {
    return principal(request) instanceof JwtAuthenticationToken authentication
        ? Optional.ofNullable(authentication.getToken().getExpiresAt())
        : Optional.empty();
  }

  /**
   * The request's user principal, or else the authenticated authentication in Spring Security's
   * context; null when there is neither.
   */
  private static Principal principal(HttpServletRequest request) {
    Principal principal = request.getUserPrincipal();
    if (principal != null) {
      return principal;
    }
    Authentication authentication =
        SecurityContextHolder.getContextHolderStrategy().getContext().getAuthentication();
    return TRUST.isAuthenticated(authentication) ? authentication : null;
  }

  /**
   * The one claim {@code name}, in the kind {@link ClewClaims} holds it as; none when {@code value}
   * is null or of no such kind. {@link ClewClaims#of} decides, so that there is one rule for claim
   * values: a value it refuses is left out.
   */
  private static ClewClaims snapshot(String name, Object value) {
    if (value == null) {
      return ClewClaims.NONE;
    }
    Object converted =
        switch (value) {
          case Instant instant -> instant.getEpochSecond();
          case BigDecimal decimal -> decimal.doubleValue();
          case Collection<?> values when !(values instanceof List) -> new ArrayList<>(values);
          default -> value;
        };
    try {
      return ClewClaims.of(Map.of(name, converted));
    } catch (IllegalArgumentException _) {
      return ClewClaims.NONE;
    }
  }
}
