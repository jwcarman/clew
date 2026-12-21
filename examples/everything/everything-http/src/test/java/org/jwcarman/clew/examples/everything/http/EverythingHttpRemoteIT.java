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

import java.net.URI;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Runs {@link EverythingHttpScenarios} against a server already running with its MCP endpoint at
 * {@code clew.everything.http.url}, such as {@code http://127.0.0.1:8098/mcp}: the native binary in
 * the acceptance leg, or a container. Without the property it is skipped.
 */
@EnabledIfSystemProperty(named = EverythingHttpRemoteIT.URL_PROPERTY, matches = ".+")
class EverythingHttpRemoteIT extends EverythingHttpScenarios {

  static final String URL_PROPERTY = "clew.everything.http.url";

  @Override
  protected URI mcpUri() {
    return URI.create(System.getProperty(URL_PROPERTY));
  }
}
