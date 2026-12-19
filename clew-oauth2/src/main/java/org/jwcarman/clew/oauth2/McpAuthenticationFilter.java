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

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.security.authentication.AuthenticationTrustResolver;
import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

/**
 * Lets a request to the MCP path through only once it is authenticated, whatever the chain's
 * authorization rules say: an anonymous one gets the bearer challenge. It runs after every
 * authentication filter, so a valid bearer token, or any other authentication the chain does, has
 * been read by then.
 *
 * <p>It guards the path and everything below it, {@code /mcp} and {@code /mcp/**} (every path when
 * the MCP path is {@code /}), so that a filter later in the servlet chain that maps {@code /mcp/}
 * to {@code /mcp}, such as Spring's {@code UrlHandlerFilter}, cannot bring an anonymous request to
 * the endpoint.
 */
final class McpAuthenticationFilter implements Filter {

  private static final AuthenticationTrustResolver TRUST = new AuthenticationTrustResolverImpl();

  private final RequestMatcher mcp;
  private final AuthenticationEntryPoint entryPoint;

  /**
   * Creates the filter.
   *
   * @param mcpPath the MCP endpoint's path within the application
   * @param entryPoint the bearer challenge an anonymous request gets
   */
  McpAuthenticationFilter(String mcpPath, AuthenticationEntryPoint entryPoint) {
    // A path pattern ending in /** matches the path itself too.
    this.mcp =
        PathPatternRequestMatcher.withDefaults()
            .matcher("/".equals(mcpPath) ? "/**" : mcpPath + "/**");
    this.entryPoint = entryPoint;
  }

  /** Whether the filter guards this request, as it would on the way in. */
  boolean guards(HttpServletRequest request) {
    return mcp.matches(request);
  }

  @Override
  public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
      throws IOException, ServletException {
    if (request instanceof HttpServletRequest http
        && response instanceof HttpServletResponse httpResponse
        && guards(http)
        && !TRUST.isAuthenticated(
            SecurityContextHolder.getContextHolderStrategy().getContext().getAuthentication())) {
      entryPoint.commence(
          http,
          httpResponse,
          new InsufficientAuthenticationException("The MCP endpoint needs a bearer token"));
      return;
    }
    chain.doFilter(request, response);
  }
}
