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
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.server.resource.BearerTokenError;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.oauth2.server.resource.web.access.BearerTokenAccessDeniedHandler;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.access.AccessDeniedHandlerImpl;
import org.springframework.security.web.access.DelegatingAccessDeniedHandler;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.util.StringUtils;

/**
 * The resource server's challenges, as MCP asks for them: Spring's own entry point and
 * access-denied handler, with two parameters added to their {@code WWW-Authenticate}.
 *
 * <ul>
 *   <li>{@code resource_metadata} names a metadata URL this application serves. With no servlet
 *       context path it is the one RFC 9728 §3.1 builds from the configured resource identifier:
 *       the well-known segment goes between the host and the path, as in {@code
 *       https://host/.well-known/oauth-protected-resource/mcp}. Under a context path the
 *       application serves the metadata below it, so the URL is the resource's scheme, host and
 *       port, then the context path, the well-known segment and the MCP path, as in {@code
 *       https://host/app/.well-known/oauth-protected-resource/mcp}; a client that builds the §3.1
 *       URL itself needs a proxy that maps it there. Scheme, host and port never come from the
 *       request, so a {@code Host} header cannot point a client elsewhere. Spring's entry point
 *       names it through its resolver; its access-denied handler has none, so this class appends it
 *       to the 403.
 *   <li>{@code scope} lists the configured scopes, space-separated, on both. On a 401 whose error
 *       already carries a scope, Spring names that one and this class adds none. With no scopes
 *       configured it is left out.
 * </ul>
 *
 * <p>The access-denied side keeps Spring's default delegation: a CSRF failure gets Spring's plain
 * 403, with no challenge.
 */
final class ScopeChallenge implements AuthenticationEntryPoint, AccessDeniedHandler {

  /** Where Spring's metadata filter serves the metadata, below the context path. */
  static final String METADATA_PATH = "/.well-known/oauth-protected-resource";

  private static final String RESOURCE_METADATA_PARAMETER = "resource_metadata";
  private static final String SCOPE_PARAMETER = "scope";

  private final String scope;
  private final String resourceMetadata;
  private final String origin;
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
   * @param resource the resource identifier, an absolute URI, which the metadata URL is built from
   * @param mcpPath the MCP endpoint's path, which suffixes the metadata URL under a context path
   */
  ScopeChallenge(List<String> scopes, String resource, String mcpPath) {
    this.scope = String.join(" ", scopes);
    this.resourceMetadata = metadataUrl(resource);
    URI uri = URI.create(resource);
    this.origin = uri.getScheme() + "://" + uri.getRawAuthority();
    this.mcpPath = mcpPath;
    entryPoint.setResourceMetadataParameterResolver(this::resourceMetadata);
  }

  @Override
  public void commence(
      HttpServletRequest request,
      HttpServletResponse response,
      AuthenticationException authException) {
    Map<String, String> parameters = namesScope(authException) ? Map.of() : scopeParameter();
    entryPoint.commence(request, new Challenge(response, parameters), authException);
  }

  @Override
  public void handle(
      HttpServletRequest request,
      HttpServletResponse response,
      AccessDeniedException accessDeniedException)
      throws IOException, ServletException {
    Map<String, String> parameters = new LinkedHashMap<>();
    parameters.put(RESOURCE_METADATA_PARAMETER, resourceMetadata(request));
    parameters.putAll(scopeParameter());
    accessDenied.handle(request, new Challenge(response, parameters), accessDeniedException);
  }

  /**
   * The metadata URL to name: the §3.1 one with no context path, else the one served below the
   * context path. The context path is the servlet context's, the deployment's own setting: never
   * the request's, which {@code ForwardedHeaderFilter} takes from {@code X-Forwarded-Prefix}.
   */
  private String resourceMetadata(HttpServletRequest request) {
    String contextPath = request.getServletContext().getContextPath();
    if (contextPath == null || contextPath.isEmpty()) {
      return resourceMetadata;
    }
    return origin + contextPath + METADATA_PATH + mcpPath;
  }

  /**
   * The metadata URL for a resource identifier (RFC 9728 §3.1): the well-known segment goes between
   * the host and the path, a path of just {@code /} is dropped, and the query is kept.
   */
  static String metadataUrl(String resource) {
    URI uri = URI.create(resource);
    String path = uri.getRawPath();
    String query = uri.getRawQuery();
    return uri.getScheme()
        + "://"
        + uri.getRawAuthority()
        + METADATA_PATH
        + ("/".equals(path) ? "" : path)
        + (query == null ? "" : "?" + query);
  }

  /** Whether Spring's entry point names a scope itself: only from a {@link BearerTokenError}. */
  private static boolean namesScope(AuthenticationException exception) {
    return exception instanceof OAuth2AuthenticationException oauth2
        && oauth2.getError() instanceof BearerTokenError error
        && StringUtils.hasText(error.getScope());
  }

  private Map<String, String> scopeParameter() {
    return scope.isEmpty() ? Map.of() : Map.of(SCOPE_PARAMETER, scope);
  }

  /**
   * A response that appends parameters to a {@code Bearer} challenge as it is set. The caller
   * passes only parameters the Spring handler it wraps never writes.
   */
  private static final class Challenge extends HttpServletResponseWrapper {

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
      parameters.forEach((parameter, parameterValue) ->
          challenge
              .append("Bearer".contentEquals(challenge) ? " " : ", ")
              .append(parameter)
              .append("=\"")
              .append(parameterValue)
              .append('"'));
      return challenge.toString();
    }
  }
}
