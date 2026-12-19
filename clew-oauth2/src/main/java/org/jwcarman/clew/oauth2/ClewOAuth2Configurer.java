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

import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.OAuth2ProtectedResourceMetadata;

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
 *       exactly. A token without a {@code sub} is rejected too. A failure is 401 {@code
 *       invalid_token}.
 *   <li><strong>Protected resource metadata</strong> (RFC 9728), from Spring's metadata filter, at
 *       {@code /.well-known/oauth-protected-resource} and at the same URL suffixed with the MCP
 *       path, such as {@code /.well-known/oauth-protected-resource/mcp}: {@code resource}, {@code
 *       authorization_servers}, {@code scopes_supported} (when there are scopes) and {@code
 *       bearer_methods_supported: ["header"]}.
 *   <li><strong>Challenges</strong>: 401 names the path-suffixed metadata URL in {@code
 *       resource_metadata} and the configured scopes in {@code scope}; 403 is {@code
 *       insufficient_scope}, with the same two.
 *   <li><strong>Header tokens only</strong>: a token in the query string is never read, and one in
 *       both the header and the query is 400 {@code invalid_request}.
 * </ul>
 *
 * <p>The configurer leaves CSRF protection as the chain has it. Spring exempts requests that carry
 * a bearer token, but a {@code POST} with none fails CSRF with a plain 403 before it can get the
 * 401 challenge, so a chain with CSRF protection should exempt the MCP path, as in {@code csrf(csrf
 * -> csrf.ignoringRequestMatchers("/mcp"))}. The configurer does not do it itself: configuring CSRF
 * from here would turn it back on in a chain that turned it off.
 *
 * <p>Which calls need which scopes is the application's decision, made in its own authorization
 * rules; clew only advertises the scopes. Opaque tokens are not supported.
 */
public final class ClewOAuth2Configurer
    extends AbstractHttpConfigurer<ClewOAuth2Configurer, HttpSecurity> {

  private final ClewOAuth2Settings settings;
  private final JwtDecoder decoder;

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
  }

  @Override
  public void init(HttpSecurity http) {
    ScopeChallenge challenge = new ScopeChallenge(settings.scopes(), settings.mcpPath());
    JwtDecoder checked = new AudienceCheckingJwtDecoder(decoder, settings.resource());
    http.oauth2ResourceServer(resourceServer ->
        resourceServer
            .bearerTokenResolver(new HeaderOnlyBearerTokenResolver())
            .jwt(jwt -> jwt.decoder(checked))
            .protectedResourceMetadata(
                metadata -> metadata.protectedResourceMetadataCustomizer(this::describe))
            .authenticationEntryPoint(challenge)
            .accessDeniedHandler(challenge));
  }

  /** Fills in the metadata document: Spring's filter has set the defaults it knows. */
  private void describe(OAuth2ProtectedResourceMetadata.Builder metadata) {
    metadata
        .resource(settings.resource())
        .authorizationServers(replaceWith(settings.authorizationServers()));
    if (!settings.scopes().isEmpty()) {
      metadata.scopes(replaceWith(settings.scopes()));
    }
  }

  private static Consumer<List<String>> replaceWith(List<String> values) {
    return list -> {
      list.clear();
      list.addAll(values);
    };
  }
}
