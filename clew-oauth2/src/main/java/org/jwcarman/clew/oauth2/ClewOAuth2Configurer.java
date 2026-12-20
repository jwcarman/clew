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

import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.OAuth2ProtectedResourceMetadata;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;

/**
 * Makes a Spring Security filter chain an OAuth2 resource server for clew's MCP endpoint, as the
 * MCP 2026-07-28 authorization spec requires of a server. Apply it to the application's chain:
 *
 * <pre>{@code
 * http.with(clewOAuth2Configurer, withDefaults())
 *     .authorizeHttpRequests(authorize -> authorize.anyRequest().authenticated());
 * }</pre>
 *
 * <p>It configures Spring Security's own resource server ({@code oauth2ResourceServer}), and only
 * fills in what MCP asks for beyond Spring's defaults:
 *
 * <ul>
 *   <li><strong>JWT validation</strong>: the application's {@link JwtDecoder}, with its own checks,
 *       plus an audience check: {@code aud} must contain {@link ClewOAuth2Settings#resource()}
 *       exactly. A token must also have an {@code exp}, and an {@code iss} and {@code sub} that are
 *       non-blank strings, and be within its {@code exp} and {@code nbf} (60 seconds of skew),
 *       which clew checks itself, so that a decoder whose own validator replaced Spring's defaults
 *       cannot accept an expired token. Which issuers to trust is the decoder's business: Spring
 *       checks {@code iss} against the application's {@code issuer-uri} when it has one. A failure
 *       is 401 {@code invalid_token}.
 *   <li><strong>Protected resource metadata</strong> (RFC 9728), from Spring's metadata filter, at
 *       {@code /.well-known/oauth-protected-resource} and at the same URL suffixed with the MCP
 *       path, such as {@code /.well-known/oauth-protected-resource/mcp}: {@code resource}, {@code
 *       authorization_servers}, {@code scopes_supported} (when there are scopes), {@code
 *       bearer_methods_supported: ["header"]} and {@code
 *       tls_client_certificate_bound_access_tokens: false}, since clew does not check
 *       certificate-bound tokens.
 *   <li><strong>Challenges</strong>: 401 names the resource's metadata URL in {@code
 *       resource_metadata} and the configured scopes in {@code scope}; 403 is {@code
 *       insufficient_scope}, with the same two. The metadata URL is built from {@link
 *       ClewOAuth2Settings#resource()} as RFC 9728 §3.1 says, as in {@code
 *       https://host/.well-known/oauth-protected-resource/mcp}. Under a servlet context path it
 *       points where the application serves the metadata instead, as in {@code
 *       https://host/app/.well-known/oauth-protected-resource/mcp}; a client that builds the §3.1
 *       URL itself then needs a proxy that maps it there. Scheme, host and port always come from
 *       the resource, never from the request.
 *   <li><strong>Header tokens only</strong>: Spring's default token resolver reads the {@code
 *       Authorization} header and never the query string or a form body, so a token there alone
 *       leaves the request unauthenticated.
 * </ul>
 *
 * <p>The configurer leaves CSRF protection as the chain has it. Spring exempts requests that carry
 * a bearer token, but a {@code POST} with none fails CSRF with a plain 403 before it can get the
 * 401 challenge, so a chain with CSRF protection should exempt the MCP path, as in {@code csrf(csrf
 * -> csrf.ignoringRequestMatchers("/mcp"))}. The configurer does not do it itself: configuring CSRF
 * from here would turn it back on in a chain that turned it off.
 *
 * <p>The MCP path requires authentication whatever the chain's own authorization rules say: the
 * configurer adds a filter, after every authentication filter, that gives an anonymous request to
 * that path, or to any path below it such as {@code /mcp/}, the 401 challenge, so {@code
 * permitAll()}, no rules at all, or a later filter that maps {@code /mcp/} onto the endpoint
 * (Spring's {@code UrlHandlerFilter}) cannot open it. The filter asks only that the request is
 * authenticated: session login, HTTP Basic or remember-me on the same chain pass it too, and give
 * an identity with no issuer. A chain for the MCP path that is stateless and takes bearer tokens
 * only is the one to use; with session login, the CSRF exemption below leans on the transport's
 * required headers and JSON content type. A chain that does not apply the configurer still leaves
 * the endpoint open; {@link #verify(List, ServletContext)} checks, once the chains are built, that
 * the chain serving the MCP path, and the one serving it with a trailing {@code /}, holds that
 * filter, and clew's auto-configuration runs it at startup. Any instance counts, the bean or one
 * the application builds.
 *
 * <p>Which calls need which scopes is the application's decision, made in its own authorization
 * rules; clew only advertises the scopes. Opaque tokens are not supported.
 */
public final class ClewOAuth2Configurer
    extends AbstractHttpConfigurer<ClewOAuth2Configurer, HttpSecurity> {

  private static final String FIX = "http.with(clewOAuth2Configurer, withDefaults())";

  private final ClewOAuth2Settings settings;
  private final JwtDecoder decoder;

  private final ScopeChallenge challenge;

  /**
   * Creates the configurer.
   *
   * @param settings the resource server's settings
   * @param decoder the application's JWT decoder, which checks signatures and whatever else it is
   *     built to; the audience check is added around it
   */
  public ClewOAuth2Configurer(ClewOAuth2Settings settings, JwtDecoder decoder) {
    this.settings = Objects.requireNonNull(settings, "settings");
    this.decoder = Objects.requireNonNull(decoder, "decoder");
    this.challenge = new ScopeChallenge(settings.scopes(), settings.resource(), settings.mcpPath());
  }

  @Override
  public void init(HttpSecurity http) {
    JwtDecoder checked = new AudienceCheckingJwtDecoder(decoder, settings.resource());
    http.oauth2ResourceServer(resourceServer ->
        resourceServer
            .jwt(jwt -> jwt.decoder(checked))
            .protectedResourceMetadata(
                metadata -> metadata.protectedResourceMetadataCustomizer(this::describe))
            .authenticationEntryPoint(challenge)
            .accessDeniedHandler(challenge));
  }

  /**
   * Adds the filter that makes the MCP path require authentication, after every authentication
   * filter and before the chain's own authorization, whatever that says.
   */
  @Override
  public void configure(HttpSecurity http) {
    http.addFilterBefore(
        new McpAuthenticationFilter(settings.mcpPath(), challenge), AuthorizationFilter.class);
  }

  /**
   * Checks that the chains protect the MCP endpoint: for {@link ClewOAuth2Settings#mcpPath()}, and
   * for that path with a trailing {@code /} (which a filter such as Spring's {@code
   * UrlHandlerFilter} may map onto the endpoint), the first chain that matches a request to it must
   * hold the filter a {@code ClewOAuth2Configurer}, this one or another, adds for that path, as
   * Spring Security's filter chain picks the first match. A chain whose matcher asks the probe
   * request for what a dry run cannot answer counts as matching, so a doubt fails rather than
   * passes, and the message says so; any other failure of a matcher propagates.
   *
   * @param chains the chains in the order Spring Security tries them, as {@code
   *     FilterChainProxy.getFilterChains()} gives them
   * @param servletContext the application's servlet context, for matchers that need it and for the
   *     context path; {@code null} outside a servlet container
   * @throws IllegalStateException naming the fix, when no chain matches one of those paths or the
   *     one that does was not configured by a {@code ClewOAuth2Configurer}
   */
  public void verify(List<SecurityFilterChain> chains, ServletContext servletContext) {
    String path = settings.mcpPath();
    verify(chains, servletContext, path);
    if (!"/".equals(path)) {
      verify(chains, servletContext, path + "/");
    }
  }

  private static void verify(
      List<SecurityFilterChain> chains, ServletContext servletContext, String path) {
    HttpServletRequest probe = new ProbeRequest(servletContext, path);
    for (int index = 0; index < chains.size(); index++) {
      SecurityFilterChain chain = chains.get(index);
      Probe result = probe(chain, probe);
      if (result.matches()) {
        if (chain.getFilters().stream()
            .noneMatch(f -> f instanceof McpAuthenticationFilter mcp && mcp.guards(probe))) {
          throw new IllegalStateException(notApplied(path, index + 1, result.failure()));
        }
        return;
      }
    }
    throw new IllegalStateException(
        ("No SecurityFilterChain matches the MCP endpoint at %s, so Spring Security does not"
                + " protect it. Apply clew's configurer to a chain that covers the endpoint and"
                + " every path below it with %s.")
            .formatted(path, FIX));
  }

  private static String notApplied(String path, int number, RuntimeException failure) {
    if (failure != null) {
      return ("The request matcher of SecurityFilterChain number %d could not be evaluated on a"
              + " dry-run request to the MCP endpoint at %s (%s: %s), so clew counts it as serving"
              + " the endpoint, and it does not apply ClewOAuth2Configurer. Narrow that chain's"
              + " matcher by path, or order the chain that applies it ahead with %s.")
          .formatted(number, path, failure.getClass().getSimpleName(), failure.getMessage(), FIX);
    }
    return ("The SecurityFilterChain that serves the MCP endpoint at %s (number %d in order)"
            + " does not apply ClewOAuth2Configurer, so nothing checks its bearer tokens."
            + " Apply it to that chain with %s, or order a chain that does, and that matches the"
            + " endpoint and every path below it, ahead of it.")
        .formatted(path, number, FIX);
  }

  private static Probe probe(SecurityFilterChain chain, HttpServletRequest probe) {
    try {
      return new Probe(chain.matches(probe), null);
    } catch (UnsupportedOperationException e) {
      // Spring's FilterInvocation request refuses what a dry run cannot answer (a remote address).
      return new Probe(true, e);
    }
  }

  /** Whether a chain matched the probe request, and what it threw if it could not tell. */
  private record Probe(boolean matches, UnsupportedOperationException failure) {}

  /** Fills in the metadata document: Spring's filter has set the defaults it knows. */
  private void describe(OAuth2ProtectedResourceMetadata.Builder metadata) {
    metadata
        .resource(settings.resource())
        .authorizationServers(replaceWith(settings.authorizationServers()));
    if (!settings.scopes().isEmpty()) {
      metadata.scopes(replaceWith(settings.scopes()));
    }
    metadata.tlsClientCertificateBoundAccessTokens(false);
  }

  private static Consumer<List<String>> replaceWith(List<String> values) {
    return list -> {
      list.clear();
      list.addAll(values);
    };
  }
}
