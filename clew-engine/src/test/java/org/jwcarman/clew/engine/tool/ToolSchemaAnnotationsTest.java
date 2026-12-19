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
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Negative;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.jwcarman.clew.api.ClewTool;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Jakarta Validation constraints and Swagger {@code @Schema} annotations on a tool's argument and
 * result types shape the schema's keywords; they never change what is required.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ToolSchemaAnnotationsTest {

  record Constrained(
      @NotBlank String blank,
      @NotEmpty String notEmpty,
      @Size(min = 2, max = 10) String sized,
      @Size(min = 1, max = 3) List<String> tags,
      @Min(1) int atLeast,
      @Max(9) int atMost,
      @DecimalMin("0.5") BigDecimal decimalMin,
      @DecimalMax("9.5") BigDecimal decimalMax,
      @Positive int positive,
      @PositiveOrZero int positiveOrZero,
      @Negative int negative,
      @Pattern(regexp = "[a-z]+") String slug,
      @Email String email,
      @NotNull String must) {}

  record Documented(
      @Schema(description = "The city", title = "City", example = "Paris") String city,
      @Schema(minimum = "1", maximum = "10", example = "7") int rating,
      @Schema(pattern = "[A-Z]{2}") String country,
      @Schema(allowableValues = {"metric", "imperial"}) String units,
      @Schema(defaultValue = "metric") String preferred,
      @Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED) String loose) {}

  record Opted(@NotNull Optional<String> maybe, @NotNull @Nullable String nullable) {}

  /** A bean whose constraints sit on the getters. */
  public static class Bean {
    private String name;
    private int level;

    @NotBlank
    public String getName() {
      return name;
    }

    public void setName(String name) {
      this.name = name;
    }

    @Min(3)
    @Schema(description = "How deep")
    public int getLevel() {
      return level;
    }

    public void setLevel(int level) {
      this.level = level;
    }
  }

  record Component(@Size(min = 4) String code, Bean bean) {}

  static class Tools {
    @ClewTool
    public Constrained constrained(Constrained value) {
      return value;
    }

    @ClewTool
    public Documented documented(Documented value) {
      return value;
    }

    @ClewTool
    public Opted opted(Opted value) {
      return value;
    }

    @ClewTool
    public Component component(Component value) {
      return value;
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

  private final ObjectMapper mapper = JsonMapper.builder().build();
  private final ToolSchemaGenerator generator = new ToolSchemaGenerator(mapper);

  /** The properties of the tool's single argument, from the input schema. */
  private JsonNode properties(String tool) {
    JsonNode schema = generator.inputSchema(signature(tool));
    return deref(schema, schema.at("/properties/value")).get("properties");
  }

  @Nested
  class Jakarta_constraints {

    @ParameterizedTest
    @CsvSource({
      "blank, minLength, 1",
      "notEmpty, minLength, 1",
      "sized, minLength, 2",
      "sized, maxLength, 10",
      "tags, minItems, 1",
      "tags, maxItems, 3",
      "atLeast, minimum, 1",
      "atMost, maximum, 9",
      "decimalMin, minimum, 0.5",
      "decimalMax, maximum, 9.5",
      "positive, exclusiveMinimum, 0",
      "positiveOrZero, minimum, 0",
      "negative, exclusiveMaximum, 0",
      "slug, pattern, [a-z]+",
      "email, format, email",
    })
    void jakarta_constraints_become_keywords(String property, String keyword, String expected) {
      JsonNode value = properties("constrained").get(property);

      assertThat(value.get(keyword)).as(property + "." + keyword).isNotNull();
      assertThat(value.get(keyword).asString()).isEqualTo(expected);
    }

    @Test
    void not_null_adds_no_keyword_and_the_field_stays_required() {
      JsonNode schema = generator.inputSchema(signature("constrained"));
      JsonNode constrained = deref(schema, schema.at("/properties/value"));

      assertThat(properties("constrained").get("must").propertyNames()).containsExactly("type");
      assertThat(constrained.get("required").valueStream().map(JsonNode::asString))
          .contains("must", "blank", "slug");
    }

    @Test
    void the_keywords_describe_results_too() {
      JsonNode schema = generator.outputSchema(signature("constrained")).orElseThrow();
      JsonNode constrained = deref(schema, schema);

      assertThat(constrained.at("/properties/blank/minLength").asInt()).isEqualTo(1);
      assertThat(constrained.at("/properties/slug/pattern").asString()).isEqualTo("[a-z]+");
    }

    @Test
    void not_null_does_not_override_an_opt_out() {
      JsonNode schema = generator.inputSchema(signature("opted"));
      JsonNode opted = deref(schema, schema.at("/properties/value"));

      assertThat(opted.has("required")).isFalse();
    }
  }

  @Nested
  class Swagger_schema {

    @Test
    void swagger_schema_annotations_become_keywords() {
      JsonNode properties = properties("documented");

      assertThat(properties.at("/city/description").asString()).isEqualTo("The city");
      assertThat(properties.at("/city/title").asString()).isEqualTo("City");
      assertThat(properties.at("/city/examples/0").asString()).isEqualTo("Paris");
      assertThat(properties.at("/rating/examples/0").isNumber()).isTrue();
      assertThat(properties.at("/rating/minimum").asInt()).isEqualTo(1);
      assertThat(properties.at("/rating/maximum").asInt()).isEqualTo(10);
      assertThat(properties.at("/country/pattern").asString()).isEqualTo("[A-Z]{2}");
      assertThat(properties.at("/units/enum").valueStream().map(JsonNode::asString))
          .containsExactly("metric", "imperial");
      assertThat(properties.at("/preferred/default").asString()).isEqualTo("metric");
    }

    @Test
    void a_not_required_mode_leaves_the_schema_as_clew_decides() {
      JsonNode schema = generator.inputSchema(signature("documented"));
      JsonNode documented = deref(schema, schema.at("/properties/value"));

      assertThat(documented.get("required").valueStream().map(JsonNode::asString))
          .contains("loose");
    }
  }

  @Nested
  class Where_annotations_sit {

    @Test
    void annotations_on_record_components_and_methods_both_count() {
      JsonNode component = properties("component");
      JsonNode bean = deref(generator.inputSchema(signature("component")), component.get("bean"));

      assertThat(component.at("/code/minLength").asInt()).isEqualTo(4);
      assertThat(bean.at("/properties/name/minLength").asInt()).isEqualTo(1);
      assertThat(bean.at("/properties/level/minimum").asInt()).isEqualTo(3);
      assertThat(bean.at("/properties/level/description").asString()).isEqualTo("How deep");
    }
  }
}
