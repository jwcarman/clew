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

import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.BearerTokenErrors;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.csrf.MissingCsrfTokenException;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ScopeChallengeTest {

  private static final String METADATA =
      "resource_metadata=\"http://localhost/.well-known/oauth-protected-resource/mcp\"";

  private final MockHttpServletRequest request = new MockHttpServletRequest("POST", "/mcp");
  private final MockHttpServletResponse response = new MockHttpServletResponse();

  private String challenge() {
    return response.getHeader("WWW-Authenticate");
  }

  @Nested
  class The_401 {

    @Test
    void names_the_path_suffixed_metadata_then_the_scopes() {
      new ScopeChallenge(List.of("a", "b"), "/mcp")
          .commence(request, response, new InsufficientAuthenticationException("none"));

      assertThat(response.getStatus()).isEqualTo(401);
      assertThat(challenge()).isEqualTo("Bearer " + METADATA + ", scope=\"a b\"");
    }

    @Test
    void has_no_scope_without_configured_scopes() {
      new ScopeChallenge(List.of(), "/mcp")
          .commence(request, response, new InsufficientAuthenticationException("none"));

      assertThat(challenge()).isEqualTo("Bearer " + METADATA);
    }

    @Test
    void keeps_the_context_path() {
      request.setContextPath("/app");
      request.setRequestURI("/app/mcp");

      new ScopeChallenge(List.of(), "/mcp")
          .commence(request, response, new InsufficientAuthenticationException("none"));

      assertThat(challenge())
          .isEqualTo(
              "Bearer resource_metadata=\"http://localhost/app/.well-known/oauth-protected-resource/mcp\"");
    }

    @Test
    void keeps_a_scope_spring_already_named() {
      new ScopeChallenge(List.of("a"), "/mcp")
          .commence(
              request,
              response,
              new OAuth2AuthenticationException(BearerTokenErrors.insufficientScope("more", "x")));

      assertThat(challenge()).contains("scope=\"x\"").doesNotContain("scope=\"a\"");
    }
  }

  @Nested
  class The_403 {

    @Test
    void is_insufficient_scope_with_metadata_and_scopes() throws Exception {
      request.setUserPrincipal(
          new JwtAuthenticationToken(
              Jwt.withTokenValue("t").header("alg", "RS256").subject("alice").build()));

      new ScopeChallenge(List.of("a"), "/mcp")
          .handle(request, response, new AccessDeniedException("denied"));

      assertThat(response.getStatus()).isEqualTo(403);
      assertThat(challenge())
          .startsWith("Bearer error=\"insufficient_scope\"")
          .endsWith(", " + METADATA + ", scope=\"a\"");
    }

    @Test
    void without_a_token_still_names_metadata_and_scopes() throws Exception {
      new ScopeChallenge(List.of("a"), "/mcp")
          .handle(request, response, new AccessDeniedException("denied"));

      assertThat(challenge()).isEqualTo("Bearer " + METADATA + ", scope=\"a\"");
    }

    @Test
    void a_csrf_failure_is_left_alone() throws Exception {
      new ScopeChallenge(List.of("a"), "/mcp")
          .handle(request, response, new MissingCsrfTokenException("t"));

      assertThat(response.getStatus()).isEqualTo(403);
      assertThat(challenge()).isNull();
    }
  }
}
