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
import org.jwcarman.clew.http.ClewHttpSettings;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

/**
 * Clew's configuration properties, bound from the {@code clew.} prefix.
 *
 * @param server what the server reports about itself in {@code server/discover}
 * @param http the HTTP transport
 */
@ConfigurationProperties("clew")
public record ClewProperties(Server server, Http http) {

  /** Replaces missing groups with their defaults. */
  public ClewProperties {
    server = server == null ? new Server(null, null, null) : server;
    http = http == null ? new Http(null, null, null, null) : http;
  }

  /**
   * The server's identity.
   *
   * @param name the server name; when unset, {@code spring.application.name}, or {@code
   *     clew-server} if that is unset too
   * @param version the server version; {@code 0.0.0} by default
   * @param title an optional human-readable title
   */
  public record Server(String name, String version, String title) {

    /** The version reported when none is configured. */
    public static final String DEFAULT_VERSION = "0.0.0";

    /** Applies the default version. */
    public Server {
      version = version == null || version.isBlank() ? DEFAULT_VERSION : version;
    }
  }

  /**
   * The HTTP transport.
   *
   * @param path the endpoint path, {@code /mcp} by default. The controller maps {@code
   *     clew.http.path} itself, so this value only mirrors what is served
   * @param allowedOrigins the exact {@code Origin} values to accept; empty means loopback only
   * @param maxRequestBytes the largest request body accepted, 4 MiB by default; must fit an {@code
   *     int}
   * @param requestTimeout how long a request may run, five minutes by default; zero means no
   *     timeout
   */
  public record Http(
      String path, List<String> allowedOrigins, DataSize maxRequestBytes, Duration requestTimeout) {

    /** The endpoint path used when none is configured; the same default the controller maps. */
    public static final String DEFAULT_PATH = "/mcp";

    /** Applies defaults. */
    public Http {
      path = path == null || path.isBlank() ? DEFAULT_PATH : path;
      allowedOrigins = allowedOrigins == null ? List.of() : List.copyOf(allowedOrigins);
      maxRequestBytes =
          maxRequestBytes == null
              ? DataSize.ofBytes(ClewHttpSettings.DEFAULT_MAX_REQUEST_BYTES)
              : maxRequestBytes;
      requestTimeout =
          requestTimeout == null ? ClewHttpSettings.DEFAULT_REQUEST_TIMEOUT : requestTimeout;
    }

    /**
     * Maps these properties onto the transport's settings.
     *
     * @throws IllegalArgumentException if the body limit does not fit an {@code int}
     */
    ClewHttpSettings toSettings() {
      long bytes = maxRequestBytes.toBytes();
      if (bytes > Integer.MAX_VALUE) {
        throw new IllegalArgumentException(
            "clew.http.max-request-bytes must not exceed %d bytes, but is %d"
                .formatted(Integer.MAX_VALUE, bytes));
      }
      return new ClewHttpSettings(allowedOrigins, (int) bytes, requestTimeout);
    }
  }
}
