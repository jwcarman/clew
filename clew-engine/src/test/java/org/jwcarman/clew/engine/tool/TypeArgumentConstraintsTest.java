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

import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Constraint;
import jakarta.validation.Payload;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.engine.internal.SchemaValidator;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * A Jakarta Validation constraint on a type argument, as in {@code Optional<@Positive BigDecimal>},
 * constrains the value there: on a tool parameter and on a record component alike, at any depth.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class TypeArgumentConstraintsTest {

  record Placements(
      @Schema(description = "d") Optional<@Positive BigDecimal> optional,
      @Schema(description = "d") Optional<@Pattern(regexp = "[A-Z]+") @Size(max = 4) String> code,
      @Schema(description = "d") List<@Size(max = 4) String> list,
      @Schema(description = "d") Map<String, @Positive Integer> values,
      @Schema(description = "d") Map<@Size(max = 4) String, Integer> keys,
      @Schema(description = "d") Optional<@Size(max = 4) List<String>> optionalList,
      @Schema(description = "d") Optional<List<@Size(max = 4) String>> listInOptional,
      @Schema(description = "d")
          Optional<Map<@Size(max = 3) String, @Positive Integer>> optionalMap,
      @Schema(description = "d") List<@Size(max = 4) List<String>> outer,
      @Schema(description = "d") List<List<@Size(max = 4) String>> inner,
      @Schema(description = "d") List<Optional<@Positive BigDecimal>> optionals,
      @Schema(description = "d") List<@Size(max = 2) Map<String, Integer>> maps,
      @Schema(description = "d") Map<String, List<@Size(max = 4) String>> lists,
      @Schema(description = "d") List<@Size(max = 4) String>[] array,
      @Schema(description = "d") List<@Size(max = 4) String[]> arrays,
      @Schema(description = "d") Optional<@Size(max = 4) String[]> optionalArray,
      @Schema(description = "d") @Size(max = 4) String[] strings,
      @Schema(description = "d") @Size(max = 4) String[][] grid,
      @Schema(description = "d") @NotEmpty Map<String, Integer> notEmpty,
      @Schema(description = "d") List<@NotNull String> notNull,
      @Schema(description = "d") List<String> plain,
      @Schema(description = "d") Map<String, Integer> plainMap) {}

  record Box<T>(@Schema(description = "d") T content) {}

  record Pair<A, B>(@Schema(description = "d") A first, @Schema(description = "d") B second) {}

  /** A map whose one type argument is its value. */
  static class ByName<V> extends HashMap<String, V> {
    private static final long serialVersionUID = 1L;
  }

  /** A map whose second type argument is not its value but the elements of its value. */
  static class Multi<K, V> extends HashMap<K, List<V>> {
    private static final long serialVersionUID = 1L;
  }

  /** A list whose type argument is not its element but the elements of its element. */
  static class Grid<T> extends ArrayList<List<T>> {
    private static final long serialVersionUID = 1L;
  }

  /** A map whose type arguments are its value, then its key. */
  static class Swapped<V, K> extends HashMap<K, V> {
    private static final long serialVersionUID = 1L;
  }

  /** A map through its second parent; the first is generic too, but no map. */
  interface Tagged<T, V> extends Comparable<T>, Map<String, V> {}

  /** A map whose type argument is not its value, as its parent has it. */
  static class Deep<T> extends Multi<String, T> {
    private static final long serialVersionUID = 1L;
  }

  /** No container, though its parent is generic. */
  record Ranked<T>(@Schema(description = "d") T content) implements Comparable<Ranked<T>> {
    @Override
    public int compareTo(Ranked<T> other) {
      return 0;
    }
  }

  record Subclasses(
      @Schema(description = "d") Tagged<String, @Size(max = 4) String> tagged,
      @Schema(description = "d") ByName<@Size(max = 4) String> byName,
      @Schema(description = "d") Swapped<@Size(max = 4) String, @Size(max = 3) String> swapped,
      @Schema(description = "d") Multi<@Size(max = 3) String, String> multi) {}

  record Multis(@Schema(description = "d") Multi<String, @Size(max = 4) String> multi) {}

  record Grids(@Schema(description = "d") Grid<@Size(max = 4) String> grid) {}

  record Wild(@Schema(description = "d") List<? extends @Size(max = 4) String> list) {}

  record Dimensions(
      @Schema(description = "d") String @Size(max = 2) [] outer,
      @Schema(description = "d") String[] @Size(max = 3) [] inner,
      @Schema(description = "d") byte @Size(max = 5) [] bytes,
      @Schema(description = "d") @Size(max = 5) byte[] declared) {}

  static class BoxedBean {
    @Schema(description = "d")
    private Box<@Size(max = 4) String> box;

    public Box<@Size(max = 4) String> getBox() {
      return box;
    }

    public void setBox(Box<@Size(max = 4) String> box) {
      this.box = box;
    }
  }

  /** A constraint made of another. */
  @Size(max = 4)
  @Constraint(validatedBy = {})
  @Target(ElementType.TYPE_USE)
  @Retention(RetentionPolicy.RUNTIME)
  @interface ShortCode {
    String message() default "";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};
  }

  record Composed(@Schema(description = "d") List<@ShortCode String> codes) {}

  record Boxed(@Schema(description = "d") Box<@Size(max = 4) String> box) {}

  record Boxes(@Schema(description = "d") List<Box<@Size(max = 4) String>> boxes) {}

  record NumberKeys(@Schema(description = "d") Map<@Positive Integer, String> map) {}

  record Described(
      @ArraySchema(
              arraySchema = @Schema(description = "d"),
              schema = @Schema(description = "One tag", minLength = 2))
          List<@Size(max = 4) String> tags) {}

  static class Bean {
    private List<String> tags;

    @Schema(description = "d")
    public List<@Size(max = 4) String> getTags() {
      return tags;
    }

    public void setTags(List<String> tags) {
      this.tags = tags;
    }
  }

  static class Tools {
    @ClewTool(description = "Component")
    public Placements component(@Schema(description = "d") Placements value) {
      return value;
    }

    @ClewTool(description = "Parameters")
    public String parameters(
        @Schema(description = "d") Optional<@Positive BigDecimal> optional,
        @Schema(description = "d") Optional<@Pattern(regexp = "[A-Z]+") @Size(max = 4) String> code,
        @Schema(description = "d") List<@Size(max = 4) String> list,
        @Schema(description = "d") Map<String, @Positive Integer> values,
        @Schema(description = "d") Map<@Size(max = 4) String, Integer> keys,
        @Schema(description = "d") Optional<@Size(max = 4) List<String>> optionalList,
        @Schema(description = "d") Optional<List<@Size(max = 4) String>> listInOptional,
        @Schema(description = "d")
            Optional<Map<@Size(max = 3) String, @Positive Integer>> optionalMap,
        @Schema(description = "d") List<@Size(max = 4) List<String>> outer,
        @Schema(description = "d") List<List<@Size(max = 4) String>> inner,
        @Schema(description = "d") List<Optional<@Positive BigDecimal>> optionals,
        @Schema(description = "d") List<@Size(max = 2) Map<String, Integer>> maps,
        @Schema(description = "d") Map<String, List<@Size(max = 4) String>> lists,
        @Schema(description = "d") List<@Size(max = 4) String>[] array,
        @Schema(description = "d") List<@Size(max = 4) String[]> arrays,
        @Schema(description = "d") Optional<@Size(max = 4) String[]> optionalArray,
        @Schema(description = "d") @Size(max = 4) String[] strings,
        @Schema(description = "d") @Size(max = 4) String[][] grid,
        @Schema(description = "d") @NotEmpty Map<String, Integer> notEmpty,
        @Schema(description = "d") List<@NotNull String> notNull,
        @Schema(description = "d") List<String> plain,
        @Schema(description = "d") Map<String, Integer> plainMap) {
      return "";
    }

    @ClewTool(description = "Boxed parameter")
    public String box(@Schema(description = "d") Box<@Size(max = 4) String> box) {
      return "";
    }

    @ClewTool(description = "Boxed component")
    public String boxed(@Schema(description = "d") Boxed value) {
      return "";
    }

    @ClewTool(description = "Boxes component")
    public String boxes(@Schema(description = "d") Boxes value) {
      return "";
    }

    @ClewTool(description = "Number keys parameter")
    public String numberKeys(@Schema(description = "d") Map<@Positive Integer, String> map) {
      return "";
    }

    @ClewTool(description = "Number keys component")
    public String numberKeysComponent(@Schema(description = "d") NumberKeys value) {
      return "";
    }

    @ClewTool(description = "Wildcard")
    public String wildcard(@Schema(description = "d") List<? extends @Size(max = 4) String> list) {
      return "";
    }

    @ClewTool(description = "Bytes")
    public String bytes(@Schema(description = "d") List<@Size(max = 4) byte[]> list) {
      return "";
    }

    @ClewTool(description = "Box in a map")
    public String boxInMap(@Schema(description = "d") Map<String, Box<@Size(max = 4) String>> map) {
      return "";
    }

    @ClewTool(description = "Box in an array")
    public String boxInArray(@Schema(description = "d") Box<@Size(max = 4) String>[] array) {
      return "";
    }

    @ClewTool(description = "Box in an optional")
    public String boxInOptional(
        @Schema(description = "d") Optional<Box<@Size(max = 4) String>> optional) {
      return "";
    }

    @ClewTool(description = "Pair")
    public String pair(@Schema(description = "d") Pair<String, @Size(max = 4) String> pair) {
      return "";
    }

    @ClewTool(description = "Subclasses")
    public String subclasses(
        @Schema(description = "d") Tagged<String, @Size(max = 4) String> tagged,
        @Schema(description = "d") ByName<@Size(max = 4) String> byName,
        @Schema(description = "d") Swapped<@Size(max = 4) String, @Size(max = 3) String> swapped,
        @Schema(description = "d") Multi<@Size(max = 3) String, String> multi) {
      return "";
    }

    @ClewTool(description = "Subclass components")
    public String subclassComponents(@Schema(description = "d") Subclasses value) {
      return "";
    }

    @ClewTool(description = "Multi")
    public String multi(@Schema(description = "d") Multi<String, @Size(max = 4) String> map) {
      return "";
    }

    @ClewTool(description = "Deep")
    public String deep(@Schema(description = "d") Deep<@Size(max = 4) String> map) {
      return "";
    }

    @ClewTool(description = "Ranked")
    public String ranked(@Schema(description = "d") Ranked<@Size(max = 4) String> ranked) {
      return "";
    }

    @ClewTool(description = "Multi component")
    public String multiComponent(@Schema(description = "d") Multis value) {
      return "";
    }

    @ClewTool(description = "Grid")
    public String gridList(@Schema(description = "d") Grid<@Size(max = 4) String> grid) {
      return "";
    }

    @ClewTool(description = "Grid component")
    public String gridComponent(@Schema(description = "d") Grids value) {
      return "";
    }

    @ClewTool(description = "Dimensions")
    public String dimensions(
        @Schema(description = "d") String @Size(max = 2) [] outer,
        @Schema(description = "d") String[] @Size(max = 3) [] inner,
        @Schema(description = "d") byte @Size(max = 5) [] bytes,
        @Schema(description = "d") @Size(max = 5) byte[] declared) {
      return "";
    }

    @ClewTool(description = "Dimension components")
    public String dimensionComponents(@Schema(description = "d") Dimensions value) {
      return "";
    }

    @ClewTool(description = "Wildcard in a result")
    public Wild wildResult() {
      return new Wild(List.of());
    }

    @ClewTool(description = "Boxed bean")
    public String boxedBean(@Schema(description = "d") BoxedBean value) {
      return "";
    }

    @ClewTool(description = "Not null in a box")
    public String notNullBox(@Schema(description = "d") Box<@NotNull String> box) {
      return "";
    }

    @ClewTool(description = "Any values")
    public String anyValues(@Schema(description = "d") Map<@Size(max = 4) String, Object> map) {
      return "";
    }

    @ClewTool(description = "Composed")
    public String composed(@Schema(description = "d") Composed value) {
      return "";
    }

    @ClewTool(description = "Described")
    public String described(@Schema(description = "d") Described value) {
      return "";
    }

    @ClewTool(description = "Bean")
    public String bean(@Schema(description = "d") Bean value) {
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

  /** The properties of the tool's single argument, a record or bean. */
  private JsonNode components(String tool) {
    return generator.inputSchema(signature(tool)).at("/properties/value/properties");
  }

  @Nested
  class A_constraint_on_a_type_argument {

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = {
          "optional | /exclusiveMinimum | 0",
          "code | /maxLength | 4",
          "code | /pattern | ^(?:[A-Z]+)$(?![\\s\\S])",
          "list | /items/maxLength | 4",
          "values | /additionalProperties/exclusiveMinimum | 0",
          "keys | /propertyNames/maxLength | 4",
          "optionalList | /maxItems | 4",
          "listInOptional | /items/maxLength | 4",
          "optionalMap | /propertyNames/maxLength | 3",
          "optionalMap | /additionalProperties/exclusiveMinimum | 0",
          "outer | /items/maxItems | 4",
          "inner | /items/items/maxLength | 4",
          "optionals | /items/exclusiveMinimum | 0",
          "maps | /items/maxProperties | 2",
          "lists | /additionalProperties/items/maxLength | 4",
          "array | /items/items/maxLength | 4",
          "arrays | /items/items/maxLength | 4",
          "optionalArray | /items/maxLength | 4",
          "strings | /maxItems | 4",
          "grid | /maxItems | 4",
          "notEmpty | /minProperties | 1",
        })
    void is_written_where_the_value_is(String name, String pointer, String expected) {
      JsonNode parameter = generator.inputSchema(signature("parameters")).at("/properties/" + name);
      JsonNode component = components("component").get(name);
      JsonNode result =
          generator.outputSchema(signature("component")).orElseThrow().at("/properties/" + name);

      assertThat(parameter.at(pointer).asString()).as("parameter " + parameter).isEqualTo(expected);
      assertThat(component.at(pointer).asString()).as("component " + component).isEqualTo(expected);
      assertThat(result.at(pointer).asString()).as("result " + result).isEqualTo(expected);
    }

    /** Not the maps: the record names one map type often, so it is a shared definition there. */
    @ParameterizedTest
    @ValueSource(
        strings = {
          "optional",
          "code",
          "list",
          "optionalList",
          "listInOptional",
          "outer",
          "inner",
          "optionals",
          "lists",
          "array",
          "arrays",
          "optionalArray",
          "strings",
          "grid",
          "notNull",
          "plain"
        })
    void gives_a_parameter_the_schema_a_component_gets(String name) {
      JsonNode parameter = generator.inputSchema(signature("parameters")).at("/properties/" + name);

      assertThat(parameter).isEqualTo(components("component").get(name));
    }

    @Test
    void constrains_only_the_value_it_is_on() {
      JsonNode parameters = generator.inputSchema(signature("parameters")).get("properties");

      assertThat(parameters.at("/optionalList/items")).hasToString("{\"type\":\"string\"}");
      assertThat(parameters.at("/strings/items")).hasToString("{\"type\":\"string\"}");
      assertThat(parameters.at("/grid/items"))
          .hasToString("{\"type\":\"array\",\"items\":{\"type\":\"string\"}}");
      assertThat(parameters.at("/plain/items")).hasToString("{\"type\":\"string\"}");
      assertThat(parameters.at("/notNull/items")).hasToString("{\"type\":\"string\"}");
      assertThat(parameters.at("/plainMap/additionalProperties"))
          .hasToString("{\"type\":\"integer\"}");
    }

    @Test
    void refuses_a_value_that_breaks_it_and_accepts_null_for_an_optional() {
      JsonNode optional = generator.inputSchema(signature("parameters")).at("/properties/optional");
      SchemaValidator validator = SchemaValidator.compile((ObjectNode) optional);

      assertThat(validator.validate(mapper.readTree("-1"))).hasSize(1);
      assertThat(validator.validate(mapper.readTree("1"))).isEmpty();
      assertThat(validator.validate(mapper.readTree("null"))).isEmpty();
    }

    @Test
    void joins_what_an_array_schema_says_of_the_items() {
      JsonNode items = components("described").at("/tags/items");

      assertThat(items.get("minLength").asInt()).isEqualTo(2);
      assertThat(items.get("maxLength").asInt()).isEqualTo(4);
      assertThat(items.get("description").asString()).isEqualTo("One tag");
    }

    @ParameterizedTest
    @CsvSource({
      "tagged, /additionalProperties/maxLength, 4",
      "byName, /additionalProperties/maxLength, 4",
      "swapped, /additionalProperties/maxLength, 4",
      "swapped, /propertyNames/maxLength, 3",
      "multi, /propertyNames/maxLength, 3",
    })
    void of_a_map_subclass_is_written_where_the_map_uses_it(
        String name, String pointer, int expected) {
      JsonNode parameter = generator.inputSchema(signature("subclasses")).at("/properties/" + name);
      JsonNode component = components("subclassComponents").get(name);

      assertThat(parameter.at(pointer).asInt()).as("parameter " + parameter).isEqualTo(expected);
      assertThat(component.at(pointer).asInt()).as("component " + component).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({"outer, /maxItems, 2", "inner, /items/maxItems, 3"})
    void may_sit_on_an_array_dimension(String name, String pointer, int expected) {
      JsonNode parameter = generator.inputSchema(signature("dimensions")).at("/properties/" + name);
      JsonNode component = components("dimensionComponents").get(name);

      assertThat(parameter.at(pointer).asInt()).as("parameter " + parameter).isEqualTo(expected);
      assertThat(component.at(pointer).asInt()).as("component " + component).isEqualTo(expected);
    }

    @Test
    void on_the_brackets_of_a_byte_array_means_what_it_does_on_the_declaration() {
      JsonNode parameters = generator.inputSchema(signature("dimensions")).get("properties");
      JsonNode components = components("dimensionComponents");

      assertThat(parameters.get("bytes")).isEqualTo(parameters.get("declared"));
      assertThat(components.get("bytes")).isEqualTo(components.get("declared"));
    }

    @Test
    void may_be_composed_of_others_on_a_component() {
      assertThat(components("composed").at("/codes/items/maxLength").asInt()).isEqualTo(4);
    }

    @Test
    void on_a_map_adds_only_what_it_says() {
      JsonNode parameters = generator.inputSchema(signature("parameters")).get("properties");
      JsonNode anyValues = generator.inputSchema(signature("anyValues")).at("/properties/map");

      assertThat(parameters.get("values").has("propertyNames")).isFalse();
      assertThat(anyValues.at("/propertyNames/maxLength").asInt()).isEqualTo(4);
      assertThat(anyValues.has("additionalProperties")).isFalse();
    }

    @Test
    void counts_on_the_getter_of_a_bean() {
      assertThat(components("bean").at("/tags/items/maxLength").asInt()).isEqualTo(4);
    }
  }

  @Nested
  class A_constraint_no_keyword_can_carry {

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = {
          "box | parameter 'box' | @Size | Box",
          "boxed | component box of record Boxed | @Size | Box",
          "boxes | component boxes of record Boxes | @Size | Box",
          "numberKeys | parameter 'map' | @Positive | Map",
          "numberKeysComponent | component map of record NumberKeys | @Positive | Map",
          "wildcard | parameter 'list' | @Size | a wildcard of the type List",
          "bytes | parameter 'list' | @Size | byte[]",
          "boxInMap | parameter 'map' | @Size | Box",
          "boxInArray | parameter 'array' | @Size | Box",
          "boxInOptional | parameter 'optional' | @Size | Box",
          "pair | parameter 'pair' | @Size | Pair",
          "multi | parameter 'map' | @Size | Multi",
          "deep | parameter 'map' | @Size | Deep",
          "ranked | parameter 'ranked' | @Size | Ranked",
          "multiComponent | component multi of record Multis | @Size | Multi",
          "gridList | parameter 'grid' | @Size | Grid",
          "gridComponent | component grid of record Grids | @Size | Grid",
          "boxedBean | field box of class BoxedBean | @Size | Box",
        })
    void fails_startup_naming_the_value_and_the_constraint(
        String tool, String where, String constraint, String type) {
      ToolSignature signature = signature(tool);

      assertThatThrownBy(() -> generator.inputSchema(signature))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("Tools." + tool)
          .hasMessageContaining(where)
          .hasMessageContaining(constraint)
          .hasMessageContaining(type)
          .hasMessageContaining("remove it");
    }

    @Test
    void fails_startup_when_only_the_result_has_it() {
      ToolSignature signature = signature("wildResult");

      assertThatThrownBy(() -> generator.outputSchema(signature))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("Tools.wildResult")
          .hasMessageContaining("component list of record Wild");
    }

    @Test
    void is_not_one_that_never_has_a_keyword() {
      JsonNode content =
          generator.inputSchema(signature("notNullBox")).at("/properties/box/properties/content");

      assertThat(content.get("type").asString()).isEqualTo("string");
    }
  }
}
