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

import com.networknt.schema.InputFormat;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.Choice;
import org.jwcarman.clew.api.ElicitOptions;
import org.jwcarman.clew.model.SpecSchema;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Defaults and choices merged into a form per call, and the answer held to them. */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ElicitationOptionsTest {

  private static final JsonMapper BINDING = JsonMapper.builder().build();

  private static final List<Choice> CITIES =
      List.of(Choice.of("cle", "Cleveland"), Choice.of("cin", "Cincinnati"));

  enum Size3 {
    SMALL,
    LARGE
  }

  record Limited(
      @Size(max = 3) String code, @Min(2) int number, Set<String> tags, List<String> list) {}

  record Trip(String city, int count, List<String> extras) {}

  record Picks(
      String city,
      Optional<Set<String>> extras,
      @Schema(defaultValue = "zzz") String other,
      @Size(max = 5) String code,
      Size3 size,
      List<Size3> sizes,
      boolean flag,
      double ratio,
      LocalDate day,
      URI uri,
      @Schema(defaultValue = "cle") String sticky,
      @Schema(defaultValue = "7") int number) {}

  private static final String PICKS_OK =
      "\"city\":\"cle\",\"other\":\"o\",\"code\":\"abc\",\"size\":\"SMALL\",\"sizes\":[],"
          + "\"flag\":true,\"ratio\":1.5,\"day\":\"2026-12-18\",\"uri\":\"https://e.com\","
          + "\"sticky\":\"cle\",\"number\":1";

  private static ElicitationShape shape(Class<?> type) {
    return ElicitationShape.of(type, BINDING);
  }

  private static JsonNode json(String text) {
    return BINDING.readTree(text);
  }

  private static JsonNode property(ObjectNode schema, String name) {
    return json(schema.at("/properties/" + name).toString());
  }

  private static ElicitOptions trip() {
    return ElicitOptions.create()
        .choices("city", CITIES)
        .choices("extras", List.of(Choice.of("bag", "Bag"), Choice.of("meal")));
  }

  private static String rejection(ElicitationShape shape, String content, ElicitOptions options) {
    JsonNode answer = json(content);
    return assertThatThrownBy(() -> shape.read(answer, options))
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .actual()
        .getMessage();
  }

  private static String failure(Class<?> type, ElicitOptions options) {
    ElicitationShape shape = shape(type);
    return assertThatThrownBy(() -> shape.requestedSchema(options))
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .actual()
        .getMessage();
  }

  @Nested
  class Choices {

    @Test
    void choices_become_one_of_with_titles() {
      ObjectNode schema = shape(Trip.class).requestedSchema(trip());

      assertThat(property(schema, "city"))
          .isEqualTo(
              json(
                  "{\"type\":\"string\",\"oneOf\":[{\"const\":\"cle\",\"title\":\"Cleveland\"},"
                      + "{\"const\":\"cin\",\"title\":\"Cincinnati\"}]}"));
    }

    @Test
    void multi_select_choices_become_an_array_of_any_of() {
      ObjectNode schema = shape(Trip.class).requestedSchema(trip());

      assertThat(property(schema, "extras"))
          .isEqualTo(
              json(
                  "{\"type\":\"array\",\"items\":{\"anyOf\":[{\"const\":\"bag\",\"title\":\"Bag\"},"
                      + "{\"const\":\"meal\",\"title\":\"meal\"}]}}"));
    }

    @Test
    void a_multi_select_works_inside_an_optional_and_as_a_set() {
      ObjectNode schema =
          shape(Picks.class)
              .requestedSchema(
                  ElicitOptions.create().choices("extras", CITIES).choices("city", CITIES));

      assertThat(property(schema, "extras").get("items").has("anyOf")).isTrue();
      assertThat(schema.get("required").toString()).doesNotContain("extras");
    }

    @Test
    void the_form_with_choices_is_a_valid_elicit_request_schema() {
      ObjectNode params = BINDING.createObjectNode();
      params.put("mode", "form");
      params.put("message", "Please answer");
      params.set("requestedSchema", shape(Trip.class).requestedSchema(trip()));

      assertThat(
              SpecSchema.definition("ElicitRequestFormParams")
                  .validate(params.toString(), InputFormat.JSON))
          .isEmpty();
    }

    @Test
    void answers_outside_the_choices_are_rejected() {
      ElicitationShape shape = shape(Trip.class);

      assertThat(
              rejection(shape, "{\"city\":\"Cleveland\",\"count\":1,\"extras\":[\"bag\"]}", trip()))
          .startsWith("The elicited content does not match the requested schema: ")
          .doesNotContain("Cleveland");
      assertThat(rejection(shape, "{\"city\":\"cle\",\"count\":1,\"extras\":[\"jet\"]}", trip()))
          .startsWith("The elicited content does not match the requested schema: ");
      assertThat(rejection(shape, "{\"city\":\"cle\",\"count\":1,\"extras\":\"bag\"}", trip()))
          .isEqualTo("extras must be an array of strings");
      assertThat(rejection(shape, "{\"city\":\"cle\",\"count\":1,\"extras\":[1]}", trip()))
          .isEqualTo("extras must be an array of strings");
    }

    @Test
    void answers_inside_the_choices_are_read_into_the_record() {
      Object read =
          shape(Trip.class)
              .read(json("{\"city\":\"cin\",\"count\":2,\"extras\":[\"bag\",\"meal\"]}"), trip());

      assertThat(read).isEqualTo(new Trip("cin", 2, List.of("bag", "meal")));
    }

    @Test
    void choices_are_enforced_even_where_the_full_schema_accepts_the_answer() {
      // Any string satisfies the type's own schema, so only the choices can reject this.
      ElicitationShape shape = shape(Trip.class);

      assertThat(
              shape.read(
                  json("{\"city\":\"zzz\",\"count\":1,\"extras\":[]}"),
                  trip().choices("city", List.of(Choice.of("zzz")))))
          .isEqualTo(new Trip("zzz", 1, List.of()));
      assertThat(rejection(shape, "{\"city\":\"zzz\",\"count\":1,\"extras\":[]}", trip()))
          .contains("city");
    }

    @Test
    void the_form_keywords_that_fix_the_values_are_dropped_with_choices() {
      ObjectNode schema =
          shape(Picks.class)
              .requestedSchema(
                  ElicitOptions.create()
                      .choices("city", CITIES)
                      .choices("code", List.of(Choice.of("abc")))
                      .choices("extras", CITIES));

      assertThat(property(schema, "code").has("maxLength")).isFalse();
    }

    @Test
    void the_bound_the_form_dropped_is_still_enforced_by_the_full_schema() {
      ElicitationShape shape = shape(Picks.class);
      ElicitOptions options =
          ElicitOptions.create()
              .choices("city", CITIES)
              .choices("code", List.of(Choice.of("toolong")))
              .choices("extras", CITIES);

      assertThat(rejection(shape, "{" + PICKS_OK.replace("\"abc\"", "\"toolong\"") + "}", options))
          .contains("code");
    }

    @Test
    void a_static_default_outside_the_choices_is_dropped_and_one_inside_is_kept() {
      ObjectNode schema =
          shape(Picks.class)
              .requestedSchema(
                  ElicitOptions.create()
                      .choices("city", CITIES)
                      .choices("other", CITIES)
                      .choices("sticky", CITIES)
                      .choices("extras", CITIES));

      assertThat(property(schema, "other").has("default")).isFalse();
      assertThat(property(schema, "sticky").get("default").asString()).isEqualTo("cle");
    }
  }

  @Nested
  class Defaults {

    @Test
    void defaults_are_sent() {
      ObjectNode schema =
          shape(Picks.class)
              .requestedSchema(
                  ElicitOptions.create()
                      .choices("city", CITIES)
                      .choices("extras", CITIES)
                      .defaultValue("city", "cin")
                      .defaultValue("extras", Set.of("cle"))
                      .defaultValue("code", "ab")
                      .defaultValue("size", Size3.LARGE)
                      .defaultValue("sizes", List.of(Size3.SMALL))
                      .defaultValue("flag", true)
                      .defaultValue("ratio", 2)
                      .defaultValue("day", LocalDate.of(2026, 12, 18))
                      .defaultValue("uri", URI.create("https://e.com"))
                      .defaultValue("number", 3));

      assertThat(property(schema, "city").get("default").asString()).isEqualTo("cin");
      assertThat(property(schema, "extras").get("default")).isEqualTo(json("[\"cle\"]"));
      assertThat(property(schema, "code").get("default").asString()).isEqualTo("ab");
      assertThat(property(schema, "size").get("default").asString()).isEqualTo("LARGE");
      assertThat(property(schema, "sizes").get("default")).isEqualTo(json("[\"SMALL\"]"));
      assertThat(property(schema, "flag").get("default").asBoolean()).isTrue();
      assertThat(property(schema, "ratio").get("default").asDouble()).isEqualTo(2.0);
      assertThat(property(schema, "day").get("default").asString()).isEqualTo("2026-12-18");
      assertThat(property(schema, "uri").get("default").asString()).isEqualTo("https://e.com");
      assertThat(property(schema, "number").get("default").asInt()).isEqualTo(3);
    }

    @Test
    void a_runtime_default_overrides_a_static_one() {
      ObjectNode plain =
          shape(Picks.class)
              .requestedSchema(
                  ElicitOptions.create().choices("city", CITIES).choices("extras", CITIES));
      ObjectNode overridden =
          shape(Picks.class)
              .requestedSchema(
                  ElicitOptions.create()
                      .choices("city", CITIES)
                      .choices("extras", CITIES)
                      .defaultValue("other", "mine")
                      .defaultValue("number", 9));

      assertThat(property(plain, "other").get("default").asString()).isEqualTo("zzz");
      assertThat(property(overridden, "other").get("default").asString()).isEqualTo("mine");
      assertThat(property(overridden, "number").get("default").asInt()).isEqualTo(9);
    }

    @Test
    void the_form_with_defaults_is_a_valid_elicit_request_schema() {
      ObjectNode params = BINDING.createObjectNode();
      params.put("mode", "form");
      params.put("message", "Please answer");
      params.set(
          "requestedSchema",
          shape(Trip.class)
              .requestedSchema(
                  trip().defaultValue("count", 3).defaultValue("extras", List.of("bag"))));

      assertThat(
              SpecSchema.definition("ElicitRequestFormParams")
                  .validate(params.toString(), InputFormat.JSON))
          .isEmpty();
    }
  }

  @Nested
  class Fail_fast {

    @Test
    void choices_on_a_non_string_component_fail_fast() {
      assertThat(failure(Trip.class, trip().choices("count", List.of(Choice.of("1")))))
          .contains(Trip.class.getName() + ".count")
          .contains("String, List<String> or Set<String>")
          .contains("int");
      assertThat(
              failure(
                  Picks.class,
                  ElicitOptions.create()
                      .choices("size", CITIES)
                      .choices("city", CITIES)
                      .choices("extras", CITIES)))
          .contains(Picks.class.getName() + ".size");
      assertThat(
              failure(
                  Picks.class,
                  ElicitOptions.create()
                      .choices("sizes", CITIES)
                      .choices("city", CITIES)
                      .choices("extras", CITIES)))
          .contains(Picks.class.getName() + ".sizes");
      assertThat(
              failure(
                  Picks.class,
                  ElicitOptions.create()
                      .choices("uri", CITIES)
                      .choices("city", CITIES)
                      .choices("extras", CITIES)))
          .contains(Picks.class.getName() + ".uri");
    }

    @Test
    void an_unknown_component_fails_naming_the_record_and_the_name() {
      assertThat(failure(Trip.class, trip().defaultValue("cuont", 3)))
          .contains(Trip.class.getName() + ".cuont")
          .contains("city");
      assertThat(failure(Trip.class, trip().choices("nope", CITIES)))
          .contains(Trip.class.getName() + ".nope");
    }

    @Test
    void a_list_of_strings_needs_choices() {
      assertThat(failure(Trip.class, ElicitOptions.create().choices("city", CITIES)))
          .contains(Trip.class.getName() + ".extras")
          .contains("only with choices");
      ElicitationShape trip = shape(Trip.class);

      assertThatThrownBy(() -> trip.requestedSchema())
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("extras");
    }

    @Test
    void choices_must_be_present_and_distinct() {
      assertThat(failure(Trip.class, trip().choices("city", List.of())))
          .contains(Trip.class.getName() + ".city")
          .contains("at least one");
      assertThat(
              failure(
                  Trip.class, trip().choices("city", List.of(Choice.of("a"), Choice.of("a", "b")))))
          .contains(Trip.class.getName() + ".city")
          .contains("distinct");
    }

    @Test
    void a_default_that_does_not_fit_fails_naming_the_component() {
      assertThat(failure(Trip.class, trip().defaultValue("count", "three")))
          .contains(Trip.class.getName() + ".count")
          .contains("default");
      assertThat(failure(Trip.class, trip().defaultValue("count", 1.5)))
          .contains(Trip.class.getName() + ".count");
      assertThat(failure(Trip.class, trip().defaultValue("count", Long.MAX_VALUE)))
          .contains(Trip.class.getName() + ".count");
      assertThat(failure(Trip.class, trip().defaultValue("city", 5)))
          .contains(Trip.class.getName() + ".city");
      assertThat(
              failure(
                  Picks.class,
                  ElicitOptions.create()
                      .choices("city", CITIES)
                      .choices("extras", CITIES)
                      .defaultValue("flag", "yes")))
          .contains(Picks.class.getName() + ".flag");
      assertThat(failure(Trip.class, trip().defaultValue("extras", "bag")))
          .contains(Trip.class.getName() + ".extras");
    }

    @Test
    void a_default_outside_the_choices_fails() {
      assertThat(failure(Trip.class, trip().defaultValue("city", "sfo")))
          .contains(Trip.class.getName() + ".city")
          .contains("not one of the choices");
      assertThat(failure(Trip.class, trip().defaultValue("extras", List.of("bag", "jet"))))
          .contains(Trip.class.getName() + ".extras")
          .contains("not one of the choices");
    }

    @Test
    void a_default_the_mapper_cannot_write_fails() {
      Object unwritable = new Unwritable();

      assertThat(failure(Trip.class, trip().defaultValue("count", unwritable)))
          .contains(Trip.class.getName() + ".count")
          .contains("binding mapper");
    }

    @Test
    void a_failed_form_is_not_kept_and_fails_again() {
      ElicitationShape shape = shape(Trip.class);
      ElicitOptions bad = trip().defaultValue("count", "three");

      assertThatThrownBy(() -> shape.requestedSchema(bad))
          .isExactlyInstanceOf(IllegalArgumentException.class);
      assertThatThrownBy(() -> shape.requestedSchema(bad))
          .isExactlyInstanceOf(IllegalArgumentException.class);
    }
  }

  @Nested
  class Bounds_and_sets {

    private final ElicitOptions tags =
        ElicitOptions.create()
            .choices("tags", List.of(Choice.of("a"), Choice.of("b")))
            .choices("list", List.of(Choice.of("a"), Choice.of("b")));

    @Test
    void a_default_violating_a_bound_fails_fast() {
      assertThat(failure(Limited.class, tags.defaultValue("code", "toolong")))
          .contains(Limited.class.getName() + ".code")
          .contains("constraints");
      assertThat(failure(Limited.class, tags.defaultValue("number", 1)))
          .contains(Limited.class.getName() + ".number");
    }

    @Test
    void a_default_within_its_bounds_is_sent() {
      ObjectNode schema =
          shape(Limited.class)
              .requestedSchema(tags.defaultValue("code", "abc").defaultValue("number", 2));

      assertThat(property(schema, "code").get("default").asString()).isEqualTo("abc");
    }

    @Test
    void duplicate_answers_for_a_set_are_rejected() {
      ElicitationShape shape = shape(Limited.class);
      String head = "{\"code\":\"a\",\"number\":2,";

      assertThat(rejection(shape, head + "\"tags\":[\"a\",\"a\"],\"list\":[]}", tags))
          .contains("/tags");
      assertThat(shape.read(json(head + "\"tags\":[\"a\",\"b\"],\"list\":[\"a\",\"a\"]}"), tags))
          .isEqualTo(new Limited("a", 2, Set.of("a", "b"), List.of("a", "a")));
    }

    @Test
    void the_form_sent_does_not_carry_unique_items() {
      assertThat(property(shape(Limited.class).requestedSchema(tags), "tags").has("uniqueItems"))
          .isFalse();
    }
  }

  @Nested
  class Per_call {

    @Test
    void the_existing_overloads_are_unchanged() {
      ElicitationShape shape = shape(Name.class);
      ObjectNode expected =
          (ObjectNode)
              json(
                  "{\"type\":\"object\",\"properties\":{\"name\":{\"type\":\"string\"}},"
                      + "\"required\":[\"name\"]}");

      assertThat(shape.requestedSchema()).isEqualTo(expected);
      assertThat(shape.requestedSchema(ElicitOptions.create())).isEqualTo(expected);
      assertThat(shape.identitySchema()).isEqualTo(expected);
      assertThat(shape.read(json("{\"name\":\"Ada\"}"))).isEqualTo(new Name("Ada"));
    }

    @Test
    void options_do_not_change_the_identity_of_the_type() {
      ElicitationShape shape = shape(Trip.class);
      ObjectNode before = shape.identitySchema();

      shape.requestedSchema(trip());
      shape.requestedSchema(trip().defaultValue("count", 4));

      assertThat(shape.identitySchema()).isEqualTo(before);
      assertThat(before.at("/properties/city")).isEqualTo(json("{\"type\":\"string\"}"));
    }

    @Test
    void changing_a_returned_schema_does_not_change_the_form() {
      ElicitationShape shape = shape(Trip.class);

      shape.requestedSchema(trip()).removeAll();

      assertThat(shape.requestedSchema(trip()).has("properties")).isTrue();
    }

    @Test
    void the_same_options_reuse_one_form_and_different_options_get_their_own() {
      ElicitationShape shape = shape(Trip.class);

      ObjectNode first = shape.requestedSchema(trip().defaultValue("count", 3));
      ObjectNode again = shape.requestedSchema(trip().defaultValue("count", 3));
      ObjectNode other = shape.requestedSchema(trip().defaultValue("count", 4));

      assertThat(again).isEqualTo(first);
      assertThat(property(other, "count").get("default").asInt()).isEqualTo(4);
      assertThat(property(first, "count").get("default").asInt()).isEqualTo(3);
    }

    @Test
    void many_distinct_options_stay_correct_while_the_cache_stays_bounded() {
      ElicitationShape shape = shape(Trip.class);

      for (int i = 0; i < 50; i++) {
        ObjectNode schema = shape.requestedSchema(trip().defaultValue("count", i));
        assertThat(property(schema, "count").get("default").asInt()).isEqualTo(i);
      }
      assertThat(
              property(shape.requestedSchema(trip().defaultValue("count", 0)), "count")
                  .get("default")
                  .asInt())
          .isZero();
    }

    @Test
    void each_round_is_held_to_its_own_choices() {
      ElicitationShape shape = shape(Trip.class);
      String answer = "{\"city\":\"cle\",\"count\":1,\"extras\":[]}";
      ElicitOptions elsewhere =
          ElicitOptions.create()
              .choices("city", List.of(Choice.of("nyc")))
              .choices("extras", CITIES);

      assertThat(shape.read(json(answer), trip())).isEqualTo(new Trip("cle", 1, List.of()));
      assertThat(rejection(shape, answer, elsewhere)).contains("city");
    }
  }

  record Name(String name) {}

  /** A value whose getter fails, so that no mapper can write it. */
  static final class Unwritable {
    public String getValue() {
      throw new IllegalStateException("cannot be written");
    }
  }
}
