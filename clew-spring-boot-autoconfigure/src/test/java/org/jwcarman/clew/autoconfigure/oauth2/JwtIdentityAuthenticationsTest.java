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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.autoconfigure.ClewEngineAutoConfiguration;
import org.jwcarman.clew.autoconfigure.ClewTestRunners;
import org.jwcarman.clew.autoconfigure.http.ClewHttpAutoConfiguration;
import org.jwcarman.clew.autoconfigure.security.ClewMethodSecurityAutoConfiguration;
import org.jwcarman.clew.autoconfigure.security.IdentityAuthentications;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;

/** Rebuilding a caller read from a JWT, and its registration by clew-oauth2. */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class JwtIdentityAuthenticationsTest {

  private static final String ISSUER = "https://issuer.example.com/realms/clew";

  /** The factor authority Spring's converter gives every bearer token, as for a live request. */
  private static final String BEARER = "FACTOR_BEARER";

  private static JwtAuthenticationConverter rolesConverter() {
    JwtGrantedAuthoritiesConverter authorities = new JwtGrantedAuthoritiesConverter();
    authorities.setAuthoritiesClaimName("roles");
    authorities.setAuthorityPrefix("ROLE_");
    JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
    converter.setJwtGrantedAuthoritiesConverter(authorities);
    return converter;
  }

  private static ClewIdentity identity(Map<String, Object> claims) {
    return new ClewIdentity(ISSUER, "alice-sub", claims);
  }

  private static List<String> authorities(Authentication authentication) {
    return AuthorityUtils.authorityListToSet(authentication.getAuthorities()).stream()
        .sorted()
        .toList();
  }

  @Nested
  class Rebuild {

    @Test
    void issuer_identity_rebuilds_through_the_apps_jwt_converter() {
      IdentityAuthentications identities = new JwtIdentityAuthentications(rolesConverter());

      Authentication rebuilt =
          identities.rebuild(
              identity(Map.of("roles", List.of("admin", "user"), "preferred_username", "alice")));

      assertThat(rebuilt).isInstanceOf(JwtAuthenticationToken.class);
      assertThat(rebuilt.isAuthenticated()).isTrue();
      assertThat(rebuilt.getName()).isEqualTo("alice-sub");
      assertThat(authorities(rebuilt)).containsExactly(BEARER, "ROLE_admin", "ROLE_user");
      Jwt jwt = ((JwtAuthenticationToken) rebuilt).getToken();
      assertThat(jwt.getTokenValue()).isEqualTo(JwtIdentityAuthentications.TOKEN_VALUE);
      assertThat(jwt.getHeaders()).containsExactly(Map.entry("alg", "none"));
      assertThat(jwt.getClaimAsString("iss")).isEqualTo(ISSUER);
      assertThat(jwt.getSubject()).isEqualTo("alice-sub");
      assertThat(jwt.getClaimAsString("preferred_username")).isEqualTo("alice");
    }

    @Test
    void spring_s_default_converter_reads_scope() {
      IdentityAuthentications identities =
          new JwtIdentityAuthentications(new JwtAuthenticationConverter());

      Authentication rebuilt = identities.rebuild(identity(Map.of("scope", "read admin")));

      assertThat(authorities(rebuilt)).containsExactly(BEARER, "SCOPE_admin", "SCOPE_read");
    }

    @Test
    void the_identity_s_own_issuer_and_subject_win_over_claims_of_those_names() {
      IdentityAuthentications identities =
          new JwtIdentityAuthentications(new JwtAuthenticationConverter());

      Authentication rebuilt =
          identities.rebuild(identity(Map.of("sub", "mallory", "iss", "https://evil.example")));

      Jwt jwt = ((JwtAuthenticationToken) rebuilt).getToken();
      assertThat(rebuilt.getName()).isEqualTo("alice-sub");
      assertThat(jwt.getClaimAsString("iss")).isEqualTo(ISSUER);
    }

    @Test
    void time_claims_become_instants_again() {
      IdentityAuthentications identities =
          new JwtIdentityAuthentications(new JwtAuthenticationConverter());

      Authentication rebuilt =
          identities.rebuild(
              identity(Map.of("iat", 1_000L, "exp", 2_000.5, "nbf", "not a number")));

      Jwt jwt = ((JwtAuthenticationToken) rebuilt).getToken();
      assertThat(jwt.getIssuedAt()).isEqualTo(Instant.ofEpochSecond(1_000));
      assertThat(jwt.getExpiresAt()).isEqualTo(Instant.ofEpochSecond(2_000));
      assertThat(jwt.hasClaim("nbf")).isFalse();
    }

    @Test
    void issuer_less_identity_rebuilds_without_authorities() {
      IdentityAuthentications identities = new JwtIdentityAuthentications(rolesConverter());

      Authentication rebuilt = identities.rebuild(new ClewIdentity(null, "bob", Map.of()));

      assertThat(rebuilt).isInstanceOf(UsernamePasswordAuthenticationToken.class);
      assertThat(rebuilt.getName()).isEqualTo("bob");
      assertThat(rebuilt.getAuthorities()).isEmpty();
    }

    @Test
    void anonymous_rebuilds_to_anonymous_token() {
      IdentityAuthentications identities = new JwtIdentityAuthentications(rolesConverter());

      assertThat(identities.rebuild(ClewIdentity.ANONYMOUS))
          .isInstanceOf(AnonymousAuthenticationToken.class);
    }

    @Test
    void a_converter_that_returns_nothing_fails() {
      IdentityAuthentications identities = new JwtIdentityAuthentications(_ -> null);
      ClewIdentity alice = identity(Map.of());

      assertThatThrownBy(() -> identities.rebuild(alice))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("converter");
    }
  }

  @Nested
  class Registration {

    private final WebApplicationContextRunner web =
        ClewTestRunners.webApplicationContext()
            .withConfiguration(
                AutoConfigurations.of(
                    ClewEngineAutoConfiguration.class,
                    ClewHttpAutoConfiguration.class,
                    ClewOAuth2AutoConfiguration.class,
                    ClewMethodSecurityAutoConfiguration.class,
                    ServletWebSecurityAutoConfiguration.class,
                    DispatcherServletAutoConfiguration.class,
                    WebMvcAutoConfiguration.class))
            .withUserConfiguration(Decoder.class)
            .withPropertyValues(
                "clew.oauth2.resource=https://mcp.example.com/mcp",
                "clew.oauth2.authorization-servers=" + ISSUER);

    @Test
    void clew_oauth2_supplies_the_jwt_rebuild() {
      web.run(context -> {
        assertThat(context).hasNotFailed().hasSingleBean(IdentityAuthentications.class);
        assertThat(context.getBean("clewIdentityAuthentications"))
            .isInstanceOf(JwtIdentityAuthentications.class);
      });
    }

    @Test
    void the_apps_converter_bean_is_used() {
      web.withUserConfiguration(Converter.class)
          .run(context -> {
            Authentication rebuilt =
                context
                    .getBean(IdentityAuthentications.class)
                    .rebuild(identity(Map.of("roles", List.of("admin"))));

            assertThat(authorities(rebuilt)).containsExactly(BEARER, "ROLE_admin");
          });
    }

    @Test
    void an_application_identities_bean_wins() {
      web.withUserConfiguration(OwnIdentities.class)
          .run(context -> {
            assertThat(context)
                .hasNotFailed()
                .hasSingleBean(IdentityAuthentications.class)
                .hasBean("ownIdentities");
          });
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class Decoder {
    @Bean
    JwtDecoder jwtDecoder() throws NoSuchAlgorithmException {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
      generator.initialize(2048);
      return NimbusJwtDecoder.withPublicKey((RSAPublicKey) generator.generateKeyPair().getPublic())
          .build();
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class Converter {
    @Bean
    JwtAuthenticationConverter jwtAuthenticationConverter() {
      return rolesConverter();
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class OwnIdentities {
    @Bean
    IdentityAuthentications ownIdentities() {
      return identity ->
          UsernamePasswordAuthenticationToken.authenticated(identity.subject(), null, List.of());
    }
  }
}
