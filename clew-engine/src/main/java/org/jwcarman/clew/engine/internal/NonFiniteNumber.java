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
package org.jwcarman.clew.engine.internal;

import tools.jackson.databind.JsonNode;

/**
 * A JSON tree the application's mapper wrote holds a NaN or an infinity. JSON cannot carry one: the
 * tree keeps it as a number, but its text has a string ({@code "NaN"}), which a number schema
 * refuses.
 */
public final class NonFiniteNumber extends IllegalArgumentException {

  private static final long serialVersionUID = 1L;

  private NonFiniteNumber(String subject, String at, JsonNode number) {
    super(
        "a non-finite number (%s) at '%s' of its %s, which JSON cannot carry"
            .formatted(number.doubleValue(), at, subject));
  }

  /**
   * Checks that every number of a tree is finite.
   *
   * @param tree the tree
   * @param subject what the tree is, for the message, such as {@code structured content}
   * @throws NonFiniteNumber naming where the first one that is not finite is, as a JSON Pointer
   */
  public static void refuse(JsonNode tree, String subject) {
    refuse(tree, subject, "");
  }

  /** Whether a tree holds a number that is not finite. */
  public static boolean isIn(JsonNode tree) {
    if (tree.isDouble() || tree.isFloat()) {
      return !Double.isFinite(tree.doubleValue());
    }
    for (JsonNode child : tree) {
      if (isIn(child)) {
        return true;
      }
    }
    return false;
  }

  private static void refuse(JsonNode node, String subject, String at) {
    if ((node.isDouble() || node.isFloat()) && !Double.isFinite(node.doubleValue())) {
      throw new NonFiniteNumber(subject, at, node);
    }
    if (node.isArray()) {
      for (int i = 0; i < node.size(); i++) {
        refuse(node.get(i), subject, at + "/" + i);
      }
    }
    // An object's members; any other node has none.
    node.properties()
        .forEach(member -> refuse(member.getValue(), subject, at + "/" + escaped(member.getKey())));
  }

  /** A member name as a JSON Pointer reference token (RFC 6901). */
  private static String escaped(String name) {
    return name.replace("~", "~0").replace("/", "~1");
  }
}
