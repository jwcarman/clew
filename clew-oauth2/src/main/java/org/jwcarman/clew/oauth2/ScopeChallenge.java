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

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.oauth2.server.resource.web.access.BearerTokenAccessDeniedHandler;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.access.AccessDeniedHandlerImpl;
import org.springframework.security.web.access.DelegatingAccessDeniedHandler;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.web.util.UrlUtils;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * The resource server's challenges, as MCP asks for them: Spring's own entry point and
 * access-denied handler, with two parameters added to their {@code WWW-Authenticate}.
 *
 * <ul>
 *   <li>{@code resource_metadata} names the metadata URL suffixed with the MCP path, as in {@code
 *       https://host/.well-known/oauth-protected-resource/mcp}, which clients try first. Spring's
 *       entry point names it through its resolver; its access-denied handler has none, so this
 *       class appends it to the 403.
 *   <li>{@code scope} lists the configured scopes, space-separated, on both, unless Spring already
 *       named one. With no scopes configured it is left out.
 * </ul>
 *
 * The scheme, host and port come from the request, and the context path is kept, as Spring does for
 * its own default.
 *
 * <p>The access-denied side keeps Spring's default delegation: a CSRF failure gets Spring's plain
 * 403, with no challenge.
 */
final class ScopeChallenge implements AuthenticationEntryPoint, AccessDeniedHandler {

  /** Where Spring's metadata filter serves the metadata, below the context path. */
  static final String METADATA_PATH = "/.well-known/oauth-protected-resource";

  private static final String RESOURCE_METADATA = "resource_metadata";
  private static final String SCOPE = "scope";

  /** Whether a challenge already has a parameter, by name. */
  private static final Map<String, Pattern> PRESENT =
      Map.of(
          RESOURCE_METADATA, present(RESOURCE_METADATA),
          SCOPE, present(SCOPE));

  private final String scope;
  private final String mcpPath;
  private final BearerTokenAuthenticationEntryPoint entryPoint =
      new BearerTokenAuthenticationEntryPoint();
  private final AccessDeniedHandler accessDenied =
      new DelegatingAccessDeniedHandler(
          new LinkedHashMap<>(Map.of(CsrfException.class, new AccessDeniedHandlerImpl())),
          new BearerTokenAccessDeniedHandler());

  /**
   * Creates the challenges.
   *
   * @param scopes the scopes every challenge names; none leaves {@code scope} out
   * @param mcpPath the MCP endpoint's path, which suffixes the metadata URL
   */
  ScopeChallenge(List<String> scopes, String mcpPath) {
    this.scope = String.join(" ", scopes);
    this.mcpPath = mcpPath;
    entryPoint.setResourceMetadataParameterResolver(this::resourceMetadata);
  }

  @Override
  public void commence(
      HttpServletRequest request,
      HttpServletResponse response,
      AuthenticationException authException) {
    entryPoint.commence(request, new Challenge(response, Map.of()), authException);
  }

  @Override
  public void handle(
      HttpServletRequest request,
      HttpServletResponse response,
      AccessDeniedException accessDeniedException)
      throws IOException, ServletException {
    accessDenied.handle(
        request,
        new Challenge(response, Map.of(RESOURCE_METADATA, resourceMetadata(request))),
        accessDeniedException);
  }

  /** The path-suffixed metadata URL, on the request's scheme, host, port and context path. */
  String resourceMetadata(HttpServletRequest request) {
    return UriComponentsBuilder.fromUriString(UrlUtils.buildFullRequestUrl(request))
        .replacePath(request.getContextPath() + METADATA_PATH + mcpPath)
        .replaceQuery(null)
        .fragment(null)
        .build()
        .toUriString();
  }

  private static Pattern present(String parameter) {
    return Pattern.compile("(?:^Bearer |, )" + parameter + "=\"");
  }

  /**
   * A response that adds parameters to a {@code Bearer} challenge as it is set: first those given,
   * then {@code scope}, each only when the challenge does not have it yet.
   */
  private final class Challenge extends HttpServletResponseWrapper {

    private final Map<String, String> parameters;

    Challenge(HttpServletResponse response, Map<String, String> parameters) {
      super(response);
      this.parameters = parameters;
    }

    @Override
    public void addHeader(String name, String value) {
      super.addHeader(name, amend(name, value));
    }

    @Override
    public void setHeader(String name, String value) {
      super.setHeader(name, amend(name, value));
    }

    private String amend(String name, String value) {
      if (!HttpHeaders.WWW_AUTHENTICATE.equalsIgnoreCase(name) || !value.startsWith("Bearer")) {
        return value;
      }
      StringBuilder challenge = new StringBuilder(value);
      parameters.forEach(
          (parameter, parameterValue) -> append(challenge, parameter, parameterValue));
      if (!scope.isEmpty()) {
        append(challenge, SCOPE, scope);
      }
      return challenge.toString();
    }

    private static void append(StringBuilder challenge, String parameter, String value) {
      if (PRESENT.get(parameter).matcher(challenge).find()) {
        return;
      }
      challenge
          .append("Bearer".contentEquals(challenge) ? " " : ", ")
          .append(parameter)
          .append("=\"")
          .append(value)
          .append('"');
    }
  }
}
