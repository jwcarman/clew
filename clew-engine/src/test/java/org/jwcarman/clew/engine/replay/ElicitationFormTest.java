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
package org.jwcarman.clew.engine.replay;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.networknt.schema.InputFormat;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.lang.reflect.Method;
import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.engine.handler.AnnotationText;
import org.jwcarman.clew.engine.tool.ToolSchemaGenerator;
import org.jwcarman.clew.engine.tool.ToolSignature;
import org.jwcarman.clew.model.SpecSchema;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * What the form says about a field (title, description, bounds, formats, defaults) and how the
 * answer is checked against it.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ElicitationFormTest {

  private static final JsonMapper BINDING = JsonMapper.builder().build();

  enum Portion {
    SMALL,
    LARGE
  }

  record Undescribed(String trail, int partySize) {}

  record Titled(
      @Schema(title = "Full name", description = "As on your passport") String name,
      @Schema(title = "Years", description = "How old") int age,
      String plain) {}

  record Bounded(
      @Size(min = 2, max = 10) String code,
      @NotBlank String filled,
      @Email String email,
      @Min(1) @Max(9) int rating,
      @Schema(minimum = "0.5", maximum = "2.5") double ratio,
      @Size(min = 1, max = 2) List<Portion> sizes,
      @Schema(defaultValue = "hello") String greeting,
      @Schema(defaultValue = "3") int count,
      @Schema(defaultValue = "true") boolean flag,
      @Schema(defaultValue = "LARGE") Portion size) {}

  record Outside(
      @Pattern(regexp = "[a-z]+") String slug,
      @Positive int positive,
      @Schema(example = "Paris") String city,
      @Schema(allowableValues = {"a", "b"}) String letter,
      @Schema(defaultValue = "many") int notANumber,
      @Schema(defaultValue = "MEDIUM") Portion notAValue) {}

  record Unenforceable(@Size(max = 4) boolean flag) {}

  record Dated(
      URI uri,
      LocalDate day,
      OffsetDateTime at,
      ZonedDateTime zoned,
      Instant instant,
      Optional<LocalDate> maybe,
      @Email LocalDate stillADate) {}

  record Leaving(
      String must,
      Optional<String> maybe,
      OptionalInt count,
      OptionalLong big,
      OptionalDouble ratio,
      @Nullable String note,
      @Nullable List<Portion> sizes,
      Set<Portion> required) {}

  record Hard(
      @Pattern(regexp = "[a-z]+") String slug,
      @Positive int positive,
      @Schema(allowableValues = {"metric", "imperial"}) String units) {}

  record Slugged(@Pattern(regexp = "[a-z]+") Optional<String> slug, @Positive OptionalInt count) {}

  record Backwards(@Size(min = 5, max = 2) String name) {}

  record Placeheld(
      @Schema(title = "${form.title}", description = "About ${form.title}") String name) {}

  record PrimitiveNullable(@Nullable int count) {}

  record Hidden(String name, @JsonIgnore @Nullable String secret) {}

  record Sized(
      @Schema(description = "The name") @Size(max = 10) String name,
      @Schema(description = "The email") @Email String email,
      @Schema(description = "The rating") @Min(2) int rating) {}

  /** Limits on the value inside an {@code Optional}. */
  record InnerLimits(
      Optional<@Size(max = 4) String> code,
      Optional<@Min(1) Integer> count,
      Optional<@Size(max = 2) List<Portion>> sizes) {}

  static class Tools {
    @ClewTool(description = "Sized")
    public String sized(@Schema(description = "The value") Sized value) {
      return value.name();
    }
  }

  private static ElicitationShape shape(Class<?> type) {
    return ElicitationShape.of(type, BINDING);
  }

  private static JsonNode json(String text) {
    return BINDING.readTree(text);
  }

  private static JsonNode property(Class<?> type, String name) {
    // Printed and parsed again: an annotation's bound is a decimal node, the expectation an int.
    return json(shape(type).requestedSchema().at("/properties/" + name).toString());
  }

  private static List<String> keywords(JsonNode node) {
    return node.propertyNames().stream().toList();
  }

  private static String rejection(Class<?> type, String content) {
    ElicitationShape shape = shape(type);
    JsonNode answer = json(content);
    return assertThatThrownBy(() -> shape.read(answer))
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .actual()
        .getMessage();
  }

  @Nested
  class Titles_and_descriptions {

    @Test
    void a_schema_title_on_a_record_component_reaches_the_elicited_form() {
      assertThat(property(Titled.class, "name"))
          .isEqualTo(
              json(
                  "{\"type\":\"string\",\"title\":\"Full name\","
                      + "\"description\":\"As on your passport\"}"));
      assertThat(property(Titled.class, "age"))
          .isEqualTo(
              json("{\"type\":\"integer\",\"title\":\"Years\",\"description\":\"How old\"}"));
    }

    @Test
    void an_unannotated_component_has_only_its_type() {
      assertThat(property(Titled.class, "plain")).isEqualTo(json("{\"type\":\"string\"}"));
    }

    @Test
    void an_elicited_record_needs_no_descriptions() {
      assertThat(property(Undescribed.class, "trail")).isEqualTo(json("{\"type\":\"string\"}"));
      assertThat(property(Undescribed.class, "partySize"))
          .isEqualTo(json("{\"type\":\"integer\"}"));
    }
  }

  @Nested
  class Bounds_and_formats {

    @Test
    void bounds_and_formats_reach_the_form() {
      assertThat(property(Bounded.class, "code"))
          .isEqualTo(json("{\"type\":\"string\",\"minLength\":2,\"maxLength\":10}"));
      assertThat(property(Bounded.class, "filled"))
          .isEqualTo(json("{\"type\":\"string\",\"minLength\":1}"));
      assertThat(property(Bounded.class, "email"))
          .isEqualTo(json("{\"type\":\"string\",\"format\":\"email\"}"));
      assertThat(property(Bounded.class, "rating"))
          .isEqualTo(json("{\"type\":\"integer\",\"minimum\":1,\"maximum\":9}"));
      assertThat(property(Bounded.class, "ratio"))
          .isEqualTo(json("{\"type\":\"number\",\"minimum\":0.5,\"maximum\":2.5}"));
      assertThat(property(Bounded.class, "sizes"))
          .isEqualTo(
              json(
                  "{\"type\":\"array\",\"items\":{\"anyOf\":["
                      + "{\"const\":\"SMALL\",\"title\":\"SMALL\"},"
                      + "{\"const\":\"LARGE\",\"title\":\"LARGE\"}]},"
                      + "\"minItems\":1,\"maxItems\":2}"));
    }

    @Test
    void defaults_of_the_right_kind_reach_the_form() {
      assertThat(property(Bounded.class, "greeting").get("default").asString()).isEqualTo("hello");
      assertThat(property(Bounded.class, "count").get("default").asInt()).isEqualTo(3);
      assertThat(property(Bounded.class, "flag").get("default").asBoolean()).isTrue();
      assertThat(property(Bounded.class, "size").get("default").asString()).isEqualTo("LARGE");
    }

    @Test
    void keywords_outside_the_form_vocabulary_are_left_out() {
      ObjectNode schema = shape(Outside.class).requestedSchema();

      assertThat(schema.at("/properties/slug")).isEqualTo(json("{\"type\":\"string\"}"));
      assertThat(schema.at("/properties/positive")).isEqualTo(json("{\"type\":\"integer\"}"));
      assertThat(schema.at("/properties/city")).isEqualTo(json("{\"type\":\"string\"}"));
      assertThat(schema.at("/properties/letter")).isEqualTo(json("{\"type\":\"string\"}"));
      // A default that is no number, or no value of the enum, is not offered.
      assertThat(schema.at("/properties/notANumber")).isEqualTo(json("{\"type\":\"integer\"}"));
      assertThat(keywords(schema.at("/properties/notAValue"))).containsExactly("type", "oneOf");
    }

    @Test
    void a_constraint_nothing_would_enforce_is_refused() {
      assertThatThrownBy(() -> shape(Unenforceable.class))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("'flag'")
          .hasMessageContaining("@Size");
    }

    @ParameterizedTest
    @ValueSource(classes = {Titled.class, Bounded.class, Outside.class, Dated.class, Leaving.class})
    void the_form_is_a_valid_elicit_request_schema(Class<?> type) {
      ObjectNode params = BINDING.createObjectNode();
      params.put("mode", "form");
      params.put("message", "Please answer");
      params.set("requestedSchema", shape(type).requestedSchema());

      assertThat(
              SpecSchema.definition("ElicitRequestFormParams")
                  .validate(params.toString(), InputFormat.JSON))
          .isEmpty();
    }
  }

  @Nested
  class Dates_and_uris {

    @Test
    void dates_and_uris_are_allowed_and_formatted() {
      assertThat(property(Dated.class, "uri"))
          .isEqualTo(json("{\"type\":\"string\",\"format\":\"uri\"}"));
      assertThat(property(Dated.class, "day"))
          .isEqualTo(json("{\"type\":\"string\",\"format\":\"date\"}"));
      assertThat(property(Dated.class, "at"))
          .isEqualTo(json("{\"type\":\"string\",\"format\":\"date-time\"}"));
      assertThat(property(Dated.class, "zoned"))
          .isEqualTo(json("{\"type\":\"string\",\"format\":\"date-time\"}"));
      assertThat(property(Dated.class, "instant"))
          .isEqualTo(json("{\"type\":\"string\",\"format\":\"date-time\"}"));
      assertThat(property(Dated.class, "maybe"))
          .isEqualTo(json("{\"type\":\"string\",\"format\":\"date\"}"));
      // The type decides: an @Email on a date does not turn it into an email.
      assertThat(property(Dated.class, "stillADate").get("format").asString()).isEqualTo("date");
    }

    @Test
    void a_valid_answer_is_read_into_the_record() {
      Object read =
          shape(Dated.class)
              .read(
                  json(
                      "{\"uri\":\"https://example.com/a\",\"day\":\"2026-12-18\","
                          + "\"at\":\"2026-12-18T10:15:30+01:00\","
                          + "\"zoned\":\"2026-12-18T10:15:30Z\","
                          + "\"instant\":\"2026-12-18T10:15:30Z\",\"stillADate\":\"2026-01-02\"}"));

      assertThat(read)
          .isEqualTo(
              new Dated(
                  URI.create("https://example.com/a"),
                  LocalDate.of(2026, 12, 18),
                  OffsetDateTime.parse("2026-12-18T09:15:30Z"),
                  ZonedDateTime.parse("2026-12-18T10:15:30Z"),
                  Instant.parse("2026-12-18T10:15:30Z"),
                  Optional.empty(),
                  LocalDate.of(2026, 1, 2)));
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "\"uri\":\"/relative/path\"",
          "\"uri\":\"not a uri\"",
          "\"day\":\"2026-13-45\"",
          "\"day\":\"18/12/2026\"",
          "\"at\":\"2026-12-18T10:15:30\"",
          "\"instant\":\"yesterday\""
        })
    void an_answer_that_is_not_in_the_format_is_rejected(String bad) {
      String content =
          "{\"uri\":\"https://example.com\",\"day\":\"2026-12-18\","
              + "\"at\":\"2026-12-18T10:15:30Z\",\"zoned\":\"2026-12-18T10:15:30Z\","
              + "\"instant\":\"2026-12-18T10:15:30Z\",\"stillADate\":\"2026-01-02\","
              + bad
              + "}";

      assertThat(rejection(Dated.class, content))
          .startsWith("The elicited content does not match the requested schema: ")
          .contains("RFC");
    }
  }

  @Nested
  class Answers {

    @Test
    void an_answer_violating_a_bound_is_rejected() {
      String ok = "\"filled\":\"x\",\"email\":\"a@b.co\",\"rating\":5,\"ratio\":1.0,";
      String tail = ",\"greeting\":\"g\",\"count\":1,\"flag\":true,\"size\":\"LARGE\"}";

      assertThat(rejection(Bounded.class, "{\"code\":\"a\"," + ok + "\"sizes\":[\"SMALL\"]" + tail))
          .contains("/code")
          .doesNotContain("\"a\"");
      assertThat(
              rejection(
                  Bounded.class,
                  "{\"code\":\"" + "x".repeat(11) + "\"," + ok + "\"sizes\":[\"SMALL\"]" + tail))
          .contains("/code");
      assertThat(
              rejection(
                  Bounded.class,
                  "{\"code\":\"ab\","
                      + ok.replace("a@b.co", "nope")
                      + "\"sizes\":[\"SMALL\"]"
                      + tail))
          .contains("/email");
      assertThat(
              rejection(
                  Bounded.class,
                  "{\"code\":\"ab\"," + ok.replace("5", "10") + "\"sizes\":[\"SMALL\"]" + tail))
          .contains("/rating");
      assertThat(rejection(Bounded.class, "{\"code\":\"ab\"," + ok + "\"sizes\":[]" + tail))
          .contains("/sizes");
      assertThat(
              rejection(
                  Bounded.class,
                  "{\"code\":\"ab\"," + ok + "\"sizes\":[\"SMALL\",\"LARGE\",\"SMALL\"]" + tail))
          .contains("/sizes");
    }

    @Test
    void every_violation_is_listed() {
      String message =
          rejection(
              Bounded.class,
              "{\"code\":\"a\",\"filled\":\"x\",\"email\":\"nope\",\"rating\":0,\"ratio\":1.0,"
                  + "\"sizes\":[\"SMALL\"],\"greeting\":\"g\",\"count\":1,\"flag\":true,"
                  + "\"size\":\"LARGE\"}");

      assertThat(message).contains("/code").contains("/email").contains("/rating");
    }

    @Test
    void an_answer_within_the_bounds_is_read() {
      Object read =
          shape(Sized.class)
              .read(json("{\"name\":\"Ada\",\"email\":\"ada@example.com\",\"rating\":2}"));

      assertThat(read).isEqualTo(new Sized("Ada", "ada@example.com", 2));
    }
  }

  @Nested
  class Limits_inside_an_optional {

    @Test
    void the_form_shows_them() {
      assertThat(property(InnerLimits.class, "code"))
          .isEqualTo(json("{\"type\":\"string\",\"maxLength\":4}"));
      assertThat(property(InnerLimits.class, "count"))
          .isEqualTo(json("{\"type\":\"integer\",\"minimum\":1}"));
      assertThat(property(InnerLimits.class, "sizes").get("maxItems").asInt()).isEqualTo(2);
    }

    @Test
    void an_answer_is_held_to_them() {
      assertThat(rejection(InnerLimits.class, "{\"code\":\"abcde\"}")).contains("/code");
      assertThat(rejection(InnerLimits.class, "{\"count\":0}")).contains("/count");
      assertThat(shape(InnerLimits.class).read(json("{\"code\":\"abcd\",\"count\":1}")))
          .isEqualTo(new InnerLimits(Optional.of("abcd"), Optional.of(1), Optional.empty()));
    }
  }

  @Nested
  class Constraints_the_form_cannot_show {

    private static final String UNITS_OK = "\"units\":\"metric\"";

    @Test
    void the_form_shows_none_of_them() {
      ObjectNode schema = shape(Hard.class).requestedSchema();

      assertThat(schema.at("/properties/slug")).isEqualTo(json("{\"type\":\"string\"}"));
      assertThat(schema.at("/properties/positive")).isEqualTo(json("{\"type\":\"integer\"}"));
      assertThat(schema.at("/properties/units")).isEqualTo(json("{\"type\":\"string\"}"));
    }

    @Test
    void constraints_the_form_cannot_show_are_still_enforced() {
      assertThat(rejection(Hard.class, "{\"slug\":\"ABC\",\"positive\":1," + UNITS_OK + "}"))
          .contains("/slug");
      assertThat(rejection(Hard.class, "{\"slug\":\"abc\",\"positive\":0," + UNITS_OK + "}"))
          .contains("/positive");
      assertThat(rejection(Hard.class, "{\"slug\":\"abc\",\"positive\":1,\"units\":\"furlongs\"}"))
          .contains("/units");
      assertThat(shape(Hard.class).read(json("{\"slug\":\"abc\",\"positive\":1," + UNITS_OK + "}")))
          .isEqualTo(new Hard("abc", 1, "metric"));
    }

    @Test
    void a_pattern_must_match_the_whole_answer() {
      assertThat(rejection(Hard.class, "{\"slug\":\"ABCabcABC\",\"positive\":1," + UNITS_OK + "}"))
          .contains("/slug");
    }

    @Test
    void a_present_value_of_an_optional_component_is_held_to_the_full_schema() {
      assertThat(rejection(Slugged.class, "{\"slug\":\"ABC\"}")).contains("/slug");
      assertThat(rejection(Slugged.class, "{\"count\":0}")).contains("/count");
      assertThat(shape(Slugged.class).read(json("{\"slug\":\"abc\",\"count\":2}")))
          .isEqualTo(new Slugged(Optional.of("abc"), OptionalInt.of(2)));
      assertThat(shape(Slugged.class).read(json("{}")))
          .isEqualTo(new Slugged(Optional.empty(), OptionalInt.empty()));
    }
  }

  @Nested
  class Placeholders {

    @Test
    void schema_text_resolves_placeholders_as_tool_descriptions_do() {
      ElicitationShape shape =
          ElicitationShape.of(
              Placeheld.class,
              BINDING,
              text -> text.replace("${form.title}", "Resolved"),
              new ToolSchemaGenerator(BINDING));

      assertThat(shape.requestedSchema().at("/properties/name"))
          .isEqualTo(
              json(
                  "{\"type\":\"string\",\"title\":\"Resolved\",\"description\":\"About Resolved\"}"));
    }

    @Test
    void an_unresolvable_placeholder_names_the_record_and_attribute() {
      AnnotationText failing =
          text -> {
            throw new IllegalArgumentException("no value for form.title");
          };

      ToolSchemaGenerator generator = new ToolSchemaGenerator(BINDING);

      assertThatThrownBy(() -> ElicitationShape.of(Placeheld.class, BINDING, failing, generator))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessageContaining(Placeheld.class.getName())
          .hasMessageContaining("@Schema title of component 'name'")
          .hasMessageContaining("no value for form.title");
    }

    @Test
    void the_shapes_cache_resolves_with_its_text() {
      ElicitationShapes shapes = new ElicitationShapes(BINDING, text -> "R");

      assertThat(
              shapes
                  .shape(Placeheld.class)
                  .requestedSchema()
                  .at("/properties/name/title")
                  .asString())
          .isEqualTo("R");
    }
  }

  @Nested
  class Rejected_fields {

    @Test
    void a_minimum_above_its_maximum_is_rejected() {
      assertThatThrownBy(() -> shape(Backwards.class))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining(Backwards.class.getName() + " cannot be elicited: name is ")
          .hasMessageContaining("its minLength is above its maxLength");
    }

    @Test
    void a_primitive_with_a_nullable_is_rejected_as_a_tool_parameter_would_be() {
      assertThatThrownBy(() -> shape(PrimitiveNullable.class))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining(PrimitiveNullable.class.getName());
    }
  }

  @Nested
  class One_annotation_two_schemas {

    @Test
    void one_annotation_drives_tool_and_form_schemas() throws NoSuchMethodException {
      Method method = Tools.class.getMethod("sized", Sized.class);
      JsonNode tool =
          new ToolSchemaGenerator(BINDING).inputSchema(ToolSignature.of(method, Tools.class));
      JsonNode reference = tool.at("/properties/value");
      JsonNode argument =
          reference.has("$ref")
              ? tool.at(reference.get("$ref").asString().substring(1))
              : reference;
      JsonNode form = json(shape(Sized.class).requestedSchema().toString());

      for (String name : List.of("name", "email", "rating")) {
        assertThat(form.at("/properties/" + name))
            .as(name)
            .isEqualTo(json(argument.at("/properties/" + name).toString()));
      }
      assertThat(form.at("/properties/name/maxLength").asInt()).isEqualTo(10);
      // Both enforce it: the tool's validator and the form's answer check.
      assertThat(
              rejection(
                  Sized.class,
                  "{\"name\":\"" + "x".repeat(11) + "\",\"email\":\"a@b.co\",\"rating\":2}"))
          .contains("/name");
    }
  }

  @Nested
  class Nullability_of_components {

    @Test
    void elicitation_nullability_matches_tool_parameters() {
      JsonNode required = shape(Leaving.class).requestedSchema().get("required");

      assertThat(required.valueStream().map(JsonNode::asString))
          .containsExactly("must", "required");
    }

    @Test
    void the_optional_kinds_have_their_value_types() {
      assertThat(property(Leaving.class, "count").get("type").asString()).isEqualTo("integer");
      assertThat(property(Leaving.class, "big").get("type").asString()).isEqualTo("integer");
      assertThat(property(Leaving.class, "ratio").get("type").asString()).isEqualTo("number");
    }

    @Test
    void absent_optional_and_nullable_components_bind_empty() {
      Object read = shape(Leaving.class).read(json("{\"must\":\"m\",\"required\":[\"SMALL\"]}"));

      assertThat(read)
          .isEqualTo(
              new Leaving(
                  "m",
                  Optional.empty(),
                  OptionalInt.empty(),
                  OptionalLong.empty(),
                  OptionalDouble.empty(),
                  null,
                  null,
                  Set.of(Portion.SMALL)));
    }

    @Test
    void a_required_component_is_still_required() {
      assertThat(rejection(Leaving.class, "{\"required\":[\"SMALL\"]}"))
          .isEqualTo(
              "The elicited content does not match the requested schema:"
                  + " /must: required property 'must' not found");
    }

    @Test
    void a_declaration_nullable_makes_a_component_optional() {
      JsonNode schema = shape(DeclaredNullable.class).requestedSchema();

      assertThat(schema.get("required").valueStream().map(JsonNode::asString))
          .containsExactly("plain");
      assertThat(schema.at("/properties").propertyNames()).containsExactly("note", "plain");
    }

    @Test
    void an_ignored_nullable_component_is_not_asked_for() {
      assertThat(shape(Hidden.class).requestedSchema().at("/properties").propertyNames())
          .containsExactly("name");
    }
  }
}
