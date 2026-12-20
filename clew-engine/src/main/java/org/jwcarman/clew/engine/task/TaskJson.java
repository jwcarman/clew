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
package org.jwcarman.clew.engine.task;

import java.math.BigDecimal;
import java.util.Objects;
import tools.jackson.core.json.JsonWriteFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.DecimalNode;
import tools.jackson.databind.node.DoubleNode;
import tools.jackson.databind.node.FloatNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Writes the JSON trees of a task as text and reads them back, for durable task stores. Numbers
 * come back with the digits they went in with: a float is written as the decimal it is, trailing
 * zeros included, and an integer at its natural size. Writing a tree that was read gives the text
 * it was read from, though the tree need not equal the original, because a float node reads back as
 * a decimal node.
 */
public final class TaskJson {

  /**
   * Neither the application mapper nor the HTTP wire mapper: it reads floats as {@code BigDecimal}
   * and keeps their trailing zeros, and writes NaN and the infinities as strings.
   */
  private static final JsonMapper MAPPER =
      JsonMapper.builder()
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
          .enable(JsonWriteFeature.WRITE_NAN_AS_STRINGS)
          .build();

  private TaskJson() {}

  /**
   * Writes a tree as JSON text. The caller's tree is shared and never changed.
   *
   * @param tree the tree
   * @return the text
   */
  public static String write(JsonNode tree) {
    Objects.requireNonNull(tree, "tree");
    return MAPPER.writeValueAsString(exact(tree));
  }

  /**
   * Reads JSON text that {@link #write} wrote.
   *
   * @param text the text
   * @return the tree, with floats as decimal nodes
   * @throws IllegalArgumentException if the text is not valid JSON
   */
  public static JsonNode read(String text) {
    Objects.requireNonNull(text, "text");
    try {
      return MAPPER.readTree(text);
    } catch (RuntimeException e) {
      throw new IllegalArgumentException("Cannot read the JSON text: " + e.getMessage(), e);
    }
  }

  /**
   * {@code tree} with every float node as a {@code BigDecimal} node, so the first write already has
   * the form every later round gives it: a copy if the tree holds a float node, else {@code tree}
   * itself, so a float-free tree (a journal of strings and integers, say) is not copied.
   */
  static JsonNode exact(JsonNode tree) {
    return holdsFloat(tree) ? decimalCopy(tree) : tree;
  }

  /** Whether {@code tree} is, or holds at any depth, a double or float node. */
  private static boolean holdsFloat(JsonNode tree) {
    if (tree.isDouble() || tree.isFloat()) {
      return true;
    }
    if (tree.isContainer()) {
      for (JsonNode child : tree.values()) {
        if (holdsFloat(child)) {
          return true;
        }
      }
    }
    return false;
  }

  /** A copy of {@code tree} with every finite float node as a {@code BigDecimal} node. */
  private static JsonNode decimalCopy(JsonNode tree) {
    if (tree instanceof ObjectNode object) {
      ObjectNode copy = MAPPER.createObjectNode();
      object.properties().forEach(entry -> copy.set(entry.getKey(), decimalCopy(entry.getValue())));
      return copy;
    }
    if (tree instanceof ArrayNode array) {
      ArrayNode copy = MAPPER.createArrayNode();
      array.forEach(element -> copy.add(decimalCopy(element)));
      return copy;
    }
    if (tree instanceof DoubleNode number && Double.isFinite(number.doubleValue())) {
      return DecimalNode.valueOf(BigDecimal.valueOf(number.doubleValue()));
    }
    if (tree instanceof FloatNode number && Float.isFinite(number.floatValue())) {
      return DecimalNode.valueOf(new BigDecimal(Float.toString(number.floatValue())));
    }
    return tree;
  }
}
