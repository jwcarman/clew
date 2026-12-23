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

package org.jwcarman.clew.examples.events;

import java.net.URI;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Runs {@link EventsScenarios} against a server already running with its MCP endpoint at {@code
 * clew.events.url}, such as {@code http://127.0.0.1:8101/mcp}: the native binary in the acceptance
 * leg. Without the property it is skipped.
 */
@EnabledIfSystemProperty(named = EventsRemoteIT.URL_PROPERTY, matches = ".+")
class EventsRemoteIT extends EventsScenarios {

  static final String URL_PROPERTY = "clew.events.url";

  @Override
  protected URI mcpUri() {
    return URI.create(System.getProperty(URL_PROPERTY));
  }
}
