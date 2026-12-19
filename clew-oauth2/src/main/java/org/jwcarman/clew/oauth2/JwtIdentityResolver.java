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
import java.math.BigInteger;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.http.ClewIdentityResolver;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * Turns the validated JWT of a request into the caller's {@link ClewIdentity}: the token's {@code
 * iss} is the issuer, its {@code sub} the subject, and the claims are a snapshot of the configured
 * claim names only. The token itself is never copied.
 *
 * <p>A claim is copied only when the token has it with a value of one of these kinds, each kept as
 * one Java type so that a handler sees the same type whether it runs on the request or as a task on
 * another node:
 *
 * <ul>
 *   <li>a string, as {@code String}; a boolean, as {@code Boolean};
 *   <li>an integral number, as {@code Long} ({@code BigInteger} beyond its range);
 *   <li>a fractional number, as {@code Double};
 *   <li>an instant, as its epoch second in a {@code Long}: Spring turns {@code exp}, {@code iat}
 *       and {@code nbf} into instants, and this gives them back as the token had them;
 *   <li>a collection of strings, as {@code List<String>}.
 * </ul>
 *
 * Any other value, a null one included, is left out.
 *
 * <p>A request whose principal is not a JWT authentication keeps the default resolution: the
 * principal's name as the subject, with no issuer and no claims; no principal is anonymous. A token
 * always has an issuer and a subject here: {@link ClewOAuth2Configurer} rejects one without either.
 */
public final class JwtIdentityResolver implements ClewIdentityResolver {

  private static final ClewIdentityResolver PRINCIPAL = ClewIdentityResolver.fromUserPrincipal();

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
    if (!(request.getUserPrincipal() instanceof JwtAuthenticationToken authentication)) {
      return PRINCIPAL.resolve(request);
    }
    Jwt jwt = authentication.getToken();
    Map<String, Object> claims = new HashMap<>();
    for (String name : identityClaims) {
      Object value = snapshot(jwt.getClaims().get(name));
      if (value != null) {
        claims.put(name, value);
      }
    }
    return new ClewIdentity(
        jwt.getClaimAsString(JwtClaimNames.ISS), jwt.getClaimAsString(JwtClaimNames.SUB), claims);
  }

  /** The claim's value in its snapshot kind; null when it is not of a kind that is copied. */
  private static Object snapshot(Object value) {
    return switch (value) {
      case String s -> s;
      case Boolean b -> b;
      case Instant instant -> instant.getEpochSecond();
      case BigInteger big -> big.bitLength() < Long.SIZE ? (Object) big.longValue() : big;
      case Double d -> d;
      case Float f -> f.doubleValue();
      case BigDecimal decimal -> decimal.doubleValue();
      case Number n -> n.longValue();
      case Collection<?> strings when strings.stream().allMatch(String.class::isInstance) ->
          strings.stream().map(String.class::cast).toList();
      case null, default -> null;
    };
  }
}
