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
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.elicit.ElicitForm;
import org.jwcarman.clew.model.SpecSchema;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Choices and defaults a form customizer merges into a form per call, and the answer held to them.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ElicitationOptionsTest {

  private static final JsonMapper BINDING = JsonMapper.builder().build();

  record City(String code, String name) {}

  private static final List<City> CITIES =
      List.of(new City("cle", "Cleveland"), new City("cin", "Cincinnati"));

  enum Size3 {
    SMALL,
    LARGE
  }

  enum Tier {
    @Schema(title = "Bronze tier")
    BRONZE,
    @Schema(title = "Gold tier")
    GOLD,
    PLATINUM
  }

  record Limited(
      @Size(max = 3) String code, @Min(2) int number, Set<String> tags, List<String> list) {}

  record Trip(String city, int count, List<String> extras) {}

  record Tiered(Tier tier, Set<Tier> perks) {}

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

  private static ElicitationOptions options(Consumer<ElicitForm> form) {
    return ElicitationOptions.of(form);
  }

  private static ElicitForm cities(ElicitForm form, String component) {
    return form.choose(component, CITIES, City::code, City::name);
  }

  /** The choices of {@link Trip}: cities, and bag or meal as extras. */
  private static ElicitForm trip(ElicitForm form) {
    return cities(form, "city")
        .choose("extras", List.of("bag", "meal"), extra -> extra, String::toUpperCase);
  }

  /** The choices {@link Picks} needs: cities for its city and its extras. */
  private static ElicitForm picks(ElicitForm form) {
    return cities(cities(form, "city"), "extras");
  }

  private static String rejection(
      ElicitationShape shape, String content, Consumer<ElicitForm> form) {
    JsonNode answer = json(content);
    ElicitationOptions options = options(form);
    return assertThatThrownBy(() -> shape.read(answer, options))
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .actual()
        .getMessage();
  }

  private static String failure(Class<?> type, Consumer<ElicitForm> form) {
    ElicitationShape shape = shape(type);
    ElicitationOptions options = options(form);
    return assertThatThrownBy(() -> shape.requestedSchema(options))
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .actual()
        .getMessage();
  }

  private static boolean validElicitRequest(ObjectNode requestedSchema) {
    ObjectNode params = BINDING.createObjectNode();
    params.put("mode", "form");
    params.put("message", "Please answer");
    params.set("requestedSchema", requestedSchema);
    return SpecSchema.definition("ElicitRequestFormParams")
        .validate(params.toString(), InputFormat.JSON)
        .isEmpty();
  }

  @Nested
  class Choices {

    @Test
    void choose_builds_titled_choices_from_domain_objects() {
      ObjectNode schema = shape(Trip.class).requestedSchema(options(ElicitationOptionsTest::trip));

      assertThat(property(schema, "city"))
          .isEqualTo(
              json(
                  "{\"type\":\"string\",\"oneOf\":[{\"const\":\"cle\",\"title\":\"Cleveland\"},"
                      + "{\"const\":\"cin\",\"title\":\"Cincinnati\"}]}"));
    }

    @Test
    void choose_without_a_title_function_titles_by_value() {
      ObjectNode schema =
          shape(Trip.class)
              .requestedSchema(
                  options(form ->
                      trip(form).choose("city", List.of("Columbus", "Dayton"), city -> city)));

      assertThat(property(schema, "city"))
          .isEqualTo(
              json(
                  "{\"type\":\"string\",\"oneOf\":[{\"const\":\"Columbus\",\"title\":\"Columbus\"},"
                      + "{\"const\":\"Dayton\",\"title\":\"Dayton\"}]}"));
    }

    @Test
    void choose_on_a_list_component_is_a_multi_select() {
      ObjectNode schema = shape(Trip.class).requestedSchema(options(ElicitationOptionsTest::trip));

      assertThat(property(schema, "extras"))
          .isEqualTo(
              json(
                  "{\"type\":\"array\",\"items\":{\"anyOf\":[{\"const\":\"bag\",\"title\":\"BAG\"},"
                      + "{\"const\":\"meal\",\"title\":\"MEAL\"}]}}"));
    }

    @Test
    void a_multi_select_works_inside_an_optional_and_as_a_set() {
      ObjectNode schema =
          shape(Picks.class).requestedSchema(options(ElicitationOptionsTest::picks));

      assertThat(property(schema, "extras").get("items").has("anyOf")).isTrue();
      assertThat(schema.get("required").toString()).doesNotContain("extras");
    }

    @Test
    void choose_on_an_enum_component_offers_a_subset_of_its_constants() {
      ObjectNode schema =
          shape(Tiered.class)
              .requestedSchema(
                  options(form ->
                      form.choose("tier", List.of(Tier.GOLD), Function.identity(), t -> "Gold!")
                          .choose("perks", List.of(Tier.BRONZE, Tier.GOLD), Function.identity())));

      assertThat(property(schema, "tier"))
          .isEqualTo(
              json("{\"type\":\"string\",\"oneOf\":[{\"const\":\"GOLD\",\"title\":\"Gold!\"}]}"));
      assertThat(property(schema, "perks").at("/items/anyOf"))
          .isEqualTo(
              json(
                  "[{\"const\":\"BRONZE\",\"title\":\"BRONZE\"},"
                      + "{\"const\":\"GOLD\",\"title\":\"GOLD\"}]"));
      assertThat(
              rejection(
                  shape(Tiered.class),
                  "{\"tier\":\"BRONZE\",\"perks\":[]}",
                  form -> form.choose("tier", List.of(Tier.GOLD), Function.identity())))
          .contains("tier");
    }

    @Test
    void an_enum_component_takes_its_titles_from_schema_on_the_constants() {
      ObjectNode schema = shape(Tiered.class).requestedSchema();

      String titled =
          "[{\"const\":\"BRONZE\",\"title\":\"Bronze tier\"},"
              + "{\"const\":\"GOLD\",\"title\":\"Gold tier\"},"
              + "{\"const\":\"PLATINUM\",\"title\":\"PLATINUM\"}]";
      assertThat(property(schema, "tier"))
          .isEqualTo(json("{\"type\":\"string\",\"oneOf\":" + titled + "}"));
      assertThat(property(schema, "perks"))
          .isEqualTo(json("{\"type\":\"array\",\"items\":{\"anyOf\":" + titled + "}}"));
      assertThat(validElicitRequest(schema)).isTrue();
    }

    @Test
    void the_form_with_choices_is_a_valid_elicit_request_schema() {
      assertThat(
              validElicitRequest(
                  shape(Trip.class).requestedSchema(options(ElicitationOptionsTest::trip))))
          .isTrue();
    }

    @Test
    void answers_outside_the_choices_are_rejected() {
      ElicitationShape shape = shape(Trip.class);
      Consumer<ElicitForm> trip = ElicitationOptionsTest::trip;

      assertThat(
              rejection(shape, "{\"city\":\"Cleveland\",\"count\":1,\"extras\":[\"bag\"]}", trip))
          .startsWith("The elicited content does not match the requested schema: ")
          .doesNotContain("Cleveland");
      assertThat(rejection(shape, "{\"city\":\"cle\",\"count\":1,\"extras\":[\"jet\"]}", trip))
          .startsWith("The elicited content does not match the requested schema: ");
      assertThat(rejection(shape, "{\"city\":\"cle\",\"count\":1,\"extras\":\"bag\"}", trip))
          .startsWith("The elicited content does not match the requested schema: ");
      assertThat(rejection(shape, "{\"city\":\"cle\",\"count\":1,\"extras\":[1]}", trip))
          .startsWith("The elicited content does not match the requested schema: ");
    }

    @Test
    void answers_inside_the_choices_are_read_into_the_record() {
      Object read =
          shape(Trip.class)
              .read(
                  json("{\"city\":\"cin\",\"count\":2,\"extras\":[\"bag\",\"meal\"]}"),
                  options(ElicitationOptionsTest::trip));

      assertThat(read).isEqualTo(new Trip("cin", 2, List.of("bag", "meal")));
    }

    @Test
    void choices_are_enforced_even_where_the_full_schema_accepts_the_answer() {
      // Any string satisfies the type's own schema, so only the choices can reject this.
      ElicitationShape shape = shape(Trip.class);

      assertThat(
              shape.read(
                  json("{\"city\":\"zzz\",\"count\":1,\"extras\":[]}"),
                  options(form -> trip(form).choose("city", List.of("zzz"), city -> city))))
          .isEqualTo(new Trip("zzz", 1, List.of()));
      assertThat(
              rejection(
                  shape,
                  "{\"city\":\"zzz\",\"count\":1,\"extras\":[]}",
                  ElicitationOptionsTest::trip))
          .contains("city");
    }

    @Test
    void the_form_keywords_that_fix_the_values_are_dropped_with_choices() {
      ObjectNode schema =
          shape(Picks.class)
              .requestedSchema(
                  options(form -> picks(form).choose("code", List.of("abc"), code -> code)));

      assertThat(property(schema, "code").has("maxLength")).isFalse();
    }

    @Test
    void the_bound_the_form_dropped_is_still_enforced_by_the_full_schema() {
      ElicitationShape shape = shape(Picks.class);

      assertThat(
              rejection(
                  shape,
                  "{" + PICKS_OK.replace("\"abc\"", "\"toolong\"") + "}",
                  form -> picks(form).choose("code", List.of("toolong"), code -> code)))
          .contains("code");
    }

    @Test
    void a_static_default_outside_the_choices_is_dropped_and_one_inside_is_kept() {
      ObjectNode schema =
          shape(Picks.class)
              .requestedSchema(options(form -> cities(cities(picks(form), "other"), "sticky")));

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
                  options(form ->
                      picks(form)
                          .defaultValue("city", "cin")
                          .defaultValue("extras", Set.of("cle"))
                          .defaultValue("code", "ab")
                          .defaultValue("size", Size3.LARGE)
                          .defaultValue("sizes", List.of(Size3.SMALL))
                          .defaultValue("flag", true)
                          .defaultValue("ratio", 2)
                          .defaultValue("day", LocalDate.of(2026, 12, 18))
                          .defaultValue("uri", URI.create("https://e.com"))
                          .defaultValue("number", 3)));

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
    void default_value_overrides_the_static_schema_default() {
      ObjectNode plain = shape(Picks.class).requestedSchema(options(ElicitationOptionsTest::picks));
      ObjectNode overridden =
          shape(Picks.class)
              .requestedSchema(
                  options(
                      form -> picks(form).defaultValue("other", "mine").defaultValue("number", 9)));

      assertThat(property(plain, "other").get("default").asString()).isEqualTo("zzz");
      assertThat(property(plain, "number").get("default").asInt()).isEqualTo(7);
      assertThat(property(overridden, "other").get("default").asString()).isEqualTo("mine");
      assertThat(property(overridden, "number").get("default").asInt()).isEqualTo(9);
    }

    @Test
    void the_form_with_defaults_is_a_valid_elicit_request_schema() {
      ObjectNode schema =
          shape(Trip.class)
              .requestedSchema(
                  options(form ->
                      trip(form).defaultValue("count", 3).defaultValue("extras", List.of("bag"))));

      assertThat(validElicitRequest(schema)).isTrue();
    }
  }

  @Nested
  class Fail_fast {

    @Test
    void choices_on_a_component_that_cannot_take_them_fail_fast() {
      assertThat(
              failure(Trip.class, form -> trip(form).choose("count", List.of("1"), count -> count)))
          .contains(Trip.class.getName() + ".count")
          .contains("a String, an enum, or a List or Set of String or of an enum")
          .contains("int");
      assertThat(failure(Picks.class, form -> cities(picks(form), "uri")))
          .contains(Picks.class.getName() + ".uri");
      assertThat(failure(Picks.class, form -> cities(picks(form), "flag")))
          .contains(Picks.class.getName() + ".flag");
    }

    @Test
    void choices_on_an_enum_must_be_its_values() {
      assertThat(failure(Picks.class, form -> cities(picks(form), "size")))
          .contains(Picks.class.getName() + ".size")
          .contains("not one of the enum's values");
      assertThat(failure(Picks.class, form -> cities(picks(form), "sizes")))
          .contains(Picks.class.getName() + ".sizes");
    }

    @Test
    void a_choice_must_be_written_as_a_string() {
      assertThat(failure(Trip.class, form -> trip(form).choose("city", List.of(1, 2), n -> n)))
          .contains(Trip.class.getName() + ".city")
          .contains("written as a string");
    }

    @Test
    void choose_on_an_unknown_component_fails_naming_record_and_component() {
      assertThat(failure(Trip.class, form -> cities(trip(form), "nope")))
          .contains(Trip.class.getName() + ".nope")
          .contains("city");
      assertThat(failure(Trip.class, form -> trip(form).defaultValue("cuont", 3)))
          .contains(Trip.class.getName() + ".cuont");
    }

    @Test
    void a_list_of_strings_needs_choices() {
      assertThat(failure(Trip.class, form -> cities(form, "city")))
          .contains(Trip.class.getName() + ".extras")
          .contains("only with choices");
      ElicitationShape trip = shape(Trip.class);

      assertThatThrownBy(trip::requestedSchema)
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("extras");
    }

    @Test
    void choices_must_be_present_and_distinct() {
      assertThat(failure(Trip.class, form -> trip(form).choose("city", List.of(), city -> city)))
          .contains(Trip.class.getName() + ".city")
          .contains("at least one");
      assertThat(failure(Trip.class, form -> trip(form).choose("city", List.of("a", "a"), c -> c)))
          .contains(Trip.class.getName() + ".city")
          .contains("distinct");
    }

    @Test
    void a_default_that_does_not_fit_fails_naming_the_component() {
      assertThat(failure(Trip.class, form -> trip(form).defaultValue("count", "three")))
          .contains(Trip.class.getName() + ".count")
          .contains("default");
      assertThat(failure(Trip.class, form -> trip(form).defaultValue("count", 1.5)))
          .contains(Trip.class.getName() + ".count");
      assertThat(failure(Trip.class, form -> trip(form).defaultValue("count", Long.MAX_VALUE)))
          .contains(Trip.class.getName() + ".count");
      assertThat(failure(Trip.class, form -> trip(form).defaultValue("city", 5)))
          .contains(Trip.class.getName() + ".city");
      assertThat(failure(Picks.class, form -> picks(form).defaultValue("flag", "yes")))
          .contains(Picks.class.getName() + ".flag");
      assertThat(failure(Trip.class, form -> trip(form).defaultValue("extras", "bag")))
          .contains(Trip.class.getName() + ".extras");
    }

    @Test
    void a_default_outside_the_choices_fails() {
      assertThat(failure(Trip.class, form -> trip(form).defaultValue("city", "sfo")))
          .contains(Trip.class.getName() + ".city")
          .contains("not one of the choices");
      assertThat(
              failure(Trip.class, form -> trip(form).defaultValue("extras", List.of("bag", "jet"))))
          .contains(Trip.class.getName() + ".extras")
          .contains("not one of the choices");
    }

    @Test
    void a_default_the_mapper_cannot_write_fails() {
      Object unwritable = new Unwritable();

      assertThat(failure(Trip.class, form -> trip(form).defaultValue("count", unwritable)))
          .contains(Trip.class.getName() + ".count")
          .contains("binding mapper");
    }
  }

  @Nested
  class Bounds {

    private static ElicitForm tags(ElicitForm form) {
      return form.choose("tags", List.of("a", "b"), tag -> tag)
          .choose("list", List.of("a", "b"), tag -> tag);
    }

    @Test
    void a_default_violating_a_bound_fails_fast() {
      assertThat(failure(Limited.class, form -> tags(form).defaultValue("code", "toolong")))
          .contains(Limited.class.getName() + ".code")
          .contains("constraints");
      assertThat(failure(Limited.class, form -> tags(form).defaultValue("number", 1)))
          .contains(Limited.class.getName() + ".number");
    }

    @Test
    void a_default_within_its_bounds_is_sent() {
      ObjectNode schema =
          shape(Limited.class)
              .requestedSchema(
                  options(
                      form -> tags(form).defaultValue("code", "abc").defaultValue("number", 2)));

      assertThat(property(schema, "code").get("default").asString()).isEqualTo("abc");
    }
  }

  @Nested
  class The_customizer {

    @Test
    void a_later_call_for_the_same_component_replaces_the_earlier_one() {
      ElicitationOptions options =
          options(form ->
              form.choose("city", List.of("a"), c -> c)
                  .choose("city", List.of("b"), c -> c)
                  .defaultValue("count", 1)
                  .defaultValue("count", 2));

      assertThat(options.choices().get("city"))
          .containsExactly(new ElicitationOptions.Choice("b", null));
      assertThat(options.defaults()).containsEntry("count", 2);
    }

    @Test
    void the_items_are_read_when_chosen() {
      List<String> items = new ArrayList<>(List.of("a"));
      ElicitationOptions options = options(form -> form.choose("city", items, c -> c));
      items.add("b");

      assertThat(options.choices().get("city")).hasSize(1);
    }

    @Test
    void nothing_may_be_null() {
      ElicitationOptions options = ElicitationOptions.none();
      List<String> items = List.of("a");
      Function<String, Object> identity = c -> c;
      Function<String, Object> none = c -> null;
      Function<String, String> untitled = c -> null;

      assertThatThrownBy(() -> options.choose(null, items, identity))
          .isInstanceOf(NullPointerException.class);
      assertThatThrownBy(() -> options.choose("city", null, identity))
          .isInstanceOf(NullPointerException.class);
      assertThatThrownBy(() -> options.choose("city", items, null))
          .isInstanceOf(NullPointerException.class);
      assertThatThrownBy(() -> options.choose("city", items, identity, null))
          .isInstanceOf(NullPointerException.class);
      assertThatThrownBy(() -> options.choose("city", items, none))
          .isInstanceOf(NullPointerException.class);
      assertThatThrownBy(() -> options.choose("city", items, identity, untitled))
          .isInstanceOf(NullPointerException.class);
      assertThatThrownBy(() -> options.defaultValue(null, 1))
          .isInstanceOf(NullPointerException.class);
      assertThatThrownBy(() -> options.defaultValue("count", null))
          .isInstanceOf(NullPointerException.class);
    }
  }

  @Nested
  class Per_call {

    @Test
    void no_options_give_the_type_s_own_form() {
      ElicitationShape shape = shape(Name.class);
      ObjectNode expected =
          (ObjectNode)
              json(
                  "{\"type\":\"object\",\"properties\":{\"name\":{\"type\":\"string\"}},"
                      + "\"required\":[\"name\"]}");

      assertThat(shape.requestedSchema()).isEqualTo(expected);
      assertThat(shape.requestedSchema(ElicitationOptions.none())).isEqualTo(expected);
      assertThat(shape.identitySchema()).isEqualTo(expected);
      assertThat(shape.read(json("{\"name\":\"Ada\"}"))).isEqualTo(new Name("Ada"));
    }

    @Test
    void options_do_not_change_the_identity_of_the_type() {
      ElicitationShape shape = shape(Trip.class);
      ObjectNode before = shape.identitySchema();

      shape.requestedSchema(options(ElicitationOptionsTest::trip));
      shape.requestedSchema(options(form -> trip(form).defaultValue("count", 4)));

      assertThat(shape.identitySchema()).isEqualTo(before);
      assertThat(before.at("/properties/city")).isEqualTo(json("{\"type\":\"string\"}"));
    }

    @Test
    void changing_a_returned_schema_does_not_change_the_form() {
      ElicitationShape shape = shape(Name.class);

      shape.requestedSchema().removeAll();

      assertThat(shape.requestedSchema().has("properties")).isTrue();
    }

    @Test
    void each_call_is_held_to_its_own_choices() {
      ElicitationShape shape = shape(Trip.class);
      String answer = "{\"city\":\"cle\",\"count\":1,\"extras\":[]}";

      assertThat(shape.read(json(answer), options(ElicitationOptionsTest::trip)))
          .isEqualTo(new Trip("cle", 1, List.of()));
      assertThat(
              rejection(
                  shape, answer, form -> trip(form).choose("city", List.of("nyc"), city -> city)))
          .contains("city");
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
