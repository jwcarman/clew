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

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.List;
import org.jwcarman.clew.http.ClewHttpSettings;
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
   *     with an optional {@code :port}; empty means loopback only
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
     * Rejects a path that is blank or does not start with a slash, and an allowed origin that is
     * not exactly {@code scheme://host} with an optional {@code :port}.
     *
     * @throws IllegalArgumentException if the path is not usable as a request mapping, or an origin
     *     could never equal a browser's {@code Origin} header
     */
    public Http {
      if (path == null || path.isBlank() || !path.startsWith("/")) {
        throw new IllegalArgumentException(
            "clew.http.path must start with '/', but is '%s'".formatted(path));
      }
      if (allowedOrigins != null) {
        allowedOrigins.forEach(Http::requireOrigin);
      }
    }

    /**
     * An {@code Origin} header is {@code scheme://host[:port]} and nothing else, and the transport
     * compares it exactly, so an entry with a path, a trailing slash, user info, a query, a
     * fragment or a wildcard would silently never match.
     */
    private static void requireOrigin(String origin) {
      if (!isOrigin(origin)) {
        throw new IllegalArgumentException(
            ("clew.http.allowed-origins entries must be scheme://host with an optional :port and"
                    + " nothing else (no path, trailing slash or wildcard), but one is '%s'")
                .formatted(origin));
      }
    }

    private static boolean isOrigin(String origin) {
      if (origin == null) {
        return false;
      }
      try {
        URI uri = new URI(origin);
        if (uri.getScheme() == null || uri.getHost() == null) {
          return false;
        }
        String expected =
            uri.getScheme()
                + "://"
                + uri.getHost()
                + (uri.getPort() == -1 ? "" : ":" + uri.getPort());
        return expected.equals(origin);
      } catch (URISyntaxException _) {
        return false;
      }
    }

    /**
     * Maps these properties onto the transport's settings.
     *
     * @throws IllegalArgumentException if the body limit exceeds {@link
     *     ClewHttpSettings#MAX_REQUEST_BYTES_LIMIT}
     */
    ClewHttpSettings toSettings() {
      long bytes = maxRequestBytes.toBytes();
      if (bytes > ClewHttpSettings.MAX_REQUEST_BYTES_LIMIT) {
        throw new IllegalArgumentException(
            "clew.http.max-request-bytes must not exceed %d bytes, but is %d"
                .formatted(ClewHttpSettings.MAX_REQUEST_BYTES_LIMIT, bytes));
      }
      return new ClewHttpSettings(allowedOrigins, (int) bytes, requestTimeout);
    }
  }
}
