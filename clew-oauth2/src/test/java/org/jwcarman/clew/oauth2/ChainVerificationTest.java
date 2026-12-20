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

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.web.DefaultSecurityFilterChain;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.AnyRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

/** {@link ClewOAuth2Configurer#verify} on chains it was never applied to. */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ChainVerificationTest {

  private static final String FIX = "http.with(clewOAuth2Configurer, withDefaults())";

  private final ClewOAuth2Configurer configurer =
      new ClewOAuth2Configurer(
          new ClewOAuth2Settings(
              Tokens.RESOURCE, List.of(Tokens.ISSUER), List.of(), List.of(), "/api/mcp"),
          Tokens.decoder());

  private void assertFails(List<SecurityFilterChain> chains, String reason) {
    assertFails(chains, null, reason);
  }

  private void assertFails(
      List<SecurityFilterChain> chains, ServletContext servletContext, String reason) {
    assertThatThrownBy(() -> configurer.verify(chains, servletContext))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining(reason)
        .hasMessageContaining("/api/mcp")
        .hasMessageContaining(FIX);
  }

  private static ServletContext servletContext(String contextPath) {
    MockServletContext servletContext = new MockServletContext();
    servletContext.setContextPath(contextPath);
    return servletContext;
  }

  @Nested
  class Startup_fails {

    @Test
    void with_no_chain_at_all() {
      assertFails(List.of(), "No SecurityFilterChain matches");
    }

    @Test
    void when_no_chain_matches_the_mcp_path() {
      List<SecurityFilterChain> chains =
          List.of(
              new DefaultSecurityFilterChain(
                  PathPatternRequestMatcher.withDefaults().matcher("/other/**")));

      assertFails(chains, "No SecurityFilterChain matches");
    }

    @Test
    void when_the_matching_chain_does_not_apply_the_configurer() {
      List<SecurityFilterChain> chains =
          List.of(
              new DefaultSecurityFilterChain(
                  PathPatternRequestMatcher.withDefaults().matcher("/api/**")));

      assertFails(chains, "does not apply ClewOAuth2Configurer");
    }

    @Test
    void when_an_earlier_chain_takes_the_mcp_path() {
      List<SecurityFilterChain> chains =
          List.of(new DefaultSecurityFilterChain(AnyRequestMatcher.INSTANCE));

      assertFails(chains, "does not apply ClewOAuth2Configurer");
    }

    @Test
    void when_only_a_chain_for_the_context_path_matches() {
      List<SecurityFilterChain> chains =
          List.of(
              new DefaultSecurityFilterChain(
                  PathPatternRequestMatcher.withDefaults().matcher("/app/**")));

      assertFails(chains, servletContext("/app"), "No SecurityFilterChain matches");
    }

    @Test
    void when_the_chain_for_the_path_inside_the_context_does_not_apply_the_configurer() {
      List<SecurityFilterChain> chains =
          List.of(
              new DefaultSecurityFilterChain(
                  PathPatternRequestMatcher.withDefaults().matcher("/api/**")));

      assertFails(chains, servletContext("/app"), "does not apply ClewOAuth2Configurer");
    }

    @Test
    void when_a_chain_cannot_tell_whether_it_matches() {
      List<SecurityFilterChain> chains =
          List.of(
              new DefaultSecurityFilterChain(
                  // a dry run has no remote address: Spring's probe request refuses the call
                  request -> request.getRemoteAddr() != null));

      assertThatThrownBy(() -> configurer.verify(chains, null))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("number 1")
          .hasMessageContaining("could not be evaluated")
          .hasMessageContaining("UnsupportedOperationException")
          .hasMessageContaining("order the chain that applies it ahead");
    }
  }

  private static SecurityFilterChain guarded(RequestMatcher matcher) {
    return new DefaultSecurityFilterChain(
        matcher, new McpAuthenticationFilter("/api/mcp", (request, response, failure) -> {}));
  }

  private static boolean endsWithSlash(HttpServletRequest request) {
    return request.getRequestURI().endsWith("/");
  }

  @Nested
  class Startup_succeeds {

    @Test
    void when_the_matching_chain_holds_the_filter_for_the_path() {
      assertThatCode(() -> configurer.verify(List.of(guarded(AnyRequestMatcher.INSTANCE)), null))
          .doesNotThrowAnyException();
    }
  }

  @Nested
  class Both_paths_are_checked {

    @Test
    void the_path_without_a_trailing_slash_must_be_guarded() {
      List<SecurityFilterChain> chains = List.of(guarded(ChainVerificationTest::endsWithSlash));

      assertFails(chains, "No SecurityFilterChain matches");
    }

    @Test
    void the_path_with_a_trailing_slash_must_be_guarded() {
      List<SecurityFilterChain> chains =
          List.of(
              new DefaultSecurityFilterChain(ChainVerificationTest::endsWithSlash),
              guarded(AnyRequestMatcher.INSTANCE));

      assertFails(chains, "does not apply ClewOAuth2Configurer");
    }
  }
}
