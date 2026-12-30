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

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads a result as a client does, from its text: the entries of a list are ready-written JSON, so
 * the tree a handler returns cannot be looked into.
 */
public final class Received {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private Received() {}

  /** Returns {@code result} as it reads back from what goes over the wire. */
  public static JsonNode asReceived(JsonNode result) {
    return JSON.readTree(result.toString());
  }
}
