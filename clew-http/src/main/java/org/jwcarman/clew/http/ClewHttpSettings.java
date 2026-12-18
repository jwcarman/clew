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

import java.util.List;

/**
 * Settings for the HTTP transport.
 *
 * @param path the endpoint path; the controller itself maps {@code ${clew.http.path:/mcp}}
 * @param allowedOrigins the exact {@code Origin} values to accept; empty means only the request's
 *     own origin (or no {@code Origin} at all)
 */
public record ClewHttpSettings(String path, List<String> allowedOrigins) {

  /** The default endpoint path. */
  public static final String DEFAULT_PATH = "/mcp";

  /** Applies the default path and copies the origin list. */
  public ClewHttpSettings {
    path = path == null || path.isBlank() ? DEFAULT_PATH : path;
    allowedOrigins = allowedOrigins == null ? List.of() : List.copyOf(allowedOrigins);
  }

  /** Returns the defaults: path {@code /mcp} and only same-origin browsers allowed. */
  public static ClewHttpSettings defaults() {
    return new ClewHttpSettings(DEFAULT_PATH, List.of());
  }
}
