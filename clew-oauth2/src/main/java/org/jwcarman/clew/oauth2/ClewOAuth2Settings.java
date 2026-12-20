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

import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * What {@link ClewOAuth2Configurer} needs to know about this server as an OAuth2 resource server.
 * The constructor checks every value, so that a misconfigured server fails at startup rather than
 * on its first request; each rejection is an {@link IllegalStateException} naming the property the
 * value comes from.
 *
 * @param resource this server's resource identifier (RFC 8707), {@code clew.oauth2.resource}: an
 *     absolute {@code https} URI without user information, query or fragment, or {@code http} on
 *     {@code localhost} or {@code 127.0.0.1} for development. Every token's {@code aud} must
 *     contain it exactly, and the metadata names it as {@code resource}
 * @param authorizationServers the issuers whose tokens this server accepts, {@code
 *     clew.oauth2.authorization-servers}: at least one absolute {@code http} or {@code https} URI.
 *     The metadata lists them as {@code authorization_servers}
 * @param scopes the scopes clients may ask for, {@code clew.oauth2.scopes}: each non-empty, with no
 *     whitespace, {@code "} or {@code \}, since every challenge names them, space-separated, in a
 *     quoted {@code scope}. The metadata lists them as {@code scopes_supported}; null is empty,
 *     which leaves both out
 * @param identityClaims the token claims copied into the caller's identity, {@code
 *     clew.oauth2.identity-claims}; null is empty
 * @param mcpPath the MCP endpoint's path within the application, as Spring Security's matchers see
 *     it: {@code clew.http.path} below the DispatcherServlet's path. The chains are checked against
 *     it, and the challenges name it in a quoted {@code resource_metadata}, so it starts with
 *     {@code /} and holds no {@code "}, CR or LF
 */
public record ClewOAuth2Settings(
    String resource,
    List<String> authorizationServers,
    List<String> scopes,
    List<String> identityClaims,
    String mcpPath) {

  private static final String RESOURCE_PROPERTY = "clew.oauth2.resource";
  private static final String AUTHORIZATION_SERVERS_PROPERTY = "clew.oauth2.authorization-servers";
  private static final String SCOPES_PROPERTY = "clew.oauth2.scopes";
  private static final String IDENTITY_CLAIMS_PROPERTY = "clew.oauth2.identity-claims";
  private static final String HTTPS = "https";
  private static final String HTTP = "http";
  private static final Set<String> LOOPBACK_HOSTS = Set.of("localhost", "127.0.0.1");

  /**
   * Checks and copies the values.
   *
   * @throws IllegalStateException if a value breaks its rule above, naming its property
   */
  public ClewOAuth2Settings {
    requireResource(resource);
    authorizationServers = requireAuthorizationServers(authorizationServers);
    scopes = requireScopes(scopes);
    identityClaims = requireIdentityClaims(identityClaims);
    if (mcpPath == null
        || !mcpPath.startsWith("/")
        || mcpPath.chars().anyMatch(c -> c == '"' || c == '\r' || c == '\n')) {
      throw new IllegalStateException(
          "clew.http.path must start with / and hold no quote, CR or LF, but is '%s'"
              .formatted(mcpPath));
    }
  }

  private static void requireResource(String resource) {
    if (resource == null || resource.isBlank()) {
      throw new IllegalStateException(
          RESOURCE_PROPERTY
              + " must be set to this server's resource identifier, an absolute https URI");
    }
    URI uri = absoluteHttpUri(resource);
    if (uri == null) {
      throw new IllegalStateException(
          "%s must be an absolute https URI, but is '%s'".formatted(RESOURCE_PROPERTY, resource));
    }
    if (HTTP.equals(lowerCase(uri.getScheme()))
        && !LOOPBACK_HOSTS.contains(lowerCase(uri.getHost()))) {
      throw new IllegalStateException(
          "%s must be an absolute https URI; http is allowed only on localhost and 127.0.0.1, but it is '%s'"
              .formatted(RESOURCE_PROPERTY, resource));
    }
    if (uri.getRawUserInfo() != null) {
      // The message leaves the value out: user information may be a password.
      throw new IllegalStateException(
          RESOURCE_PROPERTY
              + " must not hold user information, which every challenge would repeat");
    }
    if (uri.getRawQuery() != null) {
      throw new IllegalStateException(
          "%s must not have a query (RFC 8707), but is '%s'"
              .formatted(RESOURCE_PROPERTY, resource));
    }
    if (uri.getRawFragment() != null) {
      throw new IllegalStateException(
          "%s must not have a fragment, but is '%s'".formatted(RESOURCE_PROPERTY, resource));
    }
  }

  private static List<String> requireAuthorizationServers(List<String> servers) {
    if (servers == null || servers.isEmpty()) {
      throw new IllegalStateException(
          AUTHORIZATION_SERVERS_PROPERTY
              + " must name at least one authorization server; it defaults to"
              + " spring.security.oauth2.resourceserver.jwt.issuer-uri when that is set");
    }
    for (String server : servers) {
      if (absoluteHttpUri(server) == null) {
        throw new IllegalStateException(
            "%s must hold absolute http or https URIs, but holds '%s'"
                .formatted(AUTHORIZATION_SERVERS_PROPERTY, server));
      }
    }
    return List.copyOf(servers);
  }

  private static List<String> requireScopes(List<String> scopes) {
    if (scopes == null) {
      return List.of();
    }
    for (String scope : scopes) {
      if (scope == null
          || scope.isEmpty()
          || scope.chars().anyMatch(c -> Character.isWhitespace(c) || c == '"' || c == '\\')) {
        throw new IllegalStateException(
            "%s must hold scopes with no whitespace, quote or backslash, but holds '%s'"
                .formatted(SCOPES_PROPERTY, scope));
      }
    }
    return List.copyOf(scopes);
  }

  private static List<String> requireIdentityClaims(List<String> claims) {
    if (claims == null) {
      return List.of();
    }
    for (String claim : claims) {
      if (claim == null || claim.isBlank()) {
        throw new IllegalStateException(
            IDENTITY_CLAIMS_PROPERTY + " must not hold a blank claim name");
      }
    }
    return List.copyOf(claims);
  }

  /** The value as a URI with a host and an http or https scheme; null if it is not one. */
  private static URI absoluteHttpUri(String value) {
    if (value == null) {
      return null;
    }
    URI uri;
    try {
      uri = new URI(value);
    } catch (URISyntaxException _) {
      return null;
    }
    String scheme = lowerCase(uri.getScheme());
    return uri.getHost() != null && (HTTPS.equals(scheme) || HTTP.equals(scheme)) ? uri : null;
  }

  private static String lowerCase(String value) {
    return value == null ? null : value.toLowerCase(Locale.ROOT);
  }
}
