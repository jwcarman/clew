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
package org.jwcarman.clew.engine.replay;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectWriter;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * The one encoding of a tree that clew digests: UTF-8 JSON with the properties of every object
 * sorted and no whitespace. Numbers are written as the tree holds them, so {@code 1} and {@code
 * 1.0} are two values.
 *
 * <p>It is an encoding, not a user value, so it comes from a private plain mapper rather than the
 * application's binding mapper.
 */
public final class CanonicalJson {

  private static final ObjectWriter WRITER =
      JsonMapper.builder().build().writer(JsonNodeFeature.WRITE_PROPERTIES_SORTED);

  private CanonicalJson() {}

  /** Writes {@code tree} in its canonical encoding. */
  public static byte[] write(JsonNode tree) {
    return WRITER.writeValueAsBytes(tree);
  }
}
