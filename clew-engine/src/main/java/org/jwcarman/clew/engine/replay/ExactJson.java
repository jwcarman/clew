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

import java.util.Objects;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

/**
 * The one way a sealed token (the replay carrier, or an event cursor) writes a tree as wire JSON
 * and reads it back: clew's wire mapper writes it, and reads every number with a fraction or an
 * exponent as a {@code BigDecimal}, so a value such as {@code 12.50} keeps its digits and its
 * scale.
 *
 * <p>Writing a tree read this way and reading it back gives an equal tree and the same bytes, so
 * {@link #canonical} is a fixed point: a tree passed through it once looks the same in every later
 * round, whether it comes from memory or from a token.
 */
public final class ExactJson {

  private final ObjectMapper wire;
  private final ObjectReader reader;

  /**
   * Reads and writes with {@code wire}.
   *
   * @param wire clew's wire mapper
   */
  public ExactJson(ObjectMapper wire) {
    this.wire = Objects.requireNonNull(wire, "wire");
    this.reader = wire.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
  }

  /** Writes {@code tree} as wire JSON. */
  public byte[] write(JsonNode tree) {
    return wire.writeValueAsBytes(tree);
  }

  /** Reads wire JSON exactly. */
  public JsonNode read(byte[] json) {
    return reader.readTree(json);
  }

  /** The tree as it reads back after one trip through the wire. */
  JsonNode canonical(JsonNode tree) {
    return read(write(tree));
  }
}
