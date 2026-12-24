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
import static org.assertj.core.api.Assertions.entry;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewClaims;
import org.jwcarman.clew.api.ClewIdentity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class JwtIdentityResolverTest {

  private static final String ISSUER = "https://issuer.example.com";

  private static MockHttpServletRequest requestWith(Consumer<Jwt.Builder> claims) {
    Jwt.Builder builder = Jwt.withTokenValue("token").header("alg", "RS256").subject("alice");
    claims.accept(builder);
    MockHttpServletRequest request = new MockHttpServletRequest();
    request.setUserPrincipal(new JwtAuthenticationToken(builder.build()));
    return request;
  }

  @AfterEach
  void clearTheSecurityContext() {
    SecurityContextHolder.clearContext();
  }

  /**
   * The identity of a request with no user principal, whose security context holds {@code auth}.
   */
  private static ClewIdentity resolveFromTheContext(Authentication authentication) {
    SecurityContextHolder.getContext().setAuthentication(authentication);
    return new JwtIdentityResolver(List.of("email")).resolve(new MockHttpServletRequest());
  }

  private static Map<String, Object> claims(
      List<String> identityClaims, Consumer<Jwt.Builder> claims) {
    return new JwtIdentityResolver(identityClaims).resolve(requestWith(claims)).claims().asMap();
  }

  @Nested
  class Credential_expiry {

    private final Instant expiry = Instant.parse("2026-01-01T00:05:00Z");
    private final JwtIdentityResolver resolver = new JwtIdentityResolver(List.of());

    @Test
    void is_that_of_the_token() {
      assertThat(resolver.credentialExpiry(requestWith(jwt -> jwt.expiresAt(expiry))))
          .contains(expiry);
    }

    @Test
    void is_found_through_the_security_context_too() {
      Jwt jwt = Jwt.withTokenValue("token").header("alg", "RS256").expiresAt(expiry).build();
      SecurityContextHolder.getContext()
          .setAuthentication(new JwtAuthenticationToken(jwt, AuthorityUtils.NO_AUTHORITIES));

      assertThat(resolver.credentialExpiry(new MockHttpServletRequest())).contains(expiry);
    }

    @Test
    void is_empty_for_a_token_without_one() {
      assertThat(resolver.credentialExpiry(requestWith(_ -> {}))).isEmpty();
    }

    @Test
    void is_empty_without_a_token() {
      MockHttpServletRequest request = new MockHttpServletRequest();
      assertThat(resolver.credentialExpiry(request)).isEmpty();

      request.setUserPrincipal(() -> "bob");
      assertThat(resolver.credentialExpiry(request)).isEmpty();
    }
  }

  @Nested
  class Without_a_token {

    @Test
    void no_principal_is_anonymous() {
      assertThat(new JwtIdentityResolver(List.of()).resolve(new MockHttpServletRequest()))
          .isSameAs(ClewIdentity.ANONYMOUS);
    }

    @Test
    void another_principal_is_its_name_with_no_issuer() {
      MockHttpServletRequest request = new MockHttpServletRequest();
      request.setUserPrincipal(() -> "bob");

      assertThat(new JwtIdentityResolver(List.of("email")).resolve(request))
          .isEqualTo(new ClewIdentity(null, "bob", ClewClaims.NONE));
    }
  }

  @Nested
  class Without_a_user_principal {

    @Test
    void a_token_in_the_security_context_is_the_caller() {
      Jwt jwt =
          Jwt.withTokenValue("token")
              .header("alg", "RS256")
              .issuer(ISSUER)
              .subject("alice")
              .claim("email", "a@example.com")
              .build();

      assertThat(
              resolveFromTheContext(new JwtAuthenticationToken(jwt, AuthorityUtils.NO_AUTHORITIES)))
          .isEqualTo(
              new ClewIdentity(ISSUER, "alice", ClewClaims.of(Map.of("email", "a@example.com"))));
    }

    @Test
    void another_authentication_in_the_security_context_is_its_name() {
      Authentication login =
          UsernamePasswordAuthenticationToken.authenticated(
              "bob", "n/a", AuthorityUtils.createAuthorityList("ROLE_USER"));

      assertThat(resolveFromTheContext(login))
          .isEqualTo(new ClewIdentity(null, "bob", ClewClaims.NONE));
    }

    @Test
    void an_anonymous_authentication_is_anonymous() {
      Authentication anonymous =
          new AnonymousAuthenticationToken(
              "key", "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS"));

      assertThat(resolveFromTheContext(anonymous)).isSameAs(ClewIdentity.ANONYMOUS);
    }

    @Test
    void an_unauthenticated_token_is_anonymous() {
      Authentication pending = UsernamePasswordAuthenticationToken.unauthenticated("eve", "pw");

      assertThat(resolveFromTheContext(pending)).isSameAs(ClewIdentity.ANONYMOUS);
    }
  }

  @Nested
  class With_a_token {

    @Test
    void the_issuer_and_subject_are_the_tokens() {
      ClewIdentity identity =
          new JwtIdentityResolver(List.of()).resolve(requestWith(jwt -> jwt.issuer(ISSUER)));

      assertThat(identity).isEqualTo(new ClewIdentity(ISSUER, "alice", ClewClaims.NONE));
      assertThat(identity.key()).isEqualTo("[\"" + ISSUER + "\",\"alice\"]");
    }

    @Test
    void a_token_without_an_issuer_has_none() {
      assertThat(new JwtIdentityResolver(List.of()).resolve(requestWith(jwt -> {})).issuer())
          .isNull();
    }

    @Test
    void only_the_configured_claims_are_copied() {
      assertThat(
              claims(
                  List.of("email", "absent"),
                  jwt -> jwt.claim("email", "a@example.com").claim("secret", "s")))
          .containsExactly(entry("email", "a@example.com"));
    }

    @Test
    void no_configured_claims_copies_none() {
      assertThat(claims(List.of(), jwt -> jwt.claim("email", "a@example.com"))).isEmpty();
    }

    @Test
    void the_configured_names_are_copied() {
      List<String> names = new ArrayList<>(List.of("email"));
      JwtIdentityResolver resolver = new JwtIdentityResolver(names);
      names.add("secret");

      assertThat(
              resolver
                  .resolve(requestWith(jwt -> jwt.claim("email", "e").claim("secret", "s")))
                  .claims())
          .isEqualTo(ClewClaims.of(Map.of("email", "e")));
    }
  }

  @Nested
  class Claim_kinds {

    @Test
    void strings_and_booleans_stay() {
      assertThat(claims(List.of("s", "b"), jwt -> jwt.claim("s", "text").claim("b", Boolean.TRUE)))
          .containsOnly(entry("s", "text"), entry("b", true));
    }

    @Test
    void integral_numbers_are_longs() {
      assertThat(
              claims(
                  List.of("i", "l", "small", "short"),
                  jwt ->
                      jwt.claim("i", 7)
                          .claim("l", 8L)
                          .claim("small", BigInteger.TEN)
                          .claim("short", (short) 3)))
          .containsOnly(entry("i", 7L), entry("l", 8L), entry("small", 10L), entry("short", 3L));
    }

    @Test
    void an_integer_claim_beyond_long_is_left_out() {
      BigInteger huge = BigInteger.valueOf(Long.MAX_VALUE).add(BigInteger.ONE);

      assertThat(claims(List.of("n", "s"), jwt -> jwt.claim("n", huge).claim("s", "kept")))
          .containsOnly(entry("s", "kept"));
    }

    @Test
    void fractions_are_doubles() {
      assertThat(
              claims(
                  List.of("d", "f", "big"),
                  jwt ->
                      jwt.claim("d", 1.5d).claim("f", 2.5f).claim("big", new BigDecimal("3.25"))))
          .containsOnly(entry("d", 1.5d), entry("f", 2.5d), entry("big", 3.25d));
    }

    @Test
    void instants_are_epoch_seconds() {
      Instant exp = Instant.parse("2026-12-18T10:15:30.789Z");

      assertThat(claims(List.of("exp"), jwt -> jwt.expiresAt(exp)))
          .containsOnly(entry("exp", exp.getEpochSecond()));
    }

    @Test
    void collections_of_strings_are_lists() {
      assertThat(
              claims(
                  List.of("roles", "groups"),
                  jwt ->
                      jwt.claim("roles", List.of("a", "b"))
                          .claim("groups", new LinkedHashSet<>(List.of("g1", "g2")))))
          .containsOnly(entry("roles", List.of("a", "b")), entry("groups", List.of("g1", "g2")));
    }

    @Test
    void other_shapes_are_dropped() {
      assertThat(
              claims(
                  List.of("map", "mixed", "nulls", "object"),
                  jwt ->
                      jwt.claim("map", Map.of("k", "v"))
                          .claim("mixed", List.of("a", 1))
                          .claim("nulls", Arrays.asList("a", null))
                          .claim("object", new Object())))
          .isEmpty();
    }

    @Test
    void non_finite_numbers_are_dropped() {
      assertThat(
              claims(
                  List.of("nan", "inf"),
                  jwt -> jwt.claim("nan", Double.NaN).claim("inf", Float.POSITIVE_INFINITY)))
          .isEmpty();
    }

    @Test
    void null_claims_are_dropped() {
      assertThat(claims(List.of("gone"), jwt -> jwt.claims(map -> map.put("gone", null))))
          .isEmpty();
    }
  }
}
