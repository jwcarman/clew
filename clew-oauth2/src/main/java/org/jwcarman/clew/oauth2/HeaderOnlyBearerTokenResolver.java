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

import jakarta.servlet.http.HttpServletRequest;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.server.resource.BearerTokenErrors;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;

/**
 * Takes the bearer token from the {@code Authorization} header only, as MCP requires. Spring's
 * {@link DefaultBearerTokenResolver} reads the header, with its query and form parameters left off
 * as they are by default, so that a token only in {@code ?access_token=} is no token at all: the
 * request is unauthenticated and gets 401.
 *
 * <p>Spring's resolver ignores the query when it is off, though, so a request with a token in both
 * places would pass on the header's. This resolver rejects it instead, with 400 {@code
 * invalid_request} as RFC 6750 §2 asks for a request that uses more than one method. It looks only
 * at the raw query string, never at request parameters, so a form body is never read.
 */
final class HeaderOnlyBearerTokenResolver implements BearerTokenResolver {

  private static final String ACCESS_TOKEN = "access_token";

  private final DefaultBearerTokenResolver header = new DefaultBearerTokenResolver();

  @Override
  public String resolve(HttpServletRequest request) {
    String token = header.resolve(request);
    if (token != null && hasQueryToken(request.getQueryString())) {
      throw new OAuth2AuthenticationException(
          BearerTokenErrors.invalidRequest("Found multiple bearer tokens in the request"));
    }
    return token;
  }

  private static boolean hasQueryToken(String query) {
    if (query == null) {
      return false;
    }
    for (String parameter : query.split("&")) {
      int equals = parameter.indexOf('=');
      String name = equals < 0 ? parameter : parameter.substring(0, equals);
      if (ACCESS_TOKEN.equals(decode(name))) {
        return true;
      }
    }
    return false;
  }

  /** The parameter name decoded; as it is when it is not well-formed percent-encoding. */
  private static String decode(String name) {
    try {
      return URLDecoder.decode(name, StandardCharsets.UTF_8);
    } catch (IllegalArgumentException _) {
      return name;
    }
  }
}
