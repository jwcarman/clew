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

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.BearerTokenErrors;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.csrf.MissingCsrfTokenException;
import org.springframework.web.filter.ForwardedHeaderFilter;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ScopeChallengeTest {

  private static final String RESOURCE = "https://mcp.example.com/mcp";
  private static final String METADATA =
      "resource_metadata=\"https://mcp.example.com/.well-known/oauth-protected-resource/mcp\"";

  private final MockServletContext servletContext = new MockServletContext();
  private final MockHttpServletRequest request =
      new MockHttpServletRequest(servletContext, "POST", "/mcp");
  private final MockHttpServletResponse response = new MockHttpServletResponse();

  private String challenge() {
    return response.getHeader("WWW-Authenticate");
  }

  private void commence(List<String> scopes, String resource) {
    new ScopeChallenge(scopes, resource, "/mcp")
        .commence(request, response, new InsufficientAuthenticationException("none"));
  }

  @Nested
  class The_401 {

    @Test
    void names_the_resources_metadata_then_the_scopes() {
      commence(List.of("a", "b"), RESOURCE);

      assertThat(response.getStatus()).isEqualTo(401);
      assertThat(challenge()).isEqualTo("Bearer " + METADATA + ", scope=\"a b\"");
    }

    @Test
    void has_no_scope_without_configured_scopes() {
      commence(List.of(), RESOURCE);

      assertThat(challenge()).isEqualTo("Bearer " + METADATA);
    }

    @Test
    void ignores_the_requests_host() {
      request.setServerName("internal.example");
      request.setServerPort(8080);
      request.addHeader("Host", "attacker.example");

      commence(List.of(), RESOURCE);

      assertThat(challenge()).isEqualTo("Bearer " + METADATA);
    }

    @ParameterizedTest
    @CsvSource({
      "https://mcp.example.com, https://mcp.example.com/.well-known/oauth-protected-resource",
      "https://mcp.example.com/, https://mcp.example.com/.well-known/oauth-protected-resource",
      "https://mcp.example.com:8443/a/b, https://mcp.example.com:8443/.well-known/oauth-protected-resource/a/b",
      "https://mcp.example.com/mcp?t=1, https://mcp.example.com/.well-known/oauth-protected-resource/mcp?t=1",
      "http://localhost:8080/mcp, http://localhost:8080/.well-known/oauth-protected-resource/mcp"
    })
    void inserts_the_well_known_segment_after_the_host(String resource, String metadata) {
      commence(List.of(), resource);

      assertThat(challenge()).isEqualTo("Bearer resource_metadata=\"" + metadata + "\"");
    }

    @Test
    void points_under_a_context_path_where_the_app_serves_it() {
      servletContext.setContextPath("/app");
      request.setContextPath("/app");
      request.setRequestURI("/app/mcp");
      request.setServerName("internal.example");

      commence(List.of(), "https://mcp.example.com:8443/mcp");

      assertThat(challenge())
          .isEqualTo(
              "Bearer resource_metadata=\"https://mcp.example.com:8443/app/.well-known/oauth-protected-resource/mcp\"");
    }

    @Test
    void ignores_a_forwarded_prefix() throws Exception {
      servletContext.setContextPath("/app");
      request.setContextPath("/app");
      request.setRequestURI("/app/mcp");
      request.addHeader("X-Forwarded-Prefix", "/x\"y");
      ForwardedHeaderFilter forwarded = new ForwardedHeaderFilter(false);
      forwarded.setUseForwardedPrefix(true);
      ScopeChallenge challenge = new ScopeChallenge(List.of(), RESOURCE, "/mcp");

      forwarded.doFilter(
          request,
          response,
          (forwardedRequest, forwardedResponse) ->
              challenge.commence(
                  (HttpServletRequest) forwardedRequest,
                  (HttpServletResponse) forwardedResponse,
                  new InsufficientAuthenticationException("none")));

      assertThat(challenge())
          .isEqualTo(
              "Bearer resource_metadata=\"https://mcp.example.com/app/.well-known/oauth-protected-resource/mcp\"");
    }

    @Test
    void keeps_a_scope_spring_already_named() {
      new ScopeChallenge(List.of("a"), RESOURCE, "/mcp")
          .commence(
              request,
              response,
              new OAuth2AuthenticationException(BearerTokenErrors.insufficientScope("more", "x")));

      assertThat(challenge()).contains("scope=\"x\"").doesNotContain("scope=\"a\"");
    }

    @Test
    void adds_its_scope_whatever_the_error_description_says() {
      new ScopeChallenge(List.of("a"), RESOURCE, "/mcp")
          .commence(request, response, new InvalidBearerTokenException("bad, scope=\"x\""));

      assertThat(challenge()).endsWith(", scope=\"a\"");
    }
  }

  @Nested
  class The_403 {

    @Test
    void is_insufficient_scope_with_metadata_and_scopes() throws Exception {
      request.setUserPrincipal(
          new JwtAuthenticationToken(
              Jwt.withTokenValue("t").header("alg", "RS256").subject("alice").build()));

      new ScopeChallenge(List.of("a"), RESOURCE, "/mcp")
          .handle(request, response, new AccessDeniedException("denied"));

      assertThat(response.getStatus()).isEqualTo(403);
      assertThat(challenge())
          .startsWith("Bearer error=\"insufficient_scope\"")
          .endsWith(", " + METADATA + ", scope=\"a\"");
    }

    @Test
    void under_a_context_path_names_the_served_metadata() throws Exception {
      servletContext.setContextPath("/app");
      request.setContextPath("/app");
      request.setRequestURI("/app/mcp");

      new ScopeChallenge(List.of(), RESOURCE, "/mcp")
          .handle(request, response, new AccessDeniedException("denied"));

      assertThat(challenge())
          .isEqualTo(
              "Bearer resource_metadata=\"https://mcp.example.com/app/.well-known/oauth-protected-resource/mcp\"");
    }

    @Test
    void without_a_token_still_names_metadata_and_scopes() throws Exception {
      new ScopeChallenge(List.of("a"), RESOURCE, "/mcp")
          .handle(request, response, new AccessDeniedException("denied"));

      assertThat(challenge()).isEqualTo("Bearer " + METADATA + ", scope=\"a\"");
    }

    @Test
    void a_csrf_failure_is_left_alone() throws Exception {
      new ScopeChallenge(List.of("a"), RESOURCE, "/mcp")
          .handle(request, response, new MissingCsrfTokenException("t"));

      assertThat(response.getStatus()).isEqualTo(403);
      assertThat(challenge()).isNull();
    }
  }
}
