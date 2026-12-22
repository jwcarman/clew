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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.error.ToolError;
import org.jwcarman.clew.api.tool.ToolResult;
import org.jwcarman.clew.model.ResultType;
import org.jwcarman.clew.model.content.AudioContent;
import org.jwcarman.clew.model.content.ImageContent;
import org.jwcarman.clew.model.content.TextContent;
import org.jwcarman.clew.model.tool.CallToolResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ToolResultMapperTest {

  record Weather(String city, int tempC) {}

  record Room(String id, List<String> exits) {}

  private final JsonMapper json = JsonMapper.builder().build();
  private final ToolResultMapper mapper = new ToolResultMapper(json);

  private JsonNode tree(Object value) {
    return json.valueToTree(value);
  }

  @Nested
  class Typed_tool_result {

    @Test
    void tool_result_splits_text_and_structured_content() {
      CallToolResult result =
          mapper.map(ToolResult.of(new Room("a", List.of("b"))).withText("Room a."));

      assertThat(result.content()).containsExactly(TextContent.of("Room a."));
      assertThat(result.structuredContent().toString())
          .isEqualTo("{\"id\":\"a\",\"exits\":[\"b\"]}");
      assertThat(result.resultType()).isEqualTo(ResultType.COMPLETE);
      assertThat(result.meta()).isNull();
    }

    @Test
    void without_text_the_json_is_the_text() {
      CallToolResult result = mapper.map(ToolResult.of(new Room("a", List.of("b"))));

      assertThat(result.content())
          .containsExactly(TextContent.of("{\"id\":\"a\",\"exits\":[\"b\"]}"));
      assertThat(result.structuredContent().toString())
          .isEqualTo("{\"id\":\"a\",\"exits\":[\"b\"]}");
    }

    @Test
    void a_tool_result_of_a_string_is_a_json_string_with_its_json_as_text() {
      CallToolResult result = mapper.map(ToolResult.of("hello"));

      assertThat(tree(result.structuredContent())).isEqualTo(json.readTree("\"hello\""));
      assertThat(result.content()).containsExactly(TextContent.of("\"hello\""));
    }

    @Test
    void a_tool_result_of_a_string_builder_is_a_json_string() {
      CallToolResult result = mapper.map(ToolResult.of(new StringBuilder("sb")).withText("Sb."));

      assertThat(tree(result.structuredContent())).isEqualTo(json.readTree("\"sb\""));
      assertThat(result.content()).containsExactly(TextContent.of("Sb."));
    }

    @Test
    void a_tool_result_of_a_json_array_is_that_array() {
      JsonNode array = json.readTree("[1,2]");

      CallToolResult result = mapper.map(ToolResult.of(array));

      assertThat(result.structuredContent()).isEqualTo(array);
      assertThat(result.content()).containsExactly(TextContent.of("[1,2]"));
    }

    @Test
    void meta_is_written_through_the_binding_mapper() {
      var snake =
          new ToolResultMapper(
              JsonMapper.builder()
                  .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                  .build());

      CallToolResult result =
          snake.map(
              ToolResult.of(new Weather("Oslo", 3)).withMeta(Map.of("k", new Weather("x", 1))));

      assertThat(tree(result.meta()).get("k").get("temp_c").asInt()).isEqualTo(1);
      assertThat(tree(result.structuredContent()).get("temp_c").asInt()).isEqualTo(3);
    }
  }

  @Nested
  class Passthrough {

    @Test
    void a_complete_call_tool_result_is_returned_with_the_same_json() {
      var own = CallToolResult.error(TextContent.of("x"));

      assertThat(tree(mapper.map(own))).isEqualTo(tree(own));
    }

    @Test
    void a_call_tool_result_without_a_result_type_gets_complete_and_keeps_the_rest() {
      Map<String, Object> meta = Map.of("k", "v");
      var own = new CallToolResult(meta, null, List.of(TextContent.of("x")), Map.of("a", 1), true);

      var result = mapper.map(own);

      assertThat(tree(result))
          .isEqualTo(
              tree(
                  new CallToolResult(
                      meta,
                      ResultType.COMPLETE,
                      List.of(TextContent.of("x")),
                      Map.of("a", 1),
                      true)));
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

    @Test
    void any_char_sequence_becomes_one_text_block() {
      var result = mapper.map(new StringBuilder("sb"));

      assertThat(result.content()).containsExactly(TextContent.of("sb"));
      assertThat(result.structuredContent()).isNull();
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

    @Test
    void a_list_of_only_blocks_becomes_the_content_in_order() {
      var text = TextContent.of("a");
      var image = ImageContent.of("aGk=", "image/png");

      var result = mapper.map(List.of(text, image));

      assertThat(result.content()).containsExactly(text, image);
      assertThat(result.structuredContent()).isNull();
    }

    @Test
    void an_array_of_only_blocks_becomes_the_content_in_order() {
      var result = mapper.map(new TextContent[] {TextContent.of("a"), TextContent.of("b")});

      assertThat(result.content()).containsExactly(TextContent.of("a"), TextContent.of("b"));
      assertThat(result.structuredContent()).isNull();
    }

    @Test
    void a_list_mixing_blocks_and_other_values_stays_structured() {
      var result = mapper.map(List.of(TextContent.of("a"), 1));

      assertThat(tree(result.structuredContent()).isArray()).isTrue();
    }

    @Test
    void an_empty_list_stays_structured() {
      var result = mapper.map(List.of());

      assertThat(tree(result.structuredContent()).isArray()).isTrue();
      assertThat(result.content()).containsExactly(TextContent.of("[]"));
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
  class Drained {

    @Test
    void a_stream_is_drained_into_an_array_and_closed() {
      AtomicBoolean closed = new AtomicBoolean();

      var result = mapper.map(Stream.of(1, 2, 3).onClose(() -> closed.set(true)));

      assertThat(tree(result.structuredContent())).isEqualTo(json.readTree("[1,2,3]"));
      assertThat(result.content()).containsExactly(TextContent.of("[1,2,3]"));
      assertThat(closed).isTrue();
    }

    @Test
    void a_primitive_stream_is_drained_into_an_array_and_closed() {
      AtomicBoolean closed = new AtomicBoolean();

      var result = mapper.map(IntStream.of(4, 5).onClose(() -> closed.set(true)));

      assertThat(tree(result.structuredContent())).isEqualTo(json.readTree("[4,5]"));
      assertThat(closed).isTrue();
    }

    @Test
    void a_stream_that_fails_while_draining_is_still_closed() {
      AtomicBoolean closed = new AtomicBoolean();
      Stream<Integer> failing =
          Stream.of(1, 2)
              .<Integer>map(i -> {
                throw new IllegalStateException("cursor lost");
              })
              .onClose(() -> closed.set(true));

      assertThatThrownBy(() -> mapper.map(failing)).hasMessage("cursor lost");
      assertThat(closed).isTrue();
    }

    @Test
    void a_stream_of_blocks_becomes_the_content() {
      var result = mapper.map(Stream.of(TextContent.of("a"), TextContent.of("b")));

      assertThat(result.content()).containsExactly(TextContent.of("a"), TextContent.of("b"));
      assertThat(result.structuredContent()).isNull();
    }

    @Test
    void an_iterator_is_drained_into_an_array() {
      var result = mapper.map(List.of("x", "y").iterator());

      assertThat(tree(result.structuredContent())).isEqualTo(json.readTree("[\"x\",\"y\"]"));
    }

    @Test
    void an_iterable_that_is_not_a_collection_is_not_drained() {
      var shelf = new Shelf("top");

      var result = mapper.map(shelf);

      assertThat(tree(result.structuredContent())).isEqualTo(json.readTree("{\"label\":\"top\"}"));
    }

    @Test
    void a_path_is_not_drained() {
      var result = mapper.map(Path.of("a", "b"));

      assertThat(tree(result.structuredContent()).isString()).isTrue();
    }

    @Test
    void a_tool_results_stream_is_drained_and_closed() {
      AtomicBoolean closed = new AtomicBoolean();

      var result =
          mapper.map(
              ToolResult.of(Stream.of(1, 2).onClose(() -> closed.set(true))).withText("Two."));

      assertThat(tree(result.structuredContent())).isEqualTo(json.readTree("[1,2]"));
      assertThat(result.content()).containsExactly(TextContent.of("Two."));
      assertThat(closed).isTrue();
    }
  }

  /** An iterable bean with a property, which Jackson writes as an object. */
  public static final class Shelf implements Iterable<String> {
    private final String label;

    Shelf(String label) {
      this.label = label;
    }

    public String getLabel() {
      return label;
    }

    @Override
    public Iterator<String> iterator() {
      return List.of("a", "b").iterator();
    }
  }

  record Reading(double t, List<Float> more) {}

  @Nested
  class Non_finite_numbers {

    @Test
    void a_nan_is_refused_naming_where_it_is() {
      assertThatThrownBy(() -> mapper.map(Double.NaN))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("non-finite number")
          .hasMessageContaining("''");
    }

    @Test
    void an_infinity_inside_a_record_or_a_list_is_refused_naming_where_it_is() {
      var reading = new Reading(1.0, List.of(2f, Float.POSITIVE_INFINITY));

      assertThatThrownBy(() -> mapper.map(reading))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("'/more/1'");
    }

    @Test
    void finite_numbers_at_the_limits_pass() {
      var result = mapper.map(new Reading(Double.MAX_VALUE, List.of(-Float.MAX_VALUE)));

      assertThat(tree(result.structuredContent()).get("t").doubleValue())
          .isEqualTo(Double.MAX_VALUE);
    }

    @Test
    void a_big_decimal_beyond_the_double_range_passes() {
      var huge = new BigDecimal("1e400");

      var result = mapper.map(Map.of("huge", huge));

      assertThat(tree(result.structuredContent()).get("huge").decimalValue()).isEqualTo(huge);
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

  /** A user value with a camelCase component. */
  record Origin(String sourceSystem) {}

  @Nested
  class User_values {

    private final JsonMapper snakeCase =
        JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build();

    @Test
    void a_tool_results_meta_reaches_the_wire_in_insertion_order() {
      Map<String, Object> meta = new LinkedHashMap<>();
      List<String> keys = IntStream.range(0, 12).mapToObj(i -> "key" + (11 - i)).toList();
      keys.forEach(key -> meta.put(key, key));

      JsonNode wire = tree(mapper.map(ToolResult.of("x").withMeta(meta)));

      assertThat(wire.get("_meta").propertyNames()).containsExactlyElementsOf(keys);
    }

    @Test
    void a_passthrough_result_has_its_user_values_written_by_the_binding_mapper() {
      var own =
          new CallToolResult(
              Map.of("origin", new Origin("erp")),
              ResultType.COMPLETE,
              List.of(TextContent.of("x").withMeta(Map.of("origin", new Origin("crm")))),
              new Weather("Oslo", 31),
              null);

      JsonNode wire = tree(new ToolResultMapper(snakeCase).map(own));

      assertThat(wire.at("/_meta/origin/source_system").asString()).isEqualTo("erp");
      assertThat(wire.at("/content/0/_meta/origin/source_system").asString()).isEqualTo("crm");
      assertThat(wire.at("/structuredContent/temp_c").asInt()).isEqualTo(31);
      assertThat(wire.has("resultType")).isTrue();
    }

    @Test
    void a_content_block_has_its_meta_written_by_the_binding_mapper() {
      var block =
          AudioContent.of("AAAA", "audio/wav").withMeta(Map.of("origin", new Origin("mic")));

      JsonNode wire = tree(new ToolResultMapper(snakeCase).map(block));

      assertThat(wire.at("/content/0/_meta/origin/source_system").asString()).isEqualTo("mic");
      assertThat(wire.at("/content/0/mimeType").asString()).isEqualTo("audio/wav");
    }
  }
}
