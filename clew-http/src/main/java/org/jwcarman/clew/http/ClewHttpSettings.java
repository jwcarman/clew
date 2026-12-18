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
package org.jwcarman.clew.http;

import java.time.Duration;
import java.util.List;

/**
 * Settings for the HTTP transport. The endpoint path is not here: the controller maps the Spring
 * property {@code clew.http.path} (default {@code /mcp}) directly, because a request mapping can
 * only take its path from the environment.
 *
 * @param allowedOrigins the exact {@code Origin} values to accept. When empty, only a missing
 *     {@code Origin} or a loopback one ({@code localhost}, {@code 127.0.0.1}, {@code [::1]}, any
 *     port) is accepted, so a deployment reachable from anywhere else, or behind a reverse proxy
 *     used from a browser, must configure this list
 * @param maxRequestBytes the largest request body accepted; larger gets 413
 * @param requestTimeout how long a request may run before the container times it out and the
 *     handler is interrupted; zero means no timeout. A servlet container notices a vanished client
 *     only when a write fails, so this bounds an idle call
 */
public record ClewHttpSettings(
    List<String> allowedOrigins, int maxRequestBytes, Duration requestTimeout) {

  /** The default body limit: 4 MiB. */
  public static final int DEFAULT_MAX_REQUEST_BYTES = 4 * 1024 * 1024;

  /** The largest body limit: one byte below {@code Integer.MAX_VALUE}. */
  public static final int MAX_REQUEST_BYTES_LIMIT = Integer.MAX_VALUE - 1;

  /** The default request timeout: five minutes. */
  public static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofMinutes(5);

  /** Applies defaults, copies the origin list and rejects nonsensical limits. */
  public ClewHttpSettings {
    allowedOrigins = allowedOrigins == null ? List.of() : List.copyOf(allowedOrigins);
    if (maxRequestBytes <= 0) {
      throw new IllegalArgumentException("maxRequestBytes must be positive");
    }
    if (maxRequestBytes > MAX_REQUEST_BYTES_LIMIT) {
      throw new IllegalArgumentException(
          ("maxRequestBytes must be at most %d, since one byte past the limit is read to detect an"
                  + " oversized body, but is %d")
              .formatted(MAX_REQUEST_BYTES_LIMIT, maxRequestBytes));
    }
    requestTimeout = requestTimeout == null ? DEFAULT_REQUEST_TIMEOUT : requestTimeout;
    if (requestTimeout.isNegative()) {
      throw new IllegalArgumentException("requestTimeout must not be negative");
    }
  }

  /** Returns the defaults: loopback origins only, 4 MiB bodies, a five minute timeout. */
  public static ClewHttpSettings defaults() {
    return new ClewHttpSettings(List.of(), DEFAULT_MAX_REQUEST_BYTES, DEFAULT_REQUEST_TIMEOUT);
  }
}
