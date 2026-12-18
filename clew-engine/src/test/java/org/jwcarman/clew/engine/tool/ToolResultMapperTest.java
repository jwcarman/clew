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

package org.jwcarman.clew.engine.tool;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ToolError;
import org.jwcarman.clew.model.CallToolResult;
import org.jwcarman.clew.model.ImageContent;
import org.jwcarman.clew.model.ResultType;
import org.jwcarman.clew.model.TextContent;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ToolResultMapperTest {

  record Weather(String city, int tempC) {}

  private final JsonMapper json = JsonMapper.builder().build();
  private final ToolResultMapper mapper = new ToolResultMapper(json);

  private JsonNode tree(Object value) {
    return json.valueToTree(value);
  }

  @Nested
  class Passthrough {

    @Test
    void a_complete_call_tool_result_is_returned_unchanged() {
      var own = CallToolResult.error(TextContent.of("x"));

      assertThat(mapper.map(own)).isSameAs(own);
    }

    @Test
    void a_call_tool_result_without_a_result_type_gets_complete_and_keeps_the_rest() {
      Map<String, Object> meta = Map.of("k", "v");
      var own = new CallToolResult(meta, null, List.of(TextContent.of("x")), Map.of("a", 1), true);

      var result = mapper.map(own);

      assertThat(result)
          .isEqualTo(
              new CallToolResult(
                  meta, ResultType.COMPLETE, List.of(TextContent.of("x")), Map.of("a", 1), true));
    }
  }

  @Nested
  class Text {

    @Test
    void a_string_becomes_one_text_block() {
      var result = mapper.map("hello");

      assertThat(result.resultType()).isEqualTo(ResultType.COMPLETE);
      assertThat(result.content()).containsExactly(TextContent.of("hello"));
      assertThat(result.structuredContent()).isNull();
      assertThat(result.isError()).isNull();
    }
  }

  @Nested
  class Blocks {

    @Test
    void a_content_block_becomes_a_one_element_content_list() {
      var image = ImageContent.of("aGk=", "image/png");

      var result = mapper.map(image);

      assertThat(result.resultType()).isEqualTo(ResultType.COMPLETE);
      assertThat(result.content()).containsExactly(image);
    }
  }

  @Nested
  class Nothing {

    @Test
    void null_becomes_empty_content() {
      var result = mapper.map(null);

      assertThat(result.resultType()).isEqualTo(ResultType.COMPLETE);
      assertThat(result.content()).isEmpty();
      assertThat(result.structuredContent()).isNull();
    }
  }

  @Nested
  class Structured {

    @Test
    void an_object_becomes_structured_content_plus_the_same_json_as_text() {
      var result = mapper.map(new Weather("Paris", 21));

      assertThat(result.resultType()).isEqualTo(ResultType.COMPLETE);
      assertThat(tree(result.structuredContent()))
          .isEqualTo(json.readTree("{\"city\":\"Paris\",\"tempC\":21}"));
      assertThat(result.content()).hasSize(1);
      var text = (TextContent) result.content().get(0);
      assertThat(json.readTree(text.text())).isEqualTo(tree(result.structuredContent()));
    }

    @Test
    void a_list_becomes_structured_content_as_an_array() {
      var result = mapper.map(List.of(1, 2, 3));

      assertThat(tree(result.structuredContent()).isArray()).isTrue();
      assertThat(((TextContent) result.content().get(0)).text()).isEqualTo("[1,2,3]");
    }

    @Test
    void a_map_becomes_structured_content() {
      var result = mapper.map(Map.of("k", "v"));

      assertThat(((TextContent) result.content().get(0)).text()).isEqualTo("{\"k\":\"v\"}");
    }

    @Test
    void a_json_node_is_structured_content_as_is() {
      JsonNode node = json.readTree("{\"a\":1}");

      var result = mapper.map(node);

      assertThat(result.structuredContent()).isEqualTo(node);
      assertThat(((TextContent) result.content().get(0)).text()).isEqualTo("{\"a\":1}");
    }

    @Test
    void a_number_is_structured_content() {
      var result = mapper.map(42);

      assertThat(tree(result.structuredContent()).asInt()).isEqualTo(42);
      assertThat(((TextContent) result.content().get(0)).text()).isEqualTo("42");
    }
  }

  @Nested
  class Errors {

    @Test
    void an_error_result_has_one_text_block_and_is_flagged() {
      var result = ToolResultMapper.error("bad");

      assertThat(result.resultType()).isEqualTo(ResultType.COMPLETE);
      assertThat(result.isError()).isTrue();
      assertThat(result.content()).containsExactly(TextContent.of("bad"));
    }

    @Test
    void tool_error_details_are_written_by_the_binding_mapper() {
      var binding =
          new ToolResultMapper(
              JsonMapper.builder()
                  .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                  .build());

      var result =
          binding.error(
              ToolError.of("too hot").withCode("HOT").withDetails(new Weather("Oslo", 31)));

      JsonNode error = tree(result).at("/_meta/org.jwcarman.clew~1error");
      assertThat(error.get("code").asString()).isEqualTo("HOT");
      assertThat(error.at("/details/temp_c").asInt()).isEqualTo(31);
      assertThat(result.isError()).isTrue();
      assertThat(result.content()).containsExactly(TextContent.of("too hot"));
    }
  }
}
