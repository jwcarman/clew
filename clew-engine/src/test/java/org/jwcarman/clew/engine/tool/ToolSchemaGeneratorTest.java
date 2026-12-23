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

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonIncludeProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import java.util.stream.DoubleStream;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.ClewParam;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.ClewToolContext;
import org.jwcarman.clew.api.tool.ToolResult;
import org.jwcarman.clew.engine.handler.HandlerInvoker;
import org.jwcarman.clew.model.content.ContentBlock;
import org.jwcarman.clew.model.content.ImageContent;
import org.jwcarman.clew.model.content.TextContent;
import org.jwcarman.clew.model.tool.CallToolResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ToolSchemaGeneratorTest {

  record Money(
      @Schema(description = "The currency") String currency,
      @Schema(description = "The amount") long amount) {}

  record Pair(@Schema(description = "The a") Money a, @Schema(description = "The b") Money b) {}

  record Item(
      @Schema(description = "The sku") String sku, @Schema(description = "The qty") int qty) {}

  record Page<T>(List<T> items, int total) {}

  /** An iterable bean with a property, described as the bean it is. */
  public static final class Shelf implements Iterable<Item> {
    private final String label;

    Shelf(String label) {
      this.label = label;
    }

    public String getLabel() {
      return label;
    }

    @Override
    public Iterator<Item> iterator() {
      return List.<Item>of().iterator();
    }
  }

  record Weather(
      @Schema(description = "The temp c") @JsonProperty("temp_c") double tempC,
      @Schema(description = "The secret") @JsonIgnore String secret,
      @Schema(description = "The sky") Sky sky) {}

  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  record Forecast(
      @Schema(description = "The days ahead") int daysAhead,
      @Schema(description = "The summary text") String summaryText) {}

  /** Undoes {@link Weather}'s {@code temp_c} rename. */
  abstract static class WeatherMixin {
    @JsonProperty("tempC")
    double tempC;
  }

  /** No naming annotation: only a mapper-wide naming strategy renames its members. */
  record Shipment(
      @Schema(description = "The tracking number") String trackingNumber,
      @Schema(description = "The item count") int itemCount) {}

  enum Sky {
    @JsonProperty("clear-sky")
    CLEAR,
    @JsonProperty("cloudy")
    CLOUDS
  }

  static class Tools {
    @ClewTool(description = "Transfer")
    public String transfer(
        @Schema(description = "The from") Money from, @Schema(description = "The to") Money to) {
      return "";
    }

    @ClewTool(description = "Pair")
    public String pair(@Schema(description = "The pair") Pair pair) {
      return "";
    }

    @ClewTool(description = "Order")
    public String order(@Schema(description = "The items") List<Item> items) {
      return "";
    }

    @ClewTool(description = "Mixed")
    public String mixed(
        @Schema(description = "The city to look up") String city,
        @Schema(description = "The days") @Nullable Integer days,
        @Schema(description = "The units") Optional<String> units) {
      return city;
    }

    @ClewTool(description = "No args")
    public String noArgs() {
      return "";
    }

    @ClewTool(description = "Item")
    public Item item() {
      return null;
    }

    @ClewTool(description = "Item list")
    public List<Item> itemList() {
      return List.of();
    }

    @ClewTool(description = "Report")
    public String report(
        @Schema(description = "The weather") Weather weather,
        @Schema(description = "The forecast") Forecast forecast) {
      return "";
    }

    @ClewTool(description = "Weather")
    public Weather weather() {
      return null;
    }

    @ClewTool(description = "Typed")
    public ToolResult<Weather> typedWeather() {
      return null;
    }

    @ClewTool(description = "Typed page")
    public ToolResult<Page<Item>> typedPage() {
      return null;
    }

    @ClewTool(description = "Page")
    public Page<Item> plainPage() {
      return null;
    }

    @ClewTool(description = "Wildcard typed")
    public ToolResult<?> wildcardTyped() {
      return null;
    }

    @ClewTool(description = "Object typed")
    public ToolResult<Object> objectTyped() {
      return null;
    }

    @ClewTool(description = "Text typed")
    public ToolResult<String> textTyped() {
      return null;
    }

    @ClewTool(description = "Block typed")
    public ToolResult<TextContent> blockTyped() {
      return null;
    }

    @ClewTool(description = "Call typed")
    public ToolResult<CallToolResult> callTyped() {
      return null;
    }

    @ClewTool(description = "Json typed")
    public ToolResult<JsonNode> jsonTyped() {
      return null;
    }

    @ClewTool(description = "Void typed")
    public ToolResult<Void> voidTyped() {
      return null;
    }

    @ClewTool(description = "Item stream")
    public Stream<Item> itemStream() {
      return Stream.empty();
    }

    @ClewTool(description = "Shelf")
    public Shelf shelf() {
      return new Shelf("top");
    }

    @ClewTool(description = "Item iterator")
    public Iterator<Item> itemIterator() {
      return List.<Item>of().iterator();
    }

    @ClewTool(description = "Bounded stream")
    public Stream<? extends Item> boundedStream() {
      return Stream.empty();
    }

    @ClewTool(description = "Wildcard stream")
    public Stream<?> wildcardStream() {
      return Stream.empty();
    }

    @ClewTool(description = "Super list")
    public List<? super Item> superList() {
      return List.of();
    }

    @ClewTool(description = "Object list")
    public List<Object> objectList() {
      return List.of();
    }

    @ClewTool(description = "Ints")
    public IntStream ints() {
      return IntStream.empty();
    }

    @ClewTool(description = "Integer list")
    public List<Integer> integerList() {
      return List.of();
    }

    @ClewTool(description = "Longs")
    public LongStream longs() {
      return LongStream.empty();
    }

    @ClewTool(description = "Long list")
    public List<Long> longList() {
      return List.of();
    }

    @ClewTool(description = "Doubles")
    public DoubleStream doubles() {
      return DoubleStream.empty();
    }

    @ClewTool(description = "Double list")
    public List<Double> doubleList() {
      return List.of();
    }

    @ClewTool(description = "Block stream")
    public Stream<TextContent> blockStream() {
      return Stream.empty();
    }

    @ClewTool(description = "Block iterator")
    public Iterator<ContentBlock> blockIterator() {
      return List.<ContentBlock>of().iterator();
    }

    @ClewTool(description = "Stream typed")
    public ToolResult<Stream<Item>> streamTyped() {
      return null;
    }

    @ClewTool(description = "Block stream typed")
    public ToolResult<Stream<ImageContent>> blockStreamTyped() {
      return null;
    }

    @ClewTool(description = "Chars typed")
    public ToolResult<CharSequence> charsTyped() {
      return null;
    }

    @ClewTool(description = "Builder typed")
    public ToolResult<StringBuilder> builderTyped() {
      return null;
    }

    @ClewTool(description = "Count typed")
    public ToolResult<Integer> countTyped() {
      return null;
    }

    @ClewTool(description = "List typed")
    public ToolResult<List<Item>> listTyped() {
      return null;
    }

    @ClewTool(description = "Map typed")
    public ToolResult<Map<String, Item>> mapTyped() {
      return null;
    }

    @ClewTool(description = "Content block typed")
    public ToolResult<ContentBlock> contentBlockTyped() {
      return null;
    }

    @ClewTool(description = "Block list typed")
    public ToolResult<List<TextContent>> blockListTyped() {
      return null;
    }

    @ClewTool(description = "Block array typed")
    public ToolResult<ImageContent[]> blockArrayTyped() {
      return null;
    }

    @ClewTool(description = "Optional typed")
    public ToolResult<Optional<Weather>> optionalTyped() {
      return null;
    }

    @ClewTool(description = "Future typed")
    public ToolResult<CompletableFuture<Weather>> futureTyped() {
      return null;
    }

    @ClewTool(description = "Publisher typed")
    public ToolResult<Flow.Publisher<Weather>> publisherTyped() {
      return null;
    }

    @ClewTool(description = "Nested typed")
    public ToolResult<ToolResult<Weather>> nestedTyped() {
      return null;
    }

    @ClewTool(description = "Forecast")
    public Forecast forecast() {
      return null;
    }

    @ClewTool(description = "Bounded items")
    public List<? extends Item> boundedItems() {
      return List.of();
    }

    @ClewTool(description = "Anything")
    public Map<String, ?> anything() {
      return Map.of();
    }

    @ClewTool(description = "Page")
    public Page<Item> page() {
      return null;
    }

    @ClewTool(description = "Item map")
    public Map<String, Item> itemMap() {
      return Map.of();
    }

    @ClewTool(description = "Count")
    public int count() {
      return 0;
    }

    @ClewTool(description = "Nothing")
    public void nothing() {
      // returns nothing
    }

    @ClewTool(description = "With context")
    public String withContext(@Schema(description = "The city") String city, ClewToolContext ctx) {
      return city;
    }

    @ClewTool(description = "Text")
    public String text() {
      return "";
    }

    @ClewTool(description = "Chars")
    public CharSequence chars() {
      return "";
    }

    @ClewTool(description = "Text content")
    public TextContent textContent() {
      return null;
    }

    @ClewTool(description = "Content block")
    public ContentBlock contentBlock() {
      return null;
    }

    @ClewTool(description = "Builder")
    public StringBuilder builder() {
      return null;
    }

    @ClewTool(description = "Block list")
    public List<ContentBlock> blockList() {
      return List.of();
    }

    @ClewTool(description = "Text list")
    public List<TextContent> textList() {
      return List.of();
    }

    @ClewTool(description = "Block set")
    public Set<? extends ContentBlock> blockSet() {
      return Set.of();
    }

    @ClewTool(description = "Block collection")
    public Collection<ImageContent> blockCollection() {
      return List.of();
    }

    @ClewTool(description = "Block array")
    public TextContent[] blockArray() {
      return new TextContent[0];
    }

    @ClewTool(description = "Call tool result")
    public CallToolResult callToolResult() {
      return null;
    }

    @ClewTool(description = "Object")
    public Object object() {
      return null;
    }

    @ClewTool(description = "Json")
    public JsonNode json() {
      return null;
    }

    @ClewTool(description = "Routed")
    public String routed(
        @Schema(description = "The region") @ClewParam(header = "Region") String region,
        @Schema(description = "The priority") @ClewParam(header = "Priority") int priority,
        @Schema(description = "The verbose") @ClewParam(header = "Verbose")
            Optional<Boolean> verbose,
        @Schema(description = "The sky") @ClewParam(header = "Sky") Sky sky,
        @Schema(description = "The query") String query) {
      return query;
    }

    @ClewTool(description = "Shared sky")
    public String sharedSky(
        @Schema(description = "The from") @ClewParam(header = "From") Sky from,
        @Schema(description = "The to") Sky to) {
      return "";
    }

    @ClewTool(description = "Renamed")
    public String renamed(
        @Schema(description = "The city") @ClewParam(name = "city_name", header = "City")
            String city) {
      return city;
    }

    @ClewTool(description = "Header on double")
    public String headerOnDouble(
        @Schema(description = "The ratio") @ClewParam(header = "Ratio") double ratio) {
      return "";
    }

    @ClewTool(description = "Header on record")
    public String headerOnRecord(
        @Schema(description = "The item") @ClewParam(header = "Item") Item item) {
      return "";
    }

    @ClewTool(description = "Header on list")
    public String headerOnList(
        @Schema(description = "The skus") @ClewParam(header = "Skus") List<String> skus) {
      return "";
    }

    @ClewTool(description = "Pair result")
    public Pair pairResult() {
      return null;
    }

    @ClewTool(description = "Header on object")
    public String headerOnObject(
        @Schema(description = "The anything") @ClewParam(header = "Anything") Object anything) {
      return "";
    }

    @ClewTool(description = "Json object")
    public ObjectNode jsonObject() {
      return null;
    }

    @ClewTool(description = "Ship")
    public Shipment ship(@Schema(description = "The shipment") Shipment shipment) {
      return shipment;
    }
  }

  private final ObjectMapper mapper = JsonMapper.builder().build();
  private final ToolSchemaGenerator generator = new ToolSchemaGenerator(mapper);

  private static ToolSignature signature(String name) {
    Method method =
        Arrays.stream(Tools.class.getMethods())
            .filter(m -> m.getName().equals(name))
            .findFirst()
            .orElseThrow();
    return ToolSignature.of(method, Tools.class);
  }

  private ObjectNode input(String name) {
    return generator.inputSchema(signature(name));
  }

  private ObjectNode output(String name) {
    return generator.outputSchema(signature(name)).orElseThrow();
  }

  /** Asserts every {@code $ref} under {@code root} is a local pointer to a node that exists. */
  static void assertAllRefsResolve(JsonNode root) {
    List<String> refs = new ArrayList<>();
    collectRefs(root, refs);
    for (String ref : refs) {
      assertThat(ref).as("local ref").startsWith("#");
      assertThat(root.at(ref.substring(1)).isMissingNode()).as("target of " + ref).isFalse();
    }
  }

  private static void collectRefs(JsonNode node, List<String> refs) {
    if (node.isObject()) {
      node.properties()
          .forEach(e -> {
            if (e.getKey().equals("$ref") && e.getValue().isString()) {
              refs.add(e.getValue().asString());
            } else {
              collectRefs(e.getValue(), refs);
            }
          });
    } else if (node.isArray()) {
      node.forEach(child -> collectRefs(child, refs));
    }
  }

  /** Follows a {@code $ref} at {@code node}, if any, to its target. */
  private static JsonNode deref(JsonNode root, JsonNode node) {
    JsonNode ref = node.get("$ref");
    return ref == null ? node : root.at(ref.asString().substring(1));
  }

  @Nested
  class Input_schema {

    @Test
    void is_an_object_schema_with_properties() {
      var schema = input("mixed");

      assertThat(schema.get("type").asString()).isEqualTo("object");
      assertThat(schema.get("properties").propertyNames()).containsExactly("city", "days", "units");
    }

    @Test
    void shared_type_across_parameters_emits_defs() {
      var schema = input("transfer");

      assertThat(schema.at("/$defs/Money").isObject()).isTrue();
      assertThat(schema.at("/properties/from/$ref").asString()).isEqualTo("#/$defs/Money");
      assertThat(schema.at("/properties/to/$ref").asString()).isEqualTo("#/$defs/Money");
      assertAllRefsResolve(schema);
    }

    @Test
    void repeated_type_inside_one_record_emits_defs() {
      var schema = input("pair");

      assertThat(schema.at("/$defs/Money").isObject()).isTrue();
      var pair = deref(schema, schema.at("/properties/pair"));
      assertThat(pair.at("/properties/a/$ref").asString()).isEqualTo("#/$defs/Money");
      assertThat(pair.at("/properties/b/$ref").asString()).isEqualTo("#/$defs/Money");
      assertAllRefsResolve(schema);
    }

    @Test
    void generic_list_describes_element_type() {
      var schema = input("order");

      var items = schema.at("/properties/items");
      assertThat(items.get("type").asString()).isEqualTo("array");
      var element = deref(schema, items.get("items"));
      assertThat(element.get("properties").propertyNames()).contains("sku", "qty");
      assertAllRefsResolve(schema);
    }

    @Test
    void required_list_matches_signature() {
      var schema = input("mixed");

      assertThat(schema.get("required").valueStream().map(JsonNode::asString))
          .containsExactly("city");
    }

    @Test
    void an_optional_argument_is_not_required() {
      var schema = input("mixed");

      assertThat(schema.get("required").valueStream().map(JsonNode::asString))
          .isNotEmpty()
          .doesNotContain("units");
    }

    @Test
    void a_nullable_argument_is_not_required() {
      var schema = input("mixed");

      assertThat(schema.get("required").valueStream().map(JsonNode::asString))
          .isNotEmpty()
          .doesNotContain("days");
    }

    @Test
    void optional_parameter_is_described_by_its_element_type_or_null() {
      var schema = input("mixed");

      assertThat(schema.at("/properties/units/type").valueStream().map(JsonNode::asString))
          .containsExactly("string", "null");
    }

    @Test
    void a_schema_description_on_a_tool_parameter_reaches_the_input_schema() {
      var schema = input("mixed");

      assertThat(schema.at("/properties/city/description").asString())
          .isEqualTo("The city to look up");
    }

    @Test
    void context_parameter_is_absent_from_the_input_schema() {
      var schema = input("withContext");

      assertThat(schema.get("properties").propertyNames()).containsExactly("city");
      assertThat(schema.get("required"))
          .containsExactly(mapper.getNodeFactory().stringNode("city"));
      assertThat(schema.has("$defs")).isFalse();
    }

    @Test
    void no_defs_or_required_when_there_is_nothing_to_put_in_them() {
      var schema = input("noArgs");

      assertThat(schema.has("$defs")).isFalse();
      assertThat(schema.has("required")).isFalse();
      assertThat(schema.get("properties").isEmpty()).isTrue();
    }
  }

  @Nested
  class Header_parameters {

    @Test
    void header_parameter_carries_x_mcp_header() {
      var schema = input("routed");

      assertThat(schema.at("/properties/region/x-mcp-header").asString()).isEqualTo("Region");
      assertThat(schema.at("/properties/region/type").asString()).isEqualTo("string");
      assertThat(schema.at("/properties/query").has("x-mcp-header")).isFalse();
    }

    @Test
    void clew_param_name_and_header_still_apply() {
      var schema = input("renamed");

      assertThat(schema.get("properties").propertyNames()).containsExactly("city_name");
      assertThat(schema.at("/properties/city_name/x-mcp-header").asString()).isEqualTo("City");
      assertThat(schema.at("/properties/city_name/description").asString()).isEqualTo("The city");
      assertThat(schema.get("required").valueStream().map(JsonNode::asString))
          .containsExactly("city_name");
    }

    @Test
    void integer_boolean_and_enum_parameters_may_carry_a_header() {
      var schema = input("routed");

      assertThat(schema.at("/properties/priority/x-mcp-header").asString()).isEqualTo("Priority");
      assertThat(schema.at("/properties/priority/type").asString()).isEqualTo("integer");
      assertThat(schema.at("/properties/verbose/x-mcp-header").asString()).isEqualTo("Verbose");
      assertThat(schema.at("/properties/verbose/type").asString()).isEqualTo("boolean");
      assertThat(schema.at("/properties/sky/x-mcp-header").asString()).isEqualTo("Sky");
      assertThat(schema.at("/properties/sky/type").asString()).isEqualTo("string");
    }

    @Test
    void a_header_property_states_its_type_in_place_even_when_the_type_is_shared() {
      var schema = input("sharedSky");

      assertThat(schema.at("/properties/from/type").asString()).isEqualTo("string");
      assertThat(schema.at("/properties/from/x-mcp-header").asString()).isEqualTo("From");
      assertThat(schema.at("/properties/from").has("$ref")).isFalse();
      assertThat(schema.at("/properties/to/$ref").asString()).isEqualTo("#/$defs/Sky");
      assertAllRefsResolve(schema);
    }

    @Test
    void a_number_parameter_cannot_carry_a_header() {
      var sig = signature("headerOnDouble");

      assertThatThrownBy(() -> generator.inputSchema(sig))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(Tools.class.getName() + ".headerOnDouble")
          .hasMessageContaining("'ratio'")
          .hasMessageContaining("number");
    }

    @Test
    void a_record_parameter_cannot_carry_a_header() {
      var sig = signature("headerOnRecord");

      assertThatThrownBy(() -> generator.inputSchema(sig))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("'item'")
          .hasMessageContaining("string, integer or boolean");
    }

    @Test
    void a_list_parameter_cannot_carry_a_header() {
      var sig = signature("headerOnList");

      assertThatThrownBy(() -> generator.inputSchema(sig))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("'skus'")
          .hasMessageContaining("array");
    }
  }

  @Nested
  class Jackson_annotations {

    @Test
    void input_schema_advertises_json_property_names_and_omits_ignored_members() {
      var schema = input("report");

      var weather = deref(schema, schema.at("/properties/weather"));
      assertThat(weather.get("properties").propertyNames())
          .containsExactlyInAnyOrder("temp_c", "sky");
      assertAllRefsResolve(schema);
    }

    @Test
    void input_schema_honours_json_naming() {
      var schema = input("report");

      var forecast = deref(schema, schema.at("/properties/forecast"));
      assertThat(forecast.get("properties").propertyNames())
          .containsExactlyInAnyOrder("days_ahead", "summary_text");
    }

    @Test
    void enum_values_use_json_property_names() {
      var schema = input("report");

      var sky =
          deref(schema, deref(schema, schema.at("/properties/weather")).at("/properties/sky"));
      assertThat(sky.get("enum").valueStream().map(JsonNode::asString))
          .containsExactlyInAnyOrder("clear-sky", "cloudy");
    }

    @Test
    void output_schema_advertises_json_property_names_and_omits_ignored_members() {
      var schema = output("weather");

      var weather = deref(schema, schema);
      assertThat(weather.get("properties").propertyNames())
          .containsExactlyInAnyOrder("temp_c", "sky");
      assertAllRefsResolve(schema);
    }

    @Test
    void output_schema_honours_json_naming() {
      var schema = output("forecast");

      assertThat(deref(schema, schema).get("properties").propertyNames())
          .containsExactlyInAnyOrder("days_ahead", "summary_text");
    }
  }

  @Nested
  class Output_schema {

    @Test
    void output_schema_for_bounded_wildcard_list_describes_the_bound() {
      var schema = output("boundedItems");

      assertThat(schema.get("type").asString()).isEqualTo("array");
      var element = deref(schema, schema.get("items"));
      assertThat(element.get("properties").propertyNames()).contains("sku", "qty");
      assertAllRefsResolve(schema);
    }

    @Test
    void output_schema_for_unbounded_wildcard_map_is_an_object() {
      var schema = output("anything");

      assertThat(schema.get("type").asString()).isEqualTo("object");
      assertAllRefsResolve(schema);
    }

    @Test
    void output_schema_for_record_result() {
      var schema = output("item");

      var item = deref(schema, schema);
      assertThat(item.get("type").asString()).isEqualTo("object");
      assertThat(item.get("properties").propertyNames()).contains("sku", "qty");
      assertAllRefsResolve(schema);
    }

    @Test
    void output_schema_for_generic_list_result() {
      var schema = output("itemList");

      assertThat(schema.get("type").asString()).isEqualTo("array");
      var element = deref(schema, schema.get("items"));
      assertThat(element.get("properties").propertyNames()).contains("sku", "qty");
      assertAllRefsResolve(schema);
    }

    @Test
    void output_schema_for_generic_record_describes_its_type_argument() {
      var schema = output("page");

      var page = deref(schema, schema);
      var items = page.at("/properties/items");
      assertThat(items.get("type").asString()).isEqualTo("array");
      var element = deref(schema, items.get("items"));
      assertThat(element.get("properties").propertyNames()).contains("sku", "qty");
      assertAllRefsResolve(schema);
    }

    @Test
    void output_schema_for_map_result() {
      var schema = output("itemMap");

      assertThat(schema.get("type").asString()).isEqualTo("object");
      assertAllRefsResolve(schema);
    }

    @Test
    void output_schema_for_primitive_result() {
      assertThat(output("count").get("type").asString()).isEqualTo("integer");
    }

    @Test
    void no_output_schema_for_string_void_content_block_and_call_tool_result() {
      assertThat(generator.outputSchema(signature("nothing"))).isEmpty();
      assertThat(generator.outputSchema(signature("text"))).isEmpty();
      assertThat(generator.outputSchema(signature("chars"))).isEmpty();
      assertThat(generator.outputSchema(signature("textContent"))).isEmpty();
      assertThat(generator.outputSchema(signature("contentBlock"))).isEmpty();
      assertThat(generator.outputSchema(signature("callToolResult"))).isEmpty();
      assertThat(generator.outputSchema(signature("builder"))).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"blockList", "textList", "blockSet", "blockCollection", "blockArray"})
    void no_output_schema_for_collections_and_arrays_of_content_blocks(String method) {
      assertThat(generator.outputSchema(signature(method))).isEmpty();
    }

    @Test
    void tool_result_output_schema_is_its_type_arguments() {
      assertThat(output("typedWeather")).isEqualTo(output("weather"));
      assertThat(output("typedPage")).isEqualTo(output("plainPage"));
    }

    @Test
    void wildcard_and_object_tool_results_have_no_output_schema() {
      assertThat(generator.outputSchema(signature("wildcardTyped"))).isEmpty();
      assertThat(generator.outputSchema(signature("objectTyped"))).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({
      "itemStream,itemList",
      "itemIterator,itemList",
      "boundedStream,itemList",
      "streamTyped,itemList",
      "wildcardStream,objectList",
      "superList,objectList",
      "ints,integerList",
      "longs,longList",
      "doubles,doubleList"
    })
    void a_stream_or_iterator_is_described_as_the_list_it_drains_to(String method, String list) {
      assertThat(output(method)).isEqualTo(output(list));
    }

    @Test
    void an_iterable_that_is_not_a_collection_is_described_as_itself() {
      assertThat(output("shelf").get("properties").propertyNames()).containsExactly("label");
    }

    @ParameterizedTest
    @ValueSource(strings = {"blockStream", "blockIterator"})
    void no_output_schema_for_a_stream_or_iterator_of_content_blocks(String method) {
      assertThat(generator.outputSchema(signature(method))).isEmpty();
    }

    @Test
    void tool_result_of_a_stream_of_content_blocks_fails_startup() {
      ToolSignature signature = signature("blockStreamTyped");

      assertThatThrownBy(() -> generator.outputSchema(signature))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("return the value directly, or build a CallToolResult");
    }

    @ParameterizedTest
    @ValueSource(strings = {"textTyped", "charsTyped", "builderTyped"})
    void tool_result_of_text_is_a_json_string(String method) {
      assertThat(output(method)).isEqualTo(mapper.readTree("{\"type\":\"string\"}"));
    }

    @Test
    void tool_result_of_a_json_node_has_no_output_schema() {
      assertThat(generator.outputSchema(signature("jsonTyped"))).isEmpty();
    }

    @Test
    void tool_result_of_a_scalar_a_list_or_a_map_is_described_as_its_value() {
      assertThat(output("countTyped").get("type").asString()).isEqualTo("integer");
      assertThat(output("listTyped")).isEqualTo(output("itemList"));
      assertThat(output("mapTyped")).isEqualTo(output("itemMap"));
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = {
          "voidTyped|return the value directly, or build a CallToolResult",
          "callTyped|return the value directly, or build a CallToolResult",
          "blockTyped|return the value directly, or build a CallToolResult",
          "contentBlockTyped|return the value directly, or build a CallToolResult",
          "blockListTyped|return the value directly, or build a CallToolResult",
          "blockArrayTyped|return the value directly, or build a CallToolResult",
          "optionalTyped|return the value instead of an Optional",
          "futureTyped|instead of a future",
          "publisherTyped|reactive publishers are not supported",
          "nestedTyped|a ToolResult cannot hold another ToolResult"
        })
    void tool_result_of_a_value_that_is_not_structured_data_fails_startup(
        String method, String fix) {
      ToolSignature signature = signature(method);

      assertThatThrownBy(() -> generator.outputSchema(signature))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(Tools.class.getName() + "." + method)
          .hasMessageContaining("ToolResult<")
          .hasMessageContaining(fix)
          .hasMessageNotContaining("JSON object");
    }

    @Test
    void no_output_schema_for_object_or_json_node() {
      assertThat(generator.outputSchema(signature("object"))).isEmpty();
      assertThat(generator.outputSchema(signature("json"))).isEmpty();
      assertThat(generator.outputSchema(signature("jsonObject"))).isEmpty();
    }
  }

  @Nested
  class Global_naming_strategy {

    private final ObjectMapper snakeCase =
        JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build();
    private final ToolSchemaGenerator snakeCaseGenerator = new ToolSchemaGenerator(snakeCase);

    @Test
    void global_snake_case_strategy_names_schema_properties() {
      var input = snakeCaseGenerator.inputSchema(signature("ship"));
      var output = snakeCaseGenerator.outputSchema(signature("ship")).orElseThrow();

      assertThat(deref(input, input.at("/properties/shipment")).get("properties").propertyNames())
          .containsExactlyInAnyOrder("tracking_number", "item_count");
      assertThat(deref(output, output).get("properties").propertyNames())
          .containsExactlyInAnyOrder("tracking_number", "item_count");
    }

    @Test
    void a_mixin_that_undoes_a_json_property_rename_wins_as_it_does_in_binding() {
      ObjectMapper mixedIn =
          JsonMapper.builder().addMixIn(Weather.class, WeatherMixin.class).build();
      var schema =
          new ToolSchemaGenerator(mixedIn).outputSchema(signature("weather")).orElseThrow();

      assertThat(deref(schema, schema).get("properties").propertyNames())
          .containsExactlyInAnyOrder("tempC", "sky");
      assertThat(mixedIn.valueToTree(new Weather(20, "x", Sky.CLEAR)).has("tempC")).isTrue();
    }

    @Test
    void binding_reads_the_advertised_snake_case_name() {
      var input = snakeCaseGenerator.inputSchema(signature("ship"));
      ObjectNode shipment = snakeCase.createObjectNode();
      for (String name :
          deref(input, input.at("/properties/shipment")).get("properties").propertyNames()) {
        if (name.startsWith("tracking")) {
          shipment.put(name, "1Z999");
        } else {
          shipment.put(name, 3);
        }
      }
      ObjectNode arguments = snakeCase.createObjectNode();
      arguments.set("shipment", shipment);
      HandlerInvoker invoker =
          new HandlerInvoker(signature("ship").handler(), new Tools(), snakeCase);

      Object bound = invoker.invoke(arguments, null);

      assertThat(bound).isEqualTo(new Shipment("1Z999", 3));
    }
  }

  @Nested
  class Properties_the_binding_mapper_drops {

    @JsonIgnoreProperties({"secret_code"})
    record SnakeIgnored(
        @Schema(description = "The name") String name,
        @Schema(description = "The secret code") String secretCode) {}

    @JsonIncludeProperties({"name"})
    record Included(
        @Schema(description = "The name") String name,
        @Schema(description = "The secret") String secret) {}

    record Overridden(
        @Schema(description = "The name") String name,
        @Schema(description = "The secret") String secret) {}

    record MixedIn(
        @Schema(description = "The name") String name,
        @Schema(description = "The secret") String secret) {}

    @JsonIncludeProperties({"name"})
    interface IncludeNameOnly {}

    @JsonIgnoreProperties(
        value = {"secret"},
        allowGetters = true)
    record WrittenNotRead(
        @Schema(description = "The name") String name,
        @Schema(description = "The secret") String secret) {}

    static class DropTools {
      @ClewTool(description = "Snake")
      public SnakeIgnored snake(@Schema(description = "The value") SnakeIgnored value) {
        return value;
      }

      @ClewTool(description = "Included")
      public Included included(@Schema(description = "The value") Included value) {
        return value;
      }

      @ClewTool(description = "Overridden")
      public Overridden overridden(@Schema(description = "The value") Overridden value) {
        return value;
      }

      @ClewTool(description = "Mixed in")
      public MixedIn mixedIn(@Schema(description = "The value") MixedIn value) {
        return value;
      }

      @ClewTool(description = "Written not read")
      public WrittenNotRead writtenNotRead(
          @Schema(description = "The value") WrittenNotRead value) {
        return value;
      }
    }

    private static ToolSignature drop(String name) {
      Method method =
          Arrays.stream(DropTools.class.getMethods())
              .filter(m -> m.getName().equals(name))
              .findFirst()
              .orElseThrow();
      return ToolSignature.of(method, DropTools.class);
    }

    private static List<String> inputNames(ObjectMapper binding, String tool) {
      ObjectNode input = new ToolSchemaGenerator(binding).inputSchema(drop(tool));
      return deref(input, input.at("/properties/value")).get("properties").propertyNames().stream()
          .toList();
    }

    private static List<String> outputNames(ObjectMapper binding, String tool) {
      ObjectNode output = new ToolSchemaGenerator(binding).outputSchema(drop(tool)).orElseThrow();
      return deref(output, output).get("properties").propertyNames().stream().toList();
    }

    @Test
    void class_level_ignore_by_the_strategy_name_is_not_advertised() {
      ObjectMapper snake =
          JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build();

      assertThat(inputNames(snake, "snake")).containsExactly("name");
      assertThat(outputNames(snake, "snake")).containsExactly("name");
      assertThat(snake.readValue("{\"name\":\"n\",\"secret_code\":\"s\"}", SnakeIgnored.class))
          .isEqualTo(new SnakeIgnored("n", null));
    }

    @Test
    void json_include_properties_is_honoured() {
      assertThat(inputNames(mapper, "included")).containsExactly("name");
      assertThat(outputNames(mapper, "included")).containsExactly("name");
    }

    @Test
    void config_override_ignorals_are_honoured() {
      ObjectMapper overridden =
          JsonMapper.builder()
              .withConfigOverride(
                  Overridden.class,
                  o -> o.setIgnorals(JsonIgnoreProperties.Value.forIgnoredProperties("secret")))
              .build();

      assertThat(inputNames(overridden, "overridden")).containsExactly("name");
      assertThat(outputNames(overridden, "overridden")).containsExactly("name");
    }

    @Test
    void a_mixin_with_include_properties_is_honoured() {
      ObjectMapper mixedIn =
          JsonMapper.builder().addMixIn(MixedIn.class, IncludeNameOnly.class).build();

      assertThat(inputNames(mixedIn, "mixedIn")).containsExactly("name");
      assertThat(outputNames(mixedIn, "mixedIn")).containsExactly("name");
    }

    @Test
    void a_property_ignored_only_for_reading_is_not_an_input() {
      assertThat(inputNames(mapper, "writtenNotRead")).containsExactly("name");
    }
  }

  @Nested
  class Inherited_and_one_sided_properties {

    public static class Base {
      @Schema(description = "The user name")
      public String userName;

      @Schema(description = "The secret code")
      public String secretCode;
    }

    @JsonIgnoreProperties({"secret_code"})
    public static class IgnoringSub extends Base {}

    @JsonIncludeProperties({"userName"})
    public static class IncludingSub extends Base {}

    public static class OverriddenSub extends Base {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public static class NamedSub extends Base {}

    public static class MixedInSub extends Base {}

    @JsonNaming(PropertyNamingStrategies.KebabCaseStrategy.class)
    interface KebabNames {}

    /** A property read under one name and written under another. */
    public static class Split {
      @Schema(description = "The value")
      private String value;

      @JsonProperty("out")
      public String getValue() {
        return value;
      }

      @JsonProperty("in")
      public void setValue(String value) {
        this.value = value;
      }
    }

    /** {@link Split} with its read name ignored: binding reads nothing. */
    @JsonIgnoreProperties({"in"})
    public static class SplitIgnoringIn {
      @Schema(description = "The value")
      private String value;

      @JsonProperty("out")
      public String getValue() {
        return value;
      }

      @JsonProperty("in")
      public void setValue(String value) {
        this.value = value;
      }
    }

    record ReadOnly(
        @Schema(description = "The name") String name,
        @Schema(description = "The secret") @JsonProperty(access = JsonProperty.Access.READ_ONLY)
            String secret) {}

    record WriteOnly(
        @Schema(description = "The name") String name,
        @Schema(description = "The secret") @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
            String secret) {}

    static class InheritingTools {
      @ClewTool(description = "Ignoring")
      public IgnoringSub ignoring(@Schema(description = "The value") IgnoringSub value) {
        return value;
      }

      @ClewTool(description = "Including")
      public IncludingSub including(@Schema(description = "The value") IncludingSub value) {
        return value;
      }

      @ClewTool(description = "Overridden")
      public OverriddenSub overridden(@Schema(description = "The value") OverriddenSub value) {
        return value;
      }

      @ClewTool(description = "Named")
      public NamedSub named(@Schema(description = "The value") NamedSub value) {
        return value;
      }

      @ClewTool(description = "Mixed in")
      public MixedInSub mixedIn(@Schema(description = "The value") MixedInSub value) {
        return value;
      }

      @ClewTool(description = "Split")
      public Split split(@Schema(description = "The value") Split value) {
        return value;
      }

      @ClewTool(description = "Split ignoring in")
      public SplitIgnoringIn splitIgnoringIn(
          @Schema(description = "The value") SplitIgnoringIn value) {
        return value;
      }

      @ClewTool(description = "Read only")
      public ReadOnly readOnly(@Schema(description = "The value") ReadOnly value) {
        return value;
      }

      @ClewTool(description = "Write only")
      public WriteOnly writeOnly(@Schema(description = "The value") WriteOnly value) {
        return value;
      }
    }

    private static ToolSignature tool(String name) {
      Method method =
          Arrays.stream(InheritingTools.class.getMethods())
              .filter(m -> m.getName().equals(name))
              .findFirst()
              .orElseThrow();
      return ToolSignature.of(method, InheritingTools.class);
    }

    private static List<String> inputNames(ObjectMapper binding, String tool) {
      ObjectNode input = new ToolSchemaGenerator(binding).inputSchema(tool(tool));
      return deref(input, input.at("/properties/value")).get("properties").propertyNames().stream()
          .sorted()
          .toList();
    }

    private static List<String> outputNames(ObjectMapper binding, String tool) {
      ObjectNode output = new ToolSchemaGenerator(binding).outputSchema(tool(tool)).orElseThrow();
      return deref(output, output).get("properties").propertyNames().stream().sorted().toList();
    }

    @Test
    void a_subclass_ignoral_drops_an_inherited_field() {
      ObjectMapper snake =
          JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build();

      assertThat(inputNames(snake, "ignoring")).containsExactly("user_name");
      assertThat(outputNames(snake, "ignoring")).containsExactly("user_name");
    }

    @Test
    void a_subclass_inclusion_drops_an_inherited_field() {
      assertThat(inputNames(mapper, "including")).containsExactly("userName");
      assertThat(outputNames(mapper, "including")).containsExactly("userName");
    }

    @Test
    void a_subclass_config_override_drops_an_inherited_field() {
      ObjectMapper overridden =
          JsonMapper.builder()
              .withConfigOverride(
                  OverriddenSub.class,
                  o -> o.setIgnorals(JsonIgnoreProperties.Value.forIgnoredProperties("secretCode")))
              .build();

      assertThat(inputNames(overridden, "overridden")).containsExactly("userName");
      assertThat(outputNames(overridden, "overridden")).containsExactly("userName");
    }

    @Test
    void a_subclass_naming_strategy_names_inherited_fields() {
      assertThat(inputNames(mapper, "named")).containsExactly("secret_code", "user_name");
      assertThat(outputNames(mapper, "named")).containsExactly("secret_code", "user_name");
    }

    @Test
    void a_subclass_mixin_names_inherited_fields() {
      ObjectMapper mixedIn =
          JsonMapper.builder().addMixIn(MixedInSub.class, KebabNames.class).build();

      assertThat(inputNames(mixedIn, "mixedIn")).containsExactly("secret-code", "user-name");
      assertThat(outputNames(mixedIn, "mixedIn")).containsExactly("secret-code", "user-name");
    }

    @Test
    void a_property_ignored_under_its_read_name_is_not_an_input() {
      ObjectNode input = new ToolSchemaGenerator(mapper).inputSchema(tool("splitIgnoringIn"));
      JsonNode properties = deref(input, input.at("/properties/value")).path("properties");

      assertThat(properties.propertyNames()).isEmpty();
      assertThat(outputNames(mapper, "splitIgnoringIn")).containsExactly("out");
    }

    @Test
    void input_names_are_the_read_names_and_output_names_the_written_ones() {
      assertThat(inputNames(mapper, "split")).containsExactly("in");
      assertThat(outputNames(mapper, "split")).containsExactly("out");
      assertThat(mapper.readValue("{\"in\":\"x\"}", Split.class).getValue()).isEqualTo("x");
    }

    @Test
    void a_read_only_property_is_an_output_but_not_an_input() {
      assertThat(inputNames(mapper, "readOnly")).containsExactly("name");
      assertThat(outputNames(mapper, "readOnly")).containsExactly("name", "secret");
    }

    @Test
    void a_write_only_property_is_an_input_but_not_an_output() {
      assertThat(inputNames(mapper, "writeOnly")).containsExactly("name", "secret");
      assertThat(outputNames(mapper, "writeOnly")).containsExactly("name");
    }
  }

  @Nested
  class Corners {

    @Test
    void a_result_type_used_twice_is_described_once_in_defs() {
      var schema = output("pairResult");

      assertThat(schema.get("$defs").propertyNames()).isNotEmpty();
      assertAllRefsResolve(schema);
    }

    @Test
    void a_header_on_a_parameter_whose_schema_states_no_type_is_refused_naming_it() {
      var sig = signature("headerOnObject");

      assertThatThrownBy(() -> generator.inputSchema(sig))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("'anything'")
          .hasMessageContaining("unstated");
    }
  }
}
