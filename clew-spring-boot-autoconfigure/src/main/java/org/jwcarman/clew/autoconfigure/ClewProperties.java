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

package org.jwcarman.clew.autoconfigure;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

/**
 * Clew's configuration properties, bound from the {@code clew.} prefix.
 *
 * @param server what the server reports about itself in {@code server/discover}
 * @param http the HTTP transport
 */
@ConfigurationProperties("clew")
public record ClewProperties(@DefaultValue Server server, @DefaultValue Http http) {

  /**
   * The server's identity.
   *
   * @param name the server name; when unset, {@code spring.application.name}, or {@code
   *     clew-server} if that is unset too
   * @param version the server version; {@code 0.0.0} by default
   * @param title an optional human-readable title
   */
  public record Server(String name, @DefaultValue("0.0.0") String version, String title) {}

  /**
   * The HTTP transport.
   *
   * @param path the endpoint path, {@code /mcp} by default. The controller maps {@code
   *     clew.http.path} itself, so this value only mirrors what is served
   * @param allowedOrigins the exact {@code Origin} values to accept, each {@code scheme://host}
   *     with an optional {@code :port}, in lower case and without the scheme's default port, as a
   *     browser sends it; empty means loopback only
   * @param maxRequestBytes the largest request body accepted, 4 MiB by default; at most {@code
   *     Integer.MAX_VALUE - 1} bytes
   * @param requestTimeout how long a request may run, five minutes by default; zero means no
   *     timeout
   */
  public record Http(
      @DefaultValue("/mcp") String path,
      @DefaultValue List<String> allowedOrigins,
      @DefaultValue("4MB") DataSize maxRequestBytes,
      @DefaultValue("5m") Duration requestTimeout) {

    /**
     * Rejects a path that is blank or does not start with a slash. The allowed origins are
     * validated once, by {@code ClewHttpSettings}, when the transport's settings are built.
     *
     * @throws IllegalArgumentException if the path is not usable as a request mapping
     */
    public Http {
      if (path == null || path.isBlank() || !path.startsWith("/")) {
        throw new IllegalArgumentException(
            "clew.http.path must start with '/', but is '%s'".formatted(path));
      }
    }
  }
}
