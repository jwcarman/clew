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

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.OptBoolean;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import io.swagger.v3.oas.annotations.media.Schema;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewTool;
import org.jwcarman.clew.engine.internal.SchemaValidator;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Edge cases of tool schemas left open by 6b: maps, constants, primitives and inclusion. */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ToolSchemaCarryOversTest {

  record Address(
      @Schema(description = "The street") String street,
      @Schema(description = "The number") int number) {}

  record Order(
      @Schema(description = "The id") String id,
      @Schema(description = "The ship") Optional<Address> ship,
      @Schema(description = "The bill") Address bill) {}

  record Directory(
      @Schema(description = "The by city") Map<String, Address> byCity,
      @Schema(description = "The by region") Map<String, List<Address>> byRegion) {}

  enum Only {
    ONE
  }

  record Opted(
      @Schema(description = "The alias")
          @JsonProperty(value = "alias", isRequired = OptBoolean.FALSE)
          String alias,
      @Schema(description = "The count") @JsonProperty(isRequired = OptBoolean.FALSE) int count,
      @Schema(description = "The name") String name) {}

  record Included(
      @Schema(description = "The always")
          @JsonInclude(JsonInclude.Include.ALWAYS)
          @JsonProperty(isRequired = OptBoolean.FALSE)
          String always,
      @Schema(description = "The by default") @JsonProperty(isRequired = OptBoolean.FALSE)
          String byDefault,
      @Schema(description = "The name") String name) {}

  record PrimitiveComponent(@Schema(description = "The count") @Nullable int count) {}

  public static class PrimitiveField {
    @Nullable private int count;

    public int getCount() {
      return count;
    }

    public void setCount(int count) {
      this.count = count;
    }
  }

  static class Tools {
    @ClewTool(description = "Orders")
    public int orders(@Schema(description = "The orders") List<Order> orders) {
      return orders.size();
    }

    @ClewTool(description = "Labels")
    public String labels(@Schema(description = "The labels") Map<String, String> labels) {
      return labels.toString();
    }

    @ClewTool(description = "Directory")
    public Directory directory(@Schema(description = "The directory") Directory directory) {
      return directory;
    }

    @ClewTool(description = "Single")
    public String single(@Schema(description = "The only") @Nullable Only only) {
      return String.valueOf(only);
    }

    @ClewTool(description = "Opted")
    public Opted opted(@Schema(description = "The opted") Opted opted) {
      return opted;
    }

    @ClewTool(description = "Included")
    public Included included(@Schema(description = "The included") Included included) {
      return included;
    }

    @ClewTool(description = "Primitive parameter")
    public String primitiveParameter(@Schema(description = "The count") @Nullable int count) {
      return String.valueOf(count);
    }

    @ClewTool(description = "Primitive component")
    public String primitiveComponent(
        @Schema(description = "The component") PrimitiveComponent component) {
      return component.toString();
    }

    @ClewTool(description = "Primitive field")
    public PrimitiveField primitiveField(@Schema(description = "The name") String name) {
      return new PrimitiveField();
    }
  }

  private static ToolSignature signature(String name) {
    Method method =
        Arrays.stream(Tools.class.getMethods())
            .filter(m -> m.getName().equals(name))
            .findFirst()
            .orElseThrow();
    return ToolSignature.of(method, Tools.class);
  }

  private static JsonNode deref(JsonNode root, JsonNode node) {
    JsonNode ref = node.get("$ref");
    return ref == null ? node : root.at(ref.asString().substring(1));
  }

  private static List<String> required(JsonNode object) {
    JsonNode required = object.get("required");
    return required == null ? List.of() : required.valueStream().map(JsonNode::asString).toList();
  }

  private static List<?> errors(JsonNode schema, JsonNode instance) {
    return SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
        .getSchema(schema)
        .validate(instance);
  }

  private final ObjectMapper mapper = JsonMapper.builder().build();
  private final ToolSchemaGenerator generator = new ToolSchemaGenerator(mapper);

  @Nested
  class Maps {

    @Test
    void map_values_that_are_records_are_described() {
      ObjectNode schema = generator.inputSchema(signature("directory"));
      JsonNode directory = deref(schema, schema.at("/properties/directory"));
      JsonNode byCity = deref(schema, directory.at("/properties/byCity"));
      JsonNode byRegion = deref(schema, directory.at("/properties/byRegion"));

      assertThat(
              deref(schema, byCity.get("additionalProperties")).get("properties").propertyNames())
          .containsExactlyInAnyOrder("street", "number");
      assertThat(
              deref(schema, deref(schema, byRegion.get("additionalProperties")).get("items"))
                  .get("properties")
                  .propertyNames())
          .containsExactlyInAnyOrder("street", "number");
    }

    @Test
    void a_map_of_scalars_describes_its_values_under_additional_properties() {
      ObjectNode schema = generator.inputSchema(signature("labels"));
      JsonNode labels = deref(schema, schema.at("/properties/labels"));

      assertThat(labels.get("type").asString()).isEqualTo("object");
      assertThat(labels.get("additionalProperties"))
          .isEqualTo(mapper.readTree("{\"type\": \"string\"}"));
      assertThat(errors(schema, mapper.readTree("{\"labels\": {\"a\": \"b\"}}"))).isEmpty();
      assertThat(errors(schema, mapper.readTree("{\"labels\": {\"a\": 1}}"))).isNotEmpty();
    }

    @Test
    void a_large_list_of_records_with_an_optional_shared_record_is_valid() {
      ObjectNode schema = generator.inputSchema(signature("orders"));
      ObjectNode arguments = mapper.createObjectNode();
      ArrayNode orders = arguments.putArray("orders");
      Address address = new Address("Main", 1);
      for (int i = 0; i < 25_000; i++) {
        orders.add(
            mapper.valueToTree(
                new Order("o" + i, i % 2 == 0 ? Optional.empty() : Optional.of(address), address)));
      }

      // The Optional field of the shared record is an anyOf whose null branch fails for each order.
      assertThat(schema.toString()).contains("anyOf");
      assertThat(SchemaValidator.compile(schema).validate(arguments)).isEmpty();
    }

    @Test
    void a_map_of_records_validates_by_its_values() {
      ObjectNode schema = generator.inputSchema(signature("directory"));
      ObjectNode good = mapper.createObjectNode();
      good.putObject("directory")
          .set("byCity", mapper.valueToTree(Map.of("Paris", new Address("Rue", 1))));
      ((ObjectNode) good.get("directory")).putObject("byRegion");
      ObjectNode bad = good.deepCopy();
      ((ObjectNode) bad.at("/directory/byCity")).putObject("Rome").put("street", 5);

      assertThat(errors(schema, good)).isEmpty();
      assertThat(errors(schema, bad)).isNotEmpty();
    }
  }

  @Nested
  class Nulls {

    @Test
    void with_null_wraps_a_const_schema() {
      ObjectNode schema = generator.inputSchema(signature("single"));
      JsonNode only = schema.at("/properties/only");

      assertThat(only.get("anyOf").valueStream().map(JsonNode::toString))
          .containsExactly(
              "{\"description\":\"The only\",\"type\":\"string\",\"const\":\"ONE\"}",
              "{\"type\":\"null\"}");
      assertThat(errors(schema, mapper.createObjectNode().putNull("only"))).isEmpty();
      assertThat(errors(schema, mapper.createObjectNode().put("only", "ONE"))).isEmpty();
      assertThat(errors(schema, mapper.createObjectNode().put("only", "TWO"))).isNotEmpty();
    }
  }

  @Nested
  class Primitives_cannot_be_nullable {

    @Test
    void a_nullable_primitive_parameter_fails_startup_naming_the_tool_and_parameter() {
      assertThatThrownBy(() -> signature("primitiveParameter"))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("primitiveParameter")
          .hasMessageContaining("parameter 'count'")
          .hasMessageContaining("primitive");
    }

    @Test
    void a_nullable_primitive_record_component_fails_startup_naming_the_tool_and_component() {
      ToolSignature sig = signature("primitiveComponent");

      assertThatThrownBy(() -> generator.inputSchema(sig))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("primitiveComponent")
          .hasMessageContaining("component 'count'")
          .hasMessageContaining("PrimitiveComponent");
    }

    @Test
    void a_nullable_primitive_result_field_fails_startup_naming_the_tool_and_field() {
      ToolSignature sig = signature("primitiveField");

      assertThatThrownBy(() -> generator.outputSchema(sig))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("primitiveField")
          .hasMessageContaining("field 'count'");
    }
  }

  @Nested
  class Is_required_false_in_results {

    private final ObjectMapper omitting =
        JsonMapper.builder()
            .changeDefaultPropertyInclusion(v -> v.withValueInclusion(JsonInclude.Include.NON_NULL))
            .build();

    @Test
    void is_required_false_output_fields_follow_inclusion() {
      ObjectNode omits =
          new ToolSchemaGenerator(omitting).outputSchema(signature("opted")).orElseThrow();
      ObjectNode writes = generator.outputSchema(signature("opted")).orElseThrow();

      // A mapper that omits null: the field may be missing, and is never written as null.
      assertThat(required(deref(omits, omits))).containsExactlyInAnyOrder("count");
      assertThat(deref(omits, omits).at("/properties/alias/type").asString()).isEqualTo("string");
      // A mapper that always writes it: required, but null when the value is.
      JsonNode opted = deref(writes, writes);
      assertThat(required(opted)).containsExactlyInAnyOrder("alias", "count", "name");
      assertThat(opted.at("/properties/alias/type").valueStream().map(JsonNode::asString))
          .containsExactly("string", "null");
      assertThat(opted.at("/properties/count/type").asString()).isEqualTo("integer");
      assertThat(errors(writes, mapper.valueToTree(new Opted(null, 1, "n")))).isEmpty();
      assertThat(errors(omits, omitting.valueToTree(new Opted(null, 1, "n")))).isEmpty();
    }

    @Test
    void a_property_level_always_beats_an_omitting_mapper() {
      ObjectNode schema =
          new ToolSchemaGenerator(omitting).outputSchema(signature("included")).orElseThrow();
      JsonNode included = deref(schema, schema);

      assertThat(required(included)).containsExactlyInAnyOrder("always");
      assertThat(included.at("/properties/always/type").valueStream().map(JsonNode::asString))
          .containsExactly("string", "null");
      assertThat(errors(schema, omitting.valueToTree(new Included(null, null, "n")))).isEmpty();
    }

    @Test
    void the_input_schema_still_leaves_the_opted_out_field_optional_and_non_null() {
      ObjectNode schema = generator.inputSchema(signature("opted"));
      JsonNode opted = deref(schema, schema.at("/properties/opted"));

      assertThat(required(opted)).containsExactlyInAnyOrder("name");
      assertThat(opted.at("/properties/alias/type").asString()).isEqualTo("string");
    }
  }
}
