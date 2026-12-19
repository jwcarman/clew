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

import java.util.Objects;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtAudienceValidator;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.JwtValidationException;

/**
 * A {@link JwtDecoder} that adds checks to whichever decoder the application has:
 *
 * <ul>
 *   <li>the token's {@code aud} must contain this server's resource identifier exactly (RFC 8707);
 *   <li>it must have an {@code exp}: Spring checks an expiry only when there is one, and a token
 *       that never expires is not one to accept;
 *   <li>it must be within its {@code exp} and {@code nbf}, allowing 60 seconds of clock skew, as
 *       Spring's {@link JwtTimestampValidator} checks them. Spring's default decoder checks them
 *       too, but a decoder whose own validator replaced the defaults would not, so they are checked
 *       here whatever the delegate does;
 *   <li>it must have a non-blank string {@code iss} and {@code sub}, which make up the caller's
 *       identity. Which issuers are trusted is the delegate's business: Spring checks {@code iss}
 *       against the application's {@code issuer-uri} when it has one.
 * </ul>
 *
 * <p>The delegate decodes first, so its own checks (signature, {@code iss} and whatever else it
 * validates) all still run; these come in addition, never instead. They are added around the
 * decoder rather than to its validator because a built {@code NimbusJwtDecoder} cannot hand its
 * validator out, so setting a new one would drop the old.
 *
 * <p>Audience matching is Spring's {@link JwtAudienceValidator}: exact, case-sensitive string
 * equality with any member of {@code aud}, which Spring reads as a list whether the token has a
 * string or an array. A failure is a {@link JwtValidationException}, which Spring's resource server
 * answers with 401 {@code invalid_token}.
 */
final class AudienceCheckingJwtDecoder implements JwtDecoder {

  private final JwtDecoder delegate;
  private final OAuth2TokenValidator<Jwt> validator;

  AudienceCheckingJwtDecoder(JwtDecoder delegate, String resource) {
    this.delegate = Objects.requireNonNull(delegate, "delegate");
    this.validator =
        new DelegatingOAuth2TokenValidator<>(
            new JwtAudienceValidator(resource),
            new JwtClaimValidator<Object>(JwtClaimNames.EXP, Objects::nonNull),
            new JwtTimestampValidator(),
            new JwtClaimValidator<Object>(JwtClaimNames.ISS, AudienceCheckingJwtDecoder::named),
            new JwtClaimValidator<Object>(JwtClaimNames.SUB, AudienceCheckingJwtDecoder::named));
  }

  @Override
  public Jwt decode(String token) {
    Jwt jwt = delegate.decode(token);
    OAuth2TokenValidatorResult result = validator.validate(jwt);
    if (result.hasErrors()) {
      OAuth2Error first = result.getErrors().iterator().next();
      String description = first.getDescription();
      throw new JwtValidationException(
          description != null ? description : first.getErrorCode(), result.getErrors());
    }
    return jwt;
  }

  /**
   * Whether a claim names someone: a non-blank string. Spring's claim converter turns {@code iss}
   * into a string already; a {@code sub} of another type is rejected, not converted.
   */
  private static boolean named(Object claim) {
    return claim instanceof String name && !name.isBlank();
  }
}
