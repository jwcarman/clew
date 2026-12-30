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

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.jwcarman.clew.api.ClewParam;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.ToolResult;
import org.jwcarman.methodical.schema.validation.SchemaValidator;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * An {@code Optional} inside a list, array or map is described as its value or {@code null}, which
 * is what the binding mapper reads and writes there: on a parameter, a record component and a
 * result alike, at any depth.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class OptionalElementsTest {

  enum Color {
    RED,
    BLUE
  }

  record Point(@Schema(description = "d") int x) {}

  record Tree(@Schema(description = "d") List<List<Optional<Tree>>> children) {}

  record Shapes(
      @Schema(description = "d") List<Optional<BigDecimal>> list,
      @Schema(description = "d") Optional<BigDecimal>[] array,
      @Schema(description = "d") Map<String, Optional<BigDecimal>> map,
      @Schema(description = "d") List<List<Optional<BigDecimal>>> lists,
      @Schema(description = "d") List<Map<String, Optional<BigDecimal>>> maps,
      @Schema(description = "d") Map<String, List<Optional<BigDecimal>>> mapOfLists,
      @Schema(description = "d") Optional<List<Optional<BigDecimal>>> optionalList,
      @Schema(description = "d") Optional<Optional<BigDecimal>> twice,
      @Schema(description = "d") List<Optional<Optional<BigDecimal>>> listTwice,
      @Schema(description = "d") List<Optional<Point>> records,
      @Schema(description = "d") List<Optional<Color>> enums,
      @Schema(description = "d") List<Optional<List<String>>> optionalLists,
      @Schema(description = "d") List<OptionalInt> ints,
      @Schema(description = "d") List<OptionalLong> longs,
      @Schema(description = "d") Map<String, OptionalDouble> doubles,
      @Schema(description = "d") List<Optional<@Positive BigDecimal>> positive,
      @Schema(description = "d") List<List<Optional<@Positive BigDecimal>>> positives,
      @Schema(description = "d") Map<String, Optional<@Positive BigDecimal>> positiveMap,
      @Schema(description = "d") List<Optional<Optional<@Positive BigDecimal>>> positiveTwice,
      @Schema(description = "d") Map<@Size(max = 1) String, OptionalInt> shortKeys,
      @Schema(description = "d") List<Optional<List<@Size(max = 1) String>>> shortStrings,
      @Schema(description = "d") Optional<List<String>> plainOptional,
      @Schema(description = "d") @Nullable List<String> plainNullable,
      @Schema(description = "d") List<String> plain) {}

  static class Tools {
    @ClewTool(description = "Component")
    public Shapes component(@Schema(description = "d") Shapes value) {
      return value;
    }

    @ClewTool(description = "Parameters")
    public String parameters(
        @Schema(description = "d") List<Optional<BigDecimal>> list,
        @Schema(description = "d") Optional<BigDecimal>[] array,
        @Schema(description = "d") Map<String, Optional<BigDecimal>> map,
        @Schema(description = "d") List<List<Optional<BigDecimal>>> lists,
        @Schema(description = "d") List<Map<String, Optional<BigDecimal>>> maps,
        @Schema(description = "d") Map<String, List<Optional<BigDecimal>>> mapOfLists,
        @Schema(description = "d") Optional<List<Optional<BigDecimal>>> optionalList,
        @Schema(description = "d") Optional<Optional<BigDecimal>> twice,
        @Schema(description = "d") List<Optional<Optional<BigDecimal>>> listTwice,
        @Schema(description = "d") List<Optional<Point>> records,
        @Schema(description = "d") List<Optional<Color>> enums,
        @Schema(description = "d") List<Optional<List<String>>> optionalLists,
        @Schema(description = "d") List<OptionalInt> ints,
        @Schema(description = "d") List<OptionalLong> longs,
        @Schema(description = "d") Map<String, OptionalDouble> doubles,
        @Schema(description = "d") List<Optional<@Positive BigDecimal>> positive,
        @Schema(description = "d") List<List<Optional<@Positive BigDecimal>>> positives,
        @Schema(description = "d") Map<String, Optional<@Positive BigDecimal>> positiveMap,
        @Schema(description = "d") List<Optional<Optional<@Positive BigDecimal>>> positiveTwice,
        @Schema(description = "d") Map<@Size(max = 1) String, OptionalInt> shortKeys,
        @Schema(description = "d") List<Optional<List<@Size(max = 1) String>>> shortStrings,
        @Schema(description = "d") Optional<List<String>> plainOptional,
        @Schema(description = "d") @Nullable List<String> plainNullable,
        @Schema(description = "d") List<String> plain) {
      return "";
    }

    @ClewTool(description = "List result")
    public List<Optional<BigDecimal>> listResult() {
      return List.of();
    }

    @ClewTool(description = "Map result")
    public Map<String, Optional<BigDecimal>> mapResult() {
      return Map.of();
    }

    @ClewTool(description = "Wrapped result")
    public ToolResult<List<List<Optional<BigDecimal>>>> wrappedResult() {
      return ToolResult.of(List.of());
    }

    @ClewTool(description = "Tree")
    public String tree(@Schema(description = "d") Tree value) {
      return "";
    }

    @ClewTool(description = "Header")
    public String header(
        @Schema(description = "d") @ClewParam(header = "Count") OptionalInt plain,
        @Schema(description = "d") @ClewParam(header = "Limit") @Positive OptionalInt positive) {
      return "";
    }
  }

  private final JsonMapper mapper = JsonMapper.builder().build();
  private final ToolSchemaGenerator generator = new ToolSchemaGenerator(mapper);

  private static ToolSignature signature(String name) {
    Method method =
        Arrays.stream(Tools.class.getMethods())
            .filter(m -> m.getName().equals(name))
            .findFirst()
            .orElseThrow();
    return ToolSignature.of(method, Tools.class);
  }

  /** The property {@code name} of {@code owner}, as a document that keeps {@code root}'s $defs. */
  private static SchemaValidator property(ObjectNode root, String owner, String name) {
    ObjectNode schema = root.at(owner + "/properties/" + name).deepCopy().asObject();
    JsonNode defs = root.get("$defs");
    if (defs != null) {
      schema.set("$defs", defs);
    }
    return SchemaValidator.compile(schema);
  }

  private List<SchemaValidator> everyPlace(String name) {
    ObjectNode output = generator.outputSchema(signature("component")).orElseThrow();
    return List.of(
        property(generator.inputSchema(signature("parameters")), "", name),
        property(generator.inputSchema(signature("component")), "/properties/value", name),
        property(output, "", name));
  }

  @Nested
  class An_optional_inside_a_container {

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = {
          "list | [1, null] | ['x']",
          "list | [] | [{}]",
          "array | [1, null] | [{}]",
          "map | {'a': 1, 'b': null} | {'a': {}}",
          "lists | [[1, null]] | [[{}]]",
          "maps | [{'a': 1, 'b': null}] | [{'a': {}}]",
          "mapOfLists | {'a': [1, null]} | {'a': [{}]}",
          "optionalList | [1, null] | [{}]",
          "twice | 1 | {}",
          "twice | null | 'x'",
          "listTwice | [1, null] | [{}]",
          "records | [{'x': 1}, null] | [{'x': 'y'}]",
          "enums | ['RED', null] | ['GREEN']",
          "optionalLists | [['a'], null] | [[null]]",
          "ints | [1, null] | ['x']",
          "longs | [1, null] | [9223372036854775808]",
          "doubles | {'a': 1.5, 'b': null} | {'a': 'x'}",
          "positive | [1, null] | [-1]",
          "positives | [[1, null]] | [[-1]]",
          "positiveMap | {'a': 1, 'b': null} | {'a': -1}",
          "positiveTwice | [1, null] | [-1]",
          "shortKeys | {'a': 1, 'b': null} | {'ab': 1}",
          "shortStrings | [['a'], null] | [['ab']]",
        },
        quoteCharacter = '`')
    void admits_its_value_or_null_and_nothing_else(String name, String good, String bad) {
      JsonNode admitted = mapper.readTree(good.replace('\'', '"'));
      JsonNode refused = mapper.readTree(bad.replace('\'', '"'));

      assertThat(everyPlace(name))
          .allSatisfy(schema -> {
            assertThat(schema.validate(admitted)).isEmpty();
            assertThat(schema.validate(refused)).isNotEmpty();
          });
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = {
          "list | /items/type",
          "lists | /items/items/type",
          "positive | /items/type",
        })
    void states_both_types_in_one_place(String name, String pointer) {
      JsonNode parameter = generator.inputSchema(signature("parameters")).at("/properties/" + name);

      assertThat(parameter.at(pointer)).hasToString("[\"number\",\"null\"]");
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = {
          "listResult | /items",
          "mapResult | /additionalProperties",
          "wrappedResult | /items/items",
        })
    void is_described_the_same_in_a_result(String tool, String pointer) {
      ObjectNode result = generator.outputSchema(signature(tool)).orElseThrow();

      assertThat(result.at(pointer)).hasToString("{\"type\":[\"number\",\"null\"]}");
    }

    @Test
    void may_hold_the_type_that_contains_it() {
      ObjectNode input = generator.inputSchema(signature("tree"));
      SchemaValidator validator = SchemaValidator.compile(input);
      JsonNode good = mapper.readTree("{\"value\":{\"children\":[[null,{\"children\":[]}]]}}");
      JsonNode bad = mapper.readTree("{\"value\":{\"children\":[[{\"children\":1}]]}}");

      assertThat(validator.validate(good)).isEmpty();
      assertThat(validator.validate(bad)).isNotEmpty();
    }
  }

  @Nested
  class An_element_that_is_not_an_optional {

    @ParameterizedTest
    @CsvSource({"plain", "plainOptional", "plainNullable"})
    void is_still_refused_as_null(String name) {
      JsonNode good = mapper.readTree("[\"a\"]");
      JsonNode bad = mapper.readTree("[null]");

      assertThat(everyPlace(name))
          .allSatisfy(schema -> {
            assertThat(schema.validate(good)).isEmpty();
            assertThat(schema.validate(bad)).isNotEmpty();
          });
    }
  }

  @Nested
  class An_optional_number_mirrored_into_a_header {

    @ParameterizedTest
    @CsvSource({"plain", "positive"})
    void keeps_its_single_type(String name) {
      JsonNode property = generator.inputSchema(signature("header")).at("/properties/" + name);

      assertThat(property.get("type").asString()).isEqualTo("integer");
    }
  }
}
