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
package org.jwcarman.clew.autoconfigure.oauth2;

import java.time.Instant;
import java.util.List;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.autoconfigure.security.IdentityAuthentications;
import org.jwcarman.clew.autoconfigure.security.PlainIdentityAuthentications;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;

/**
 * Rebuilds an identity read from a JWT as the application's resource server would authenticate it:
 * a synthetic {@link Jwt} of the identity's issuer, subject and snapshot claims, converted by the
 * application's {@link JwtAuthenticationConverter} (or Spring's default one). So authorities come
 * only from the claims {@code clew.oauth2.identity-claims} copies into the identity: list {@code
 * scope} there for a task to keep its {@code SCOPE_} authorities.
 *
 * <p>The synthetic token's value is {@value #TOKEN_VALUE} and its header {@code alg: none}: it was
 * never signed and is never sent anywhere. Its time claims ({@code iat}, {@code exp} and {@code
 * nbf}), held as epoch seconds in the identity, become instants again. An identity with no issuer,
 * and the anonymous one, are rebuilt by {@link PlainIdentityAuthentications}.
 */
public final class JwtIdentityAuthentications implements IdentityAuthentications {

  /** The value of every rebuilt token, which was never a real one. */
  public static final String TOKEN_VALUE = "clew-rebuilt";

  private static final List<String> TIME_CLAIMS =
      List.of(JwtClaimNames.IAT, JwtClaimNames.EXP, JwtClaimNames.NBF);

  private final Converter<Jwt, ? extends Authentication> converter;

  private final IdentityAuthentications plain = new PlainIdentityAuthentications();

  /**
   * Creates the rebuilder.
   *
   * @param converter turns the synthetic token into an authentication, as the resource server turns
   *     a real one
   */
  public JwtIdentityAuthentications(Converter<Jwt, ? extends Authentication> converter) {
    this.converter = converter;
  }

  @Override
  public Authentication rebuild(ClewIdentity identity) {
    if (identity.issuer() == null) {
      return plain.rebuild(identity);
    }
    Jwt jwt =
        Jwt.withTokenValue(TOKEN_VALUE)
            .header("alg", "none")
            .claims(claims -> {
              claims.putAll(identity.claims());
              TIME_CLAIMS.forEach(name -> claims.computeIfPresent(name, (_, v) -> instant(v)));
            })
            .claim(JwtClaimNames.ISS, identity.issuer())
            .claim(JwtClaimNames.SUB, identity.subject())
            .build();
    Authentication authentication = converter.convert(jwt);
    if (authentication == null) {
      throw new IllegalStateException(
          "The JWT authentication converter returned no authentication for a rebuilt identity");
    }
    return authentication;
  }

  /** A time claim as an instant; a value that is not a number of seconds is left out. */
  private static Object instant(Object value) {
    return switch (value) {
      case Long seconds -> Instant.ofEpochSecond(seconds);
      case Double seconds -> Instant.ofEpochSecond(seconds.longValue());
      default -> null;
    };
  }
}
