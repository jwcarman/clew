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
package org.jwcarman.clew.engine;

import java.util.Map;

/**
 * Per-request facts the transport hands to the engine: the protocol version the client declared and
 * transport-owned attributes (identity arrives in a later milestone).
 *
 * @param protocolVersion the protocol version declared for this request, or null if absent
 * @param attributes transport-private attributes; null is treated as empty, and the map is copied
 *     defensively (so it must not contain null values)
 */
public record RequestContext(String protocolVersion, Map<String, Object> attributes) {

  /** Defensively copies the attributes. */
  public RequestContext {
    attributes = attributes == null ? Map.of() : Map.copyOf(attributes);
  }
}
