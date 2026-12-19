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
import java.util.HexFormat;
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
 * @param scopes the scopes clients may ask for, {@code clew.oauth2.scopes}: RFC 6749 scope tokens,
 *     never {@code offline_access}. The metadata lists them as {@code scopes_supported} and every
 *     challenge names them in {@code scope}; null is empty, which leaves both out
 * @param identityClaims the token claims copied into the caller's identity, {@code
 *     clew.oauth2.identity-claims}; null is empty
 * @param mcpPath the MCP endpoint's path within the application, as Spring Security's matchers see
 *     it: {@code clew.http.path} below the DispatcherServlet's path. The chains are checked against
 *     it and it must be {@code /} or {@code /}-separated, non-empty segments of RFC 3986 path
 *     characters (letters, digits, {@code -._~!$&'()*+,;=:@} and {@code %} escapes), so no spaces,
 *     quotes, line breaks, query or fragment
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
  private static final String OFFLINE_ACCESS = "offline_access";
  private static final Set<String> LOOPBACK_HOSTS = Set.of("localhost", "127.0.0.1");

  /** The characters RFC 3986's pchar allows as they are, besides letters and digits. */
  private static final String PCHAR_MARKS = "-._~!$&'()*+,;=:@";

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
    if (!isSafePath(mcpPath)) {
      throw new IllegalStateException(
          ("clew.http.path must be / or /-separated segments of letters, digits,"
                  + " -._~!$&'()*+,;=:@ and %%XX escapes, but is '%s'")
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
      if (!isScopeToken(scope)) {
        throw new IllegalStateException(
            "%s must hold RFC 6749 scope tokens, printable ASCII without spaces, quotes or backslashes, but holds '%s'"
                .formatted(SCOPES_PROPERTY, scope));
      }
      if (OFFLINE_ACCESS.equals(scope)) {
        throw new IllegalStateException(
            SCOPES_PROPERTY
                + " must not contain "
                + OFFLINE_ACCESS
                + ", which MCP servers do not advertise");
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

  /**
   * Whether the path is {@code /}, or RFC 3986 path segments, each non-empty and made of pchar
   * only: ASCII letters and digits, {@code -._~!$&'()*+,;=:@}, and {@code %} with two hex digits.
   */
  private static boolean isSafePath(String path) {
    if ("/".equals(path)) {
      return true;
    }
    if (path == null || !path.startsWith("/")) {
      return false;
    }
    for (String segment : path.substring(1).split("/", -1)) {
      if (!isSafeSegment(segment)) {
        return false;
      }
    }
    return true;
  }

  /** Whether a path segment is non-empty and made of pchar only. */
  private static boolean isSafeSegment(String segment) {
    if (segment.isEmpty()) {
      return false;
    }
    int i = 0;
    while (i < segment.length()) {
      char c = segment.charAt(i);
      if (c == '%') {
        if (i + 2 >= segment.length()
            || !HexFormat.isHexDigit(segment.charAt(i + 1))
            || !HexFormat.isHexDigit(segment.charAt(i + 2))) {
          return false;
        }
        i += 3;
      } else if (isPlainPchar(c)) {
        i++;
      } else {
        return false;
      }
    }
    return true;
  }

  private static boolean isPlainPchar(char c) {
    return (c >= 'a' && c <= 'z')
        || (c >= 'A' && c <= 'Z')
        || (c >= '0' && c <= '9')
        || PCHAR_MARKS.indexOf(c) >= 0;
  }

  /** RFC 6749 §3.3: {@code scope-token = 1*( %x21 / %x23-5B / %x5D-7E )}. */
  private static boolean isScopeToken(String scope) {
    if (scope == null || scope.isEmpty()) {
      return false;
    }
    return scope.chars().allMatch(c -> c >= 0x21 && c <= 0x7E && c != '"' && c != '\\');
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
