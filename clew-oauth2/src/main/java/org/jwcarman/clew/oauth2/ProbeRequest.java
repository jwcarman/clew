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
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Map;
import org.springframework.http.HttpMethod;
import org.springframework.security.web.FilterInvocation;

/**
 * A request that exists only to ask a chain's matcher whether it takes a {@code POST} to the MCP
 * path. Spring's {@link FilterInvocation} supplies the path, method and context path; this adds the
 * request attributes that Spring's path matchers cache the parsed path in.
 */
final class ProbeRequest extends HttpServletRequestWrapper {

  private final Map<String, Object> attributes = new HashMap<>();

  ProbeRequest(ServletContext servletContext, String path) {
    super(
        new FilterInvocation(
                servletContext == null ? "" : servletContext.getContextPath(),
                path,
                HttpMethod.POST.name(),
                servletContext)
            .getHttpRequest());
  }

  @Override
  public Object getAttribute(String name) {
    return attributes.get(name);
  }

  @Override
  public Enumeration<String> getAttributeNames() {
    return Collections.enumeration(attributes.keySet());
  }

  @Override
  public void setAttribute(String name, Object value) {
    attributes.put(name, value);
  }

  @Override
  public void removeAttribute(String name) {
    attributes.remove(name);
  }
}
