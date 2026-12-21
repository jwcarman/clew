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

package org.jwcarman.clew.examples.everything.http;

import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * CORS on the MCP endpoint, so an MCP host that runs in a browser (the MCP Apps reference host,
 * basic-host, say) can call the server from a page on another origin. The pages allowed are listed
 * in {@code everything.cors.allowed-origins}, each {@code scheme://host:port}; with none listed, as
 * by default, no CORS is added and a browser keeps every other origin out.
 *
 * <p>Spring MVC answers the preflight: {@code POST} with any request header, since a {@code
 * tools/call} carries an {@code Mcp-Param-*} header per argument. No response header is exposed:
 * clew is stateless and sends no {@code Mcp-Session-Id}, and this app sends no {@code
 * WWW-Authenticate}. CORS is the browser's rule, not the server's: clew still checks each request's
 * {@code Origin} itself, so an origin that is not loopback must be in {@code
 * clew.http.allowed-origins} too.
 */
@Configuration(proxyBeanMethods = false)
public class BrowserHostCors implements WebMvcConfigurer {

  private final List<String> allowedOrigins;
  private final String path;

  /**
   * Creates the CORS mapping for the origins in {@code everything.cors.allowed-origins} on the MCP
   * endpoint at {@code clew.http.path}.
   */
  public BrowserHostCors(
      @Value("${everything.cors.allowed-origins:}") List<String> allowedOrigins,
      @Value("${clew.http.path:/mcp}") String path) {
    this.allowedOrigins = List.copyOf(allowedOrigins);
    this.path = path;
  }

  @Override
  public void addCorsMappings(CorsRegistry registry) {
    if (allowedOrigins.isEmpty()) {
      return;
    }
    registry
        .addMapping(path)
        .allowedOrigins(allowedOrigins.toArray(String[]::new))
        .allowedMethods("POST")
        .allowedHeaders("*");
  }
}
