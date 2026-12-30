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
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Negative;
import jakarta.validation.constraints.NegativeOrZero;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Past;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.LocalDate;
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
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.methodical.schema.validation.SchemaValidator;
import org.jwcarman.methodical.schema.validation.SchemaViolation;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Jakarta Validation constraints and Swagger {@code @Schema} annotations on a tool's argument and
 * result types shape the schema's keywords; they never change what is required.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ToolSchemaAnnotationsTest {

  record Constrained(
      @Schema(description = "The blank") @NotBlank String blank,
      @Schema(description = "The not empty") @NotEmpty String notEmpty,
      @Schema(description = "The sized") @Size(min = 2, max = 10) String sized,
      @Schema(description = "The tags") @Size(min = 1, max = 3) List<String> tags,
      @Schema(description = "The at least") @Min(1) int atLeast,
      @Schema(description = "The at most") @Max(9) int atMost,
      @Schema(description = "The decimal min") @DecimalMin("0.5") BigDecimal decimalMin,
      @Schema(description = "The decimal max") @DecimalMax("9.5") BigDecimal decimalMax,
      @Schema(description = "The positive") @Positive int positive,
      @Schema(description = "The positive or zero") @PositiveOrZero int positiveOrZero,
      @Schema(description = "The negative") @Negative int negative,
      @Schema(description = "The negative or zero") @NegativeOrZero int negativeOrZero,
      @Schema(description = "The slug") @Pattern(regexp = "[a-z]+") String slug,
      @Schema(description = "The email") @Email String email,
      @Schema(description = "The must") @NotNull String must) {}

  record Documented(
      @Schema(description = "The city", title = "City", example = "Paris") String city,
      @Schema(minimum = "1", maximum = "10", example = "7", description = "The rating") int rating,
      @Schema(pattern = "[A-Z]{2}", description = "The country") String country,
      @Schema(
              allowableValues = {"metric", "imperial"},
              description = "The units")
          String units,
      @Schema(defaultValue = "metric", description = "The preferred") String preferred) {}

  record Opted(
      @Schema(description = "The maybe") @NotNull Optional<String> maybe,
      @Schema(description = "The nullable") @NotNull @Nullable String nullable) {}

  record Anchored(
      @Schema(description = "The airport") @Pattern(regexp = "[A-Z]{3}") String airport,
      @Schema(description = "The word")
          @Pattern(regexp = "[a-z]+", flags = Pattern.Flag.CASE_INSENSITIVE)
          String word,
      @Schema(description = "The loose")
          @Pattern(
              regexp = "a.b",
              flags = {Pattern.Flag.DOTALL, Pattern.Flag.MULTILINE, Pattern.Flag.UNICODE_CASE})
          String loose,
      @Schema(description = "The work") @Email(regexp = ".+@example\\.com") String work) {}

  record Commented(
      @Schema(description = "The spaced") @Pattern(regexp = "a b", flags = Pattern.Flag.COMMENTS)
          String spaced) {}

  record Bounds(
      @Schema(minimum = "0", exclusiveMinimum = true, description = "The above") int above,
      @Schema(maximum = "10", exclusiveMaximum = true, description = "The below") int below,
      @Schema(minLength = 2, maxLength = 10, description = "The text") String text,
      @Schema(format = "hostname", description = "The host") String host,
      @Schema(multipleOf = 0.5, description = "The half") double half,
      @Schema(description = "The tags") @ArraySchema(minItems = 1, maxItems = 3, uniqueItems = true)
          List<String> tags,
      @ArraySchema(arraySchema = @Schema(description = "Some codes")) List<String> codes,
      @Min(5) @Schema(minimum = "1", description = "The jakarta first") int jakartaFirst) {}

  record Flagged(@Schema(nullable = true, description = "The maybe null") String maybeNull) {}

  record Bare(@Schema(description = "The trail") String trail, int maxMiles) {}

  record Nesting(@Schema(description = "The inner record") Bare inner) {}

  record Moded(
      @Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED, description = "The loose")
          String loose) {}

  record Mixed(
      @Schema(description = "The note") Optional<String> note,
      @Schema(description = "The count") int count) {}

  /** A bean whose constraints sit on the getters. */
  public static class Bean {
    @Schema(description = "The name")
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

  record Component(
      @Schema(description = "The code") @Size(min = 4) String code,
      @Schema(description = "The bean") Bean bean) {}

  record Sizes(
      @Schema(description = "The max only") @Size(max = 10) String maxOnly,
      @Schema(description = "The blank then size") @NotBlank @Size(max = 10) String blankThenSize,
      @Schema(description = "The size then blank") @Size(max = 10) @NotBlank String sizeThenBlank,
      @Schema(description = "The big min") @NotBlank @Size(min = 3, max = 10) String bigMin,
      @Schema(description = "The items") @NotEmpty @Size(max = 4) List<String> items) {}

  record Address(@Schema(description = "The street") String street) {}

  static class Tools {
    @ClewTool(description = "Sizes")
    public Sizes sizes(@Schema(description = "The value") Sizes value) {
      return value;
    }

    @ClewTool(description = "Sized")
    public String sized(
        @Schema(description = "The max only") @Size(max = 10) String maxOnly,
        @Schema(description = "The blank then size") @NotBlank @Size(max = 10) String blankThenSize,
        @Schema(description = "The size then blank") @Size(max = 10) @NotBlank String sizeThenBlank,
        @Schema(description = "The big min") @NotBlank @Size(min = 3, max = 10) String bigMin,
        @Schema(description = "The items") @NotEmpty @Size(max = 4) List<String> items,
        @Schema(description = "The shared") Address shared) {
      return "";
    }

    @ClewTool(description = "A size on an object")
    public String sizedObject(@Schema(description = "The home") @Size(max = 5) Address address) {
      return "";
    }

    @ClewTool(description = "A pattern on a number")
    public String patternOnNumber(
        @Schema(description = "The number") @Pattern(regexp = "[0-9]+") int number) {
      return "";
    }

    @ClewTool(description = "A past date")
    public String pastDate(@Schema(description = "The day") @Past LocalDate day) {
      return "";
    }

    @ClewTool(description = "Parameters")
    public String parameters(
        @Schema(description = "The blank") @NotBlank String blank,
        @Schema(description = "The not empty") @NotEmpty String notEmpty,
        @Schema(description = "The sized") @Size(min = 2, max = 10) String sized,
        @Schema(description = "The tags") @Size(min = 1, max = 3) List<String> tags,
        @Schema(description = "The at least") @Min(1) int atLeast,
        @Schema(description = "The at most") @Max(9) int atMost,
        @Schema(description = "The decimal min") @DecimalMin("0.5") BigDecimal decimalMin,
        @Schema(description = "The decimal max") @DecimalMax("9.5") BigDecimal decimalMax,
        @Schema(description = "The positive") @Positive int positive,
        @Schema(description = "The positive or zero") @PositiveOrZero int positiveOrZero,
        @Schema(description = "The negative") @Negative int negative,
        @Schema(description = "The negative or zero") @NegativeOrZero int negativeOrZero,
        @Schema(description = "The slug") @Pattern(regexp = "[a-z]+") String slug,
        @Schema(description = "The email") @Email String email,
        @Schema(description = "The must") @NotNull String must,
        @Schema(description = "The maybe") @NotNull Optional<String> maybe,
        @Schema(description = "The shortish") @Size(max = 4) Optional<String> shortish,
        @Schema(description = "The city", title = "City", example = "Paris") String city,
        @Schema(minimum = "1", maximum = "10", example = "7", description = "The rating")
            int rating,
        @Schema(pattern = "[A-Z]{2}", description = "The country") String country,
        @Schema(
                allowableValues = {"metric", "imperial"},
                description = "The units")
            String units,
        @Schema(defaultValue = "metric", description = "The preferred") String preferred) {
      return "";
    }

    @ClewTool(description = "Anchored")
    public Anchored anchored(@Schema(description = "The value") Anchored value) {
      return value;
    }

    @ClewTool(description = "Anchored parameters")
    public String anchoredParameters(
        @Schema(description = "The airport") @Pattern(regexp = "[A-Z]{3}") String airport,
        @Schema(description = "The word")
            @Pattern(regexp = "[a-z]+", flags = Pattern.Flag.CASE_INSENSITIVE)
            String word,
        @Schema(description = "The loose")
            @Pattern(
                regexp = "a.b",
                flags = {Pattern.Flag.DOTALL, Pattern.Flag.MULTILINE, Pattern.Flag.UNICODE_CASE})
            String loose,
        @Schema(description = "The work") @Email(regexp = ".+@example\\.com") String work) {
      return airport;
    }

    @ClewTool(description = "Commented")
    public Commented commented(@Schema(description = "The value") Commented value) {
      return value;
    }

    @ClewTool(description = "Commented parameter")
    public String commentedParameter(
        @Schema(description = "The spaced") @Pattern(regexp = "a b", flags = Pattern.Flag.COMMENTS)
            String spaced) {
      return spaced;
    }

    @ClewTool(description = "Bounds")
    public Bounds bounds(@Schema(description = "The value") Bounds value) {
      return value;
    }

    @ClewTool(description = "Bound parameters")
    public String boundParameters(
        @Schema(minimum = "0", exclusiveMinimum = true, description = "The above") int above,
        @Schema(maximum = "10", exclusiveMaximum = true, description = "The below") int below,
        @Schema(minLength = 2, maxLength = 10, description = "The text") String text,
        @Schema(format = "hostname", description = "The host") String host,
        @Schema(multipleOf = 0.5, description = "The half") double half,
        @Schema(description = "The tags")
            @ArraySchema(minItems = 1, maxItems = 3, uniqueItems = true)
            List<String> tags,
        @ArraySchema(arraySchema = @Schema(description = "Some codes")) List<String> codes,
        @Min(5) @Schema(minimum = "1", description = "The jakarta first") int jakartaFirst,
        @Schema(minimum = "lots", maximum = "10", description = "The not a number")
            int notANumber) {
      return text;
    }

    @ClewTool(description = "Flagged")
    public Flagged flagged(@Schema(description = "The value") Flagged value) {
      return value;
    }

    @ClewTool(description = "Bare")
    public String bare(@Schema(description = "The value") Bare value) {
      return String.valueOf(value);
    }

    @ClewTool(description = "Nesting")
    public String nesting(@Schema(description = "The values") List<Nesting> values) {
      return String.valueOf(values);
    }

    @ClewTool(description = "Moded")
    public String moded(@Schema(description = "The value") Moded value) {
      return String.valueOf(value);
    }

    @ClewTool(description = "Mixed")
    public String mixed(@Schema(description = "The value") Mixed value) {
      return String.valueOf(value);
    }

    @ClewTool(description = "Required mode parameter")
    public String requiredModeParameter(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "The forced")
            Optional<String> forced) {
      return String.valueOf(forced);
    }

    @ClewTool(description = "Nullable parameter")
    public String nullableParameter(
        @Schema(nullable = true, description = "The maybe null") String maybeNull) {
      return maybeNull;
    }

    @ClewTool(description = "Constrained")
    public Constrained constrained(@Schema(description = "The value") Constrained value) {
      return value;
    }

    @ClewTool(description = "Documented")
    public Documented documented(@Schema(description = "The value") Documented value) {
      return value;
    }

    @ClewTool(description = "Opted")
    public Opted opted(@Schema(description = "The value") Opted value) {
      return value;
    }

    @ClewTool(description = "Component")
    public Component component(@Schema(description = "The value") Component value) {
      return value;
    }
  }

  private static Method method(String name) {
    return Arrays.stream(Tools.class.getMethods())
        .filter(m -> m.getName().equals(name))
        .findFirst()
        .orElseThrow();
  }

  private static ToolSignature signature(String name) {
    return ToolSignature.of(method(name), Tools.class);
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
      "negativeOrZero, maximum, 0",
      "slug, pattern, ^[a-z]+$",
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

      assertThat(properties("constrained").get("must").propertyNames())
          .containsExactly("type", "description");
      assertThat(constrained.get("required").valueStream().map(JsonNode::asString))
          .contains("must", "blank", "slug");
    }

    @Test
    void the_keywords_describe_results_too() {
      JsonNode schema = generator.outputSchema(signature("constrained")).orElseThrow();
      JsonNode constrained = deref(schema, schema);

      assertThat(constrained.at("/properties/blank/minLength").asInt()).isEqualTo(1);
      assertThat(constrained.at("/properties/slug/pattern").asString()).isEqualTo("^[a-z]+$");
    }

    @Test
    void not_null_overrides_a_nullable_but_not_an_optional() {
      JsonNode schema = generator.inputSchema(signature("opted"));
      JsonNode opted = deref(schema, schema.at("/properties/value"));

      assertThat(opted.get("required").valueStream().map(JsonNode::asString))
          .containsExactly("nullable");
    }

    @ParameterizedTest
    @CsvSource({
      "sizedObject, 'address', @Size",
      "patternOnNumber, 'number', @Pattern",
      "pastDate, 'day', @Past",
    })
    void one_the_schema_cannot_enforce_fails_startup(
        String tool, String parameter, String constraint) {
      ToolSignature signature = signature(tool);

      assertThatThrownBy(() -> generator.inputSchema(signature))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("Tools." + tool)
          .hasMessageContaining(parameter)
          .hasMessageContaining(constraint);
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
  }

  @Nested
  class Jakarta_patterns {

    private final JsonNode parameters = generator.inputSchema(signature("anchoredParameters"));

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = {
          "airport | ^[A-Z]{3}$",
          "word    | ^(?i:[a-z]+)$",
          "loose   | ^(?s:a.b)$",
          "work    | ^.+@example\\.com$"
        })
    void a_pattern_is_anchored_with_its_flags_on_parameters_and_components(
        String name, String expected) {
      assertThat(parameters.at("/properties/" + name + "/pattern").asString()).isEqualTo(expected);
      assertThat(parameters.at("/properties/" + name)).isEqualTo(properties("anchored").get(name));
    }

    @Test
    void a_pattern_must_match_the_whole_value() {
      SchemaValidator parameter = SchemaValidator.compile(parameters);
      JsonNode component = generator.inputSchema(signature("anchored"));
      SchemaValidator wrapper = SchemaValidator.compile(component);

      assertThat(parameter.validate(json("{\"airport\": \"xxABCxx\"}")))
          .extracting(SchemaViolation::pointer)
          .contains("/airport");
      assertThat(parameter.validate(json("{\"airport\": \"ABC\"}")))
          .extracting(SchemaViolation::pointer)
          .doesNotContain("/airport");
      assertThat(wrapper.validate(json("{\"value\": {\"airport\": \"xxABCxx\"}}")))
          .extracting(SchemaViolation::pointer)
          .contains("/value/airport");
      assertThat(parameter.validate(json("{\"word\": \"MiXeD\"}")))
          .extracting(SchemaViolation::pointer)
          .doesNotContain("/word");
    }

    @ParameterizedTest
    @ValueSource(strings = {"ABC\n", "ABC\r", "ABC ", "ABC\r\n", "ABC\u2028"})
    void a_trailing_line_terminator_or_space_does_not_pass(String airport) {
      SchemaValidator parameter = SchemaValidator.compile(parameters);
      SchemaValidator wrapper =
          SchemaValidator.compile(generator.inputSchema(signature("anchored")));
      ObjectNode argument = mapper.createObjectNode().put("airport", airport);
      ObjectNode wrapped = mapper.createObjectNode();
      wrapped.set("value", argument);

      assertThat(parameter.validate(argument))
          .extracting(SchemaViolation::pointer)
          .contains("/airport");
      assertThat(wrapper.validate(wrapped))
          .extracting(SchemaViolation::pointer)
          .contains("/value/airport");
    }

    @Test
    void the_advertised_pattern_is_ecma_compatible_and_has_no_lookaround() {
      String pattern = parameters.at("/properties/airport/pattern").asString();

      // \\z and \\A are JDK-only, and strict tool schemas refuse a lookahead.
      assertThat(pattern)
          .endsWith("$")
          .doesNotContain("(?")
          .doesNotContain("\\z")
          .doesNotContain("\\Z")
          .doesNotContain("\\A");
    }

    @Test
    void a_flag_json_schema_cannot_express_fails_naming_the_tool() {
      ToolSignature commentedParameter = signature("commentedParameter");
      ToolSignature commented = signature("commented");

      assertThatThrownBy(() -> generator.inputSchema(commentedParameter))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("commentedParameter")
          .hasMessageContaining("COMMENTS");
      assertThatThrownBy(() -> generator.inputSchema(commented))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("commented")
          .hasMessageContaining("field 'spaced'")
          .hasMessageContaining("COMMENTS");
      assertThatThrownBy(() -> generator.outputSchema(commented))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("COMMENTS");
      assertThatThrownBy(() -> generator.argumentSchema(Commented.class))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining(Commented.class.getName())
          .hasMessageContaining("COMMENTS");
    }

    private JsonNode json(String text) {
      return mapper.readTree(text);
    }
  }

  @Nested
  class Swagger_parameters {

    private final JsonNode parameters = generator.inputSchema(signature("boundParameters"));

    @ParameterizedTest
    @ValueSource(
        strings = {"above", "below", "text", "host", "half", "tags", "codes", "jakartaFirst"})
    void swagger_schema_gives_a_parameter_the_keywords_a_component_gets(String name) {
      assertThat(parameters.at("/properties/" + name)).isEqualTo(properties("bounds").get(name));
    }

    @Test
    void every_attribute_reaches_the_parameter() {
      JsonNode properties = parameters.get("properties");

      assertThat(properties.at("/above/exclusiveMinimum").asInt()).isZero();
      assertThat(properties.at("/above").has("minimum")).isFalse();
      assertThat(properties.at("/below/exclusiveMaximum").asInt()).isEqualTo(10);
      assertThat(properties.at("/text/minLength").asInt()).isEqualTo(2);
      assertThat(properties.at("/text/maxLength").asInt()).isEqualTo(10);
      assertThat(properties.at("/host/format").asString()).isEqualTo("hostname");
      assertThat(properties.at("/half/multipleOf").asDouble()).isEqualTo(0.5);
      assertThat(properties.at("/tags/minItems").asInt()).isEqualTo(1);
      assertThat(properties.at("/tags/maxItems").asInt()).isEqualTo(3);
      assertThat(properties.at("/tags/uniqueItems").asBoolean()).isTrue();
      assertThat(properties.at("/codes/description").asString()).isEqualTo("Some codes");
      assertThat(properties.at("/jakartaFirst/minimum").asInt()).isEqualTo(5);
    }

    @Test
    void an_exclusive_bound_rejects_the_bound_itself() {
      SchemaValidator validator = SchemaValidator.compile(parameters);

      assertThat(validator.validate(mapper.readTree("{\"above\": 0}")))
          .extracting(SchemaViolation::pointer)
          .contains("/above");
      assertThat(validator.validate(mapper.readTree("{\"text\": \"" + "x".repeat(11) + "\"}")))
          .extracting(SchemaViolation::pointer)
          .contains("/text");
    }

    @Test
    void a_bound_that_is_not_a_number_is_no_bound() {
      JsonNode notANumber = parameters.at("/properties/notANumber");

      assertThat(notANumber.has("minimum")).isFalse();
      assertThat(notANumber.get("maximum").asInt()).isEqualTo(10);
    }
  }

  @Nested
  class Descriptions_are_required {

    @Test
    void
        a_record_argument_component_without_a_description_fails_startup_naming_record_and_component() {
      ToolSignature bare = signature("bare");

      assertThatThrownBy(() -> generator.inputSchema(bare))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith(bare.subject())
          .hasMessageEndingWith(
              "add @Schema(description = \"…\") to component maxMiles of record Bare");
    }

    @Test
    void a_nested_record_component_needs_one_too() {
      ToolSignature nesting = signature("nesting");

      assertThatThrownBy(() -> generator.inputSchema(nesting))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageEndingWith(
              "add @Schema(description = \"…\") to component maxMiles of record Bare");
    }
  }

  @Nested
  class The_java_type_alone_decides_what_is_optional {

    @Test
    void a_schema_required_mode_on_a_parameter_fails_startup_naming_the_fix() {
      Method method = method("requiredModeParameter");

      assertThatThrownBy(() -> ToolSignature.of(method, Tools.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(Tools.class.getName() + ".requiredModeParameter")
          .hasMessageContaining("parameter 'forced'")
          .hasMessageContaining("@Schema(requiredMode = REQUIRED)")
          .hasMessageContaining("declare it Optional or @Nullable instead");
    }

    @Test
    void a_schema_nullable_on_a_parameter_fails_startup_naming_the_fix() {
      Method method = method("nullableParameter");

      assertThatThrownBy(() -> ToolSignature.of(method, Tools.class))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("parameter 'maybeNull'")
          .hasMessageContaining("@Schema(nullable = true)")
          .hasMessageContaining("declare it Optional or @Nullable instead");
    }

    @Test
    void a_schema_nullable_on_a_record_component_fails_startup_naming_the_fix() {
      ToolSignature flagged = signature("flagged");

      assertThatThrownBy(() -> generator.inputSchema(flagged))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(Tools.class.getName() + ".flagged")
          .hasMessageContaining("component 'maybeNull' of " + Flagged.class.getName())
          .hasMessageContaining("@Schema(nullable = true)")
          .hasMessageContaining("declare it Optional or @Nullable instead");
      assertThatThrownBy(() -> generator.outputSchema(flagged))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("component 'maybeNull' of " + Flagged.class.getName());
    }

    @Test
    void a_schema_required_mode_on_a_record_component_fails_startup_naming_the_fix() {
      ToolSignature moded = signature("moded");

      assertThatThrownBy(() -> generator.inputSchema(moded))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("component 'loose' of " + Moded.class.getName())
          .hasMessageContaining("@Schema(requiredMode = NOT_REQUIRED)")
          .hasMessageContaining("declare it Optional or @Nullable instead");
    }

    @Test
    void an_optional_component_is_not_required_and_a_primitive_is() {
      JsonNode schema = generator.inputSchema(signature("mixed"));
      JsonNode mixed = deref(schema, schema.at("/properties/value"));

      assertThat(mixed.get("required").valueStream().map(JsonNode::asString))
          .containsExactly("count");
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

  @Nested
  class Tool_parameters {

    private final JsonNode schema = generator.inputSchema(signature("parameters"));

    @ParameterizedTest
    @ValueSource(
        strings = {
          "blank",
          "notEmpty",
          "sized",
          "tags",
          "atLeast",
          "atMost",
          "decimalMin",
          "decimalMax",
          "positive",
          "positiveOrZero",
          "negative",
          "negativeOrZero",
          "slug",
          "email",
          "must"
        })
    void jakarta_constraints_on_tool_parameters_become_keywords(String name) {
      JsonNode parameter = schema.at("/properties/" + name);
      JsonNode component = properties("constrained").get(name);

      assertThat(parameter.propertyNames()).hasSizeGreaterThanOrEqualTo(1);
      assertThat(parameter).isEqualTo(component);
    }

    @Test
    void a_parameter_constraint_gives_the_keywords_a_component_gets() {
      assertThat(schema.at("/properties/blank/minLength").asInt()).isEqualTo(1);
      assertThat(schema.at("/properties/tags/maxItems").asInt()).isEqualTo(3);
      assertThat(schema.at("/properties/email/format").asString()).isEqualTo("email");
    }

    @Test
    void swagger_schema_on_tool_parameters_becomes_keywords() {
      JsonNode documented = properties("documented");

      for (String name : List.of("city", "rating", "country", "units", "preferred")) {
        assertThat(schema.at("/properties/" + name)).as(name).isEqualTo(documented.get(name));
      }
      assertThat(schema.at("/properties/rating/examples/0").isNumber()).isTrue();
    }

    @Test
    void not_null_leaves_required_to_clew_and_keywords_survive_nullability() {
      assertThat(schema.get("required").valueStream().map(JsonNode::asString))
          .contains("must")
          .doesNotContain("maybe", "shortish");
      assertThat(schema.at("/properties/shortish/maxLength").asInt()).isEqualTo(4);
      assertThat(schema.at("/properties/shortish/type").valueStream().map(JsonNode::asString))
          .containsExactly("string", "null");
    }
  }

  @Nested
  class Size_and_not_blank {

    private final JsonNode parameters = generator.inputSchema(signature("sized"));

    @Test
    void a_size_with_only_a_maximum_writes_only_the_maximum() {
      JsonNode maxOnly = parameters.at("/properties/maxOnly");

      assertThat(maxOnly.has("minLength")).isFalse();
      assertThat(maxOnly.get("maxLength").asInt()).isEqualTo(10);
      assertThat(maxOnly).isEqualTo(properties("sizes").get("maxOnly"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"blankThenSize", "sizeThenBlank", "bigMin", "items"})
    void not_blank_and_size_give_the_component_keywords_in_either_order(String name) {
      assertThat(parameters.at("/properties/" + name)).isEqualTo(properties("sizes").get(name));
    }

    @Test
    void the_minimum_is_a_positive_size_minimum_else_the_one_not_blank_implies() {
      assertThat(parameters.at("/properties/blankThenSize/minLength").asInt()).isEqualTo(1);
      assertThat(parameters.at("/properties/sizeThenBlank/minLength").asInt()).isEqualTo(1);
      assertThat(parameters.at("/properties/bigMin/minLength").asInt()).isEqualTo(3);
    }
  }
}
