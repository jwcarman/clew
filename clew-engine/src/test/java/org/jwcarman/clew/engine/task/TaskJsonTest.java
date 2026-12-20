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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.math.BigInteger;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.DecimalNode;
import tools.jackson.databind.node.ObjectNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class TaskJsonTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Test
  void numbers_keep_their_exact_value() {
    BigInteger big = BigInteger.TWO.pow(70);
    ObjectNode tree = JSON.createObjectNode();
    tree.set("price", DecimalNode.valueOf(new BigDecimal("1.10")));
    tree.set("big", JSON.getNodeFactory().numberNode(big));

    String text = TaskJson.write(tree);
    JsonNode read = TaskJson.read(text);

    assertThat(text).contains("1.10").contains("1180591620717411303424");
    assertThat(read.get("price").decimalValue()).isEqualTo(new BigDecimal("1.10"));
    assertThat(read.get("big").bigIntegerValue()).isEqualTo(big);
    assertThat(TaskJson.write(read)).isEqualTo(text);
  }

  @Test
  void large_doubles_give_stable_text_at_any_depth() {
    ArrayNode tree = JSON.createArrayNode();
    tree.add(1e20).add(1e300);
    ObjectNode nested = tree.addObject().put("d", 1e20);
    nested.putArray("list").add(1e300);

    String text = TaskJson.write(tree);

    assertThat(TaskJson.write(TaskJson.read(text))).isEqualTo(text);
    assertThat(tree.get(0).isDouble()).isTrue();
  }

  @Test
  void writing_does_not_change_the_callers_tree() {
    ArrayNode tree = JSON.createArrayNode().add(1.5);

    TaskJson.write(tree);

    assertThat(tree.get(0).isDouble()).isTrue();
  }

  @Test
  void a_float_free_tree_is_written_without_copying() {
    ObjectNode tree = JSON.createObjectNode();
    tree.put("name", "Ada").put("count", 3);
    tree.putArray("steps").add("one").addObject().set("price", DecimalNode.valueOf(BigDecimal.TEN));

    assertThat(TaskJson.exact(tree)).isSameAs(tree);
  }

  @Test
  void a_tree_holding_a_float_is_copied() {
    ObjectNode tree = JSON.createObjectNode();
    tree.putArray("steps").add("one").addObject().put("price", 1.5);

    JsonNode exact = TaskJson.exact(tree);

    assertThat(exact).isNotSameAs(tree);
    assertThat(exact.get("steps").get(1).get("price").isBigDecimal()).isTrue();
  }

  @Test
  void nan_and_infinity_round_trip_as_strings() {
    ArrayNode tree =
        JSON.createArrayNode()
            .add(Double.NaN)
            .add(Double.POSITIVE_INFINITY)
            .add(Float.NEGATIVE_INFINITY);

    String text = TaskJson.write(tree);
    JsonNode read = TaskJson.read(text);

    assertThat(text).isEqualTo("[\"NaN\",\"Infinity\",\"-Infinity\"]");
    assertThat(read.get(0).asString()).isEqualTo("NaN");
    assertThat(read.get(1).asString()).isEqualTo("Infinity");
    assertThat(read.get(2).asString()).isEqualTo("-Infinity");
    assertThat(read.get(0).isString()).isTrue();
    assertThat(TaskJson.write(read)).isEqualTo(text);
  }

  @Test
  void scalars_and_nulls_round_trip() {
    assertThat(TaskJson.read(TaskJson.write(JSON.nullNode())).isNull()).isTrue();
    assertThat(TaskJson.read(TaskJson.write(JSON.getNodeFactory().stringNode("a"))).asString())
        .isEqualTo("a");
  }

  @Test
  void malformed_text_is_rejected() {
    assertThatThrownBy(() -> TaskJson.read("{not json"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void trailing_text_is_rejected() {
    assertThatThrownBy(() -> TaskJson.read("{} {}")).isInstanceOf(IllegalArgumentException.class);
  }
}
