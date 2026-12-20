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
package org.jwcarman.clew.engine.handler.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.tool.ToolResultMapper;
import org.jwcarman.clew.model.content.ResourceLink;
import org.jwcarman.clew.model.content.TextContent;
import org.jwcarman.clew.model.tool.CallToolResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class UserValuesTest {

  /** A mapper that would rename every property it writes, so a re-written node would differ. */
  private final JsonMapper binding =
      JsonMapper.builder()
          .propertyNamingStrategy(PropertyNamingStrategies.UPPER_CAMEL_CASE)
          .build();

  private final UserValues values = new UserValues(binding);
  private final JsonNode node = binding.readTree("{\"fieldName\":1}");

  @Nested
  class A_json_node {

    @Test
    void passes_through_as_a_value_unchanged() {
      assertThat(values.value(node)).isSameAs(node);
    }

    @Test
    void passes_through_as_a_meta_value_unchanged() {
      assertThat(values.meta(Map.of("k", node)).get("k")).isSameAs(node);
    }

    @Test
    void passes_through_as_a_content_blocks_meta_value_unchanged() {
      TextContent block = TextContent.of("x").withMeta(Map.of("k", node));

      assertThat(values.content(block))
          .isInstanceOfSatisfying(
              TextContent.class, text -> assertThat(text.meta().get("k")).isSameAs(node));
    }

    @Test
    void passes_through_as_a_returned_results_structured_content_and_meta_value_unchanged() {
      CallToolResult returned =
          CallToolResult.of(TextContent.of("x"))
              .withStructuredContent(node)
              .withMeta(Map.of("k", node));

      CallToolResult mapped = new ToolResultMapper(binding).map(returned);

      assertThat(mapped.structuredContent()).isSameAs(node);
      assertThat(mapped.meta().get("k")).isSameAs(node);
    }
  }

  @Nested
  class Any_other_value {

    @Test
    void is_written_by_the_binding_mapper() {
      Object written = values.value(Map.of("fieldName", 1));

      assertThat(written).isInstanceOf(JsonNode.class).hasToString("{\"fieldName\":1}");
    }

    @Test
    void null_stays_null() {
      assertThat(values.value(null)).isNull();
      assertThat(values.meta(null)).isNull();
    }
  }

  @Nested
  class Absent_and_linked_values {

    @Test
    void an_absent_content_block_stays_absent() {
      assertThat(values.content(null)).isNull();
    }

    @Test
    void an_absent_resource_contents_stays_absent() {
      assertThat(values.contents(null)).isNull();
    }

    @Test
    void a_resource_links_meta_value_passes_through_unchanged() {
      ResourceLink link = ResourceLink.of("test://doc", "doc").withMeta(Map.of("k", node));

      assertThat(values.content(link))
          .isInstanceOfSatisfying(
              ResourceLink.class, mapped -> assertThat(mapped.meta().get("k")).isSameAs(node));
    }
  }
}
