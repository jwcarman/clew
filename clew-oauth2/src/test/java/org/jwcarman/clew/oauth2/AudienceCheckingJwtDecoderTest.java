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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidationException;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class AudienceCheckingJwtDecoderTest {

  private final JwtDecoder decoder =
      new AudienceCheckingJwtDecoder(Tokens.decoder(), Tokens.RESOURCE);

  private String decodedSubject(JwtClaimsSet.Builder claims) {
    return decoder.decode(Tokens.sign(claims)).getSubject();
  }

  private void assertRejected(JwtClaimsSet.Builder claims, String claim) {
    String token = Tokens.sign(claims);

    assertThatThrownBy(() -> decoder.decode(token))
        .isInstanceOfSatisfying(
            JwtValidationException.class,
            e ->
                assertThat(e.getErrors())
                    .anySatisfy(error -> {
                      assertThat(error.getErrorCode()).isEqualTo(OAuth2ErrorCodes.INVALID_TOKEN);
                      assertThat(error.getDescription()).contains(claim);
                    }));
  }

  @Nested
  class Audience_matching_is_exact_and_list_aware {

    @Test
    void the_resource_as_the_audience_is_accepted() {
      assertThat(decodedSubject(Tokens.valid())).isEqualTo(Tokens.SUBJECT);
    }

    @Test
    void a_list_containing_the_resource_is_accepted() {
      assertThat(
              decodedSubject(
                  Tokens.withAudience(List.of("https://other.example.com", Tokens.RESOURCE))))
          .isEqualTo(Tokens.SUBJECT);
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          Tokens.RESOURCE + "/",
          "HTTPS://MCP.EXAMPLE.COM/mcp",
          "https://mcp.example.com/MCP",
          "https://other.example.com/mcp",
          "https://mcp.example.com"
        })
    void any_other_audience_is_rejected(String audience) {
      assertRejected(Tokens.withAudience(List.of(audience)), "aud");
    }

    @Test
    void a_missing_audience_is_rejected() {
      assertRejected(Tokens.without(JwtClaimNames.AUD), "aud");
    }
  }

  @Nested
  class The_subject {

    @Test
    void a_missing_subject_is_rejected() {
      assertRejected(Tokens.without(JwtClaimNames.SUB), "sub");
    }

    @Test
    void a_subject_that_is_not_a_string_is_rejected_not_thrown() {
      JwtDecoder numericSubject =
          token ->
              Jwt.withTokenValue(token)
                  .header("alg", "RS256")
                  .issuer(Tokens.ISSUER)
                  .audience(List.of(Tokens.RESOURCE))
                  .expiresAt(Instant.now().plus(Duration.ofMinutes(5)))
                  .claim(JwtClaimNames.SUB, 42)
                  .build();
      JwtDecoder checked = new AudienceCheckingJwtDecoder(numericSubject, Tokens.RESOURCE);

      assertThatThrownBy(() -> checked.decode("token"))
          .isInstanceOf(JwtValidationException.class)
          .hasMessageContaining("sub");
    }

    @Test
    void a_blank_subject_is_rejected() {
      assertRejected(Tokens.valid().subject(" "), "sub");
    }
  }

  @Nested
  class The_expiry_and_the_issuer {

    @Test
    void a_missing_expiry_is_rejected() {
      assertRejected(Tokens.without(JwtClaimNames.EXP), "exp");
    }

    @Test
    void a_missing_issuer_is_rejected() {
      assertRejected(Tokens.without(JwtClaimNames.ISS), "iss");
    }

    @Test
    void a_blank_issuer_is_rejected() {
      assertRejected(Tokens.valid().issuer(" "), "iss");
    }
  }

  @Nested
  class The_timestamps_are_checked_whatever_the_delegate_validates {

    private final JwtDecoder lenient =
        new AudienceCheckingJwtDecoder(Tokens.permissiveDecoder(), Tokens.RESOURCE);

    private void assertRejectedByTheTimestamps(JwtClaimsSet.Builder claims) {
      String token = Tokens.sign(claims);

      assertThatThrownBy(() -> lenient.decode(token))
          .isInstanceOf(JwtValidationException.class)
          .hasMessageContaining("Jwt");
    }

    @Test
    void an_expired_token_is_rejected() {
      Instant past = Instant.now().minus(Duration.ofHours(1));

      assertRejectedByTheTimestamps(
          Tokens.valid().issuedAt(past.minus(Duration.ofMinutes(5))).expiresAt(past));
    }

    @Test
    void a_token_not_yet_valid_is_rejected() {
      assertRejectedByTheTimestamps(
          Tokens.valid().notBefore(Instant.now().plus(Duration.ofMinutes(5))));
    }

    @Test
    void a_minute_of_clock_skew_is_allowed() {
      Instant now = Instant.now();
      JwtClaimsSet.Builder claims =
          Tokens.valid()
              .issuedAt(now.minus(Duration.ofMinutes(5)))
              .expiresAt(now.minus(Duration.ofSeconds(30)))
              .notBefore(now.plus(Duration.ofSeconds(30)));

      assertThat(lenient.decode(Tokens.sign(claims)).getSubject()).isEqualTo(Tokens.SUBJECT);
    }
  }

  @Nested
  class The_delegates_validators_still_run {

    @Test
    void an_expired_token_is_rejected() {
      Instant past = Instant.now().minus(Duration.ofHours(1));
      JwtClaimsSet.Builder claims =
          Tokens.valid().issuedAt(past.minus(Duration.ofMinutes(5))).expiresAt(past);

      String token = Tokens.sign(claims);

      assertThatThrownBy(() -> decoder.decode(token))
          .isInstanceOf(JwtValidationException.class)
          .hasMessageContaining("expired");
    }

    @Test
    void a_bad_signature_is_rejected() {
      String token = Tokens.signWithAnotherKey(Tokens.valid());

      assertThatThrownBy(() -> decoder.decode(token)).isInstanceOf(BadJwtException.class);
    }
  }
}
