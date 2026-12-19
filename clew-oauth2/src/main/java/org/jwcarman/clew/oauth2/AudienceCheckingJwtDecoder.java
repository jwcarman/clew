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
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtAudienceValidator;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidationException;

/**
 * A {@link JwtDecoder} that adds two checks to whichever decoder the application has: the token's
 * {@code aud} must contain this server's resource identifier exactly (RFC 8707), and it must have a
 * non-blank {@code sub}, which the caller's identity needs.
 *
 * <p>The delegate decodes first, so its own checks (signature, {@code exp}, {@code nbf}, {@code
 * iss} and whatever else it validates) all still run; these two come in addition, never instead.
 * They are added around the decoder rather than to its validator because a built {@code
 * NimbusJwtDecoder} cannot hand its validator out, so setting a new one would drop the old.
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
            new JwtClaimValidator<String>(JwtClaimNames.SUB, sub -> !sub.isBlank()));
  }

  @Override
  public Jwt decode(String token) {
    Jwt jwt = delegate.decode(token);
    OAuth2TokenValidatorResult result = validator.validate(jwt);
    if (result.hasErrors()) {
      throw new JwtValidationException(
          result.getErrors().iterator().next().getDescription(), result.getErrors());
    }
    return jwt;
  }
}
