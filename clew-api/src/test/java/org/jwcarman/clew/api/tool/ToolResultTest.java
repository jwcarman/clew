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
package org.jwcarman.clew.api.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ToolResultTest {

  @Nested
  class Meta {

    @Test
    void with_meta_keeps_a_copy_the_caller_cannot_change() {
      Map<String, Object> meta = new HashMap<>();
      meta.put("k", "v");

      ToolResult<String> result = ToolResult.of("x").withMeta(meta);
      meta.put("later", "added");

      assertThat(result.meta()).containsExactly(Map.entry("k", "v"));
    }

    @Test
    void the_meta_cannot_be_changed_through_the_result() {
      ToolResult<String> result = ToolResult.of("x").withMeta(Map.of("k", "v"));

      assertThat(result.meta()).isUnmodifiable();
    }

    @Test
    void a_null_meta_value_is_refused_naming_its_key() {
      Map<String, Object> meta = new HashMap<>();
      meta.put("k", null);

      assertThatNullPointerException()
          .isThrownBy(() -> ToolResult.of("x").withMeta(meta))
          .withMessage("meta value of 'k'");
    }

    @Test
    void a_null_meta_key_is_refused() {
      Map<String, Object> meta = new HashMap<>();
      meta.put(null, "v");

      assertThatNullPointerException()
          .isThrownBy(() -> ToolResult.of("x").withMeta(meta))
          .withMessage("meta key");
    }

    @Test
    void the_meta_keeps_its_insertion_order() {
      Map<String, Object> meta = new LinkedHashMap<>();
      List<String> keys = IntStream.range(0, 12).mapToObj(i -> "key" + (11 - i)).toList();
      keys.forEach(key -> meta.put(key, key));

      ToolResult<String> result = ToolResult.of("x").withMeta(meta);

      assertThat(result.meta().keySet()).containsExactlyElementsOf(keys);
    }

    @Test
    void with_meta_null_removes_the_meta() {
      ToolResult<String> result = ToolResult.of("x").withMeta(Map.of("k", "v")).withMeta(null);

      assertThat(result.meta()).isNull();
    }
  }

  @Nested
  class Text {

    @Test
    void with_text_null_reverts_to_the_json_text() {
      ToolResult<String> result = ToolResult.of("x").withText("shown").withText(null);

      assertThat(result.text()).isNull();
      assertThat(result).isEqualTo(ToolResult.of("x"));
    }
  }

  @Nested
  class Value {

    @Test
    void a_null_value_is_refused() {
      assertThatNullPointerException().isThrownBy(() -> ToolResult.of(null));
    }
  }
}
