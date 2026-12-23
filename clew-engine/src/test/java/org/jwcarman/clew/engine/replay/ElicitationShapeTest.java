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
import static org.assertj.core.api.Assertions.catchThrowable;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonIncludeProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonValue;
import com.networknt.schema.InputFormat;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.elicit.ElicitForm;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException.InvalidParams;
import org.jwcarman.clew.engine.replay.elsewhere.Elsewhere;
import org.jwcarman.clew.model.SpecSchema;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ElicitationShapeTest {

  private static final JsonMapper BINDING = JsonMapper.builder().build();

  /** The constants of {@link Color} as titled choices: valued as written, titled by name. */
  private static final String COLORS =
      "[{\"const\":\"red\",\"title\":\"RED\"},{\"const\":\"green\",\"title\":\"GREEN\"}]";

  private static final String COLOR = "{\"type\":\"string\",\"oneOf\":" + COLORS + "}";

  record Name(String name) {}

  record Confirm(boolean ok) {}

  record Contact(String email, Optional<String> phone) {}

  enum Color {
    RED,
    GREEN;

    @JsonValue
    String wire() {
      return name().toLowerCase();
    }
  }

  enum Level {
    LOW,
    HIGH;

    @JsonValue
    int wire() {
      return ordinal();
    }
  }

  record Paint(Color color) {}

  record Palette(Set<Color> colors, List<Color> ordered) {}

  record Address(String street) {}

  record Person(String name, Address address) {}

  record Tags(List<String> tags) {}

  record Leveled(Level level) {}

  record Box<T>(T value) {}

  record DoubleOptional(Optional<Optional<String>> value) {}

  record Integers(
      int i,
      Integer boxedI,
      long l,
      Long boxedL,
      short s,
      Short boxedS,
      byte b,
      Byte boxedB,
      BigInteger big) {}

  record Numbers(double d, Double boxedD, float f, Float boxedF, BigDecimal decimal) {}

  record OneInt(int value) {}

  record OneLong(long value) {}

  record OneShort(short value) {}

  record OneByte(byte value) {}

  record OneFloat(float value) {}

  record OneDouble(double value) {}

  record OneBig(BigInteger value) {}

  record Choices(Optional<Color> color, Optional<Set<Color>> extras, Optional<Integer> count) {}

  record NonBlank(String value) {
    NonBlank {
      if (value.isBlank()) {
        throw new IllegalArgumentException("blank");
      }
    }
  }

  private record Hidden(String value) {}

  record Profile(String firstName, int shoeSize) {}

  record Renamed(@JsonProperty("user_name") String name) {}

  record Masked(String name, @JsonIgnore Optional<String> secret) {}

  record Leaky(String name, @JsonIgnore String secret) {}

  record Converted(String name, int age) {
    @JsonCreator
    Converted(@JsonProperty("full") String full) {
      this(full, 0);
    }
  }

  /** Every component optional, yet built through another creator. */
  record ConvertedOptional(Optional<String> name) {
    @JsonCreator
    ConvertedOptional(@JsonProperty("full") String full) {
      this(Optional.ofNullable(full));
    }
  }

  enum Twin {
    ONE,
    TWO;

    @JsonValue
    String wire() {
      return "same";
    }
  }

  record Twins(Twin twin) {}

  enum Nothing {}

  record Empty(Nothing nothing) {}

  /** A creator parameter with a component's name but another type. */
  record Retyped(String value) {
    @JsonCreator
    Retyped(@JsonProperty("value") int value) {
      this(String.valueOf(value));
    }
  }

  record SnakeLeaky(String userName, @JsonIgnore String secretCode) {}

  record SnakeMasked(String userName, @JsonIgnore Optional<String> secretCode) {}

  record RenamedLeaky(String name, @JsonProperty("hidden") @JsonIgnore String secret) {}

  record Mapped(Map<Color, String> labels) {}

  record Collected(Collection<Color> colors) {}

  record Bounded(List<? extends Color> colors) {}

  /** An enum whose written values fail to read back with an exception, not a wrong constant. */
  enum Unreadable {
    ONLY;

    @JsonCreator
    static Unreadable from(String value) {
      throw new IllegalArgumentException("never " + value.length());
    }
  }

  record UsesUnreadable(Unreadable value) {}

  /** An enum the binding mapper reads back as the other constant. */
  enum Swapped {
    LEFT,
    RIGHT;

    @JsonCreator
    static Swapped from(String value) {
      return "LEFT".equals(value) ? RIGHT : LEFT;
    }
  }

  record UsesSwapped(Swapped value) {}

  /** A String deserializer that upper-cases, visible in what binding produces. */
  static final class Shouting extends ValueDeserializer<String> {
    @Override
    public String deserialize(JsonParser parser, DeserializationContext context) {
      return parser.getString().toUpperCase();
    }
  }

  private static ElicitationShape shape(Class<?> type) {
    return ElicitationShape.of(type, BINDING);
  }

  private static JsonNode json(String text) {
    return BINDING.readTree(text);
  }

  @Nested
  class Schema {

    @Test
    void record_with_one_string_gives_the_scenario_schema() {
      assertThat(shape(Name.class).requestedSchema())
          .isEqualTo(
              json(
                  "{\"type\":\"object\",\"properties\":{\"name\":{\"type\":\"string\"}},"
                      + "\"required\":[\"name\"]}"));
    }

    @Test
    void boolean_component() {
      assertThat(shape(Confirm.class).requestedSchema())
          .isEqualTo(
              json(
                  "{\"type\":\"object\",\"properties\":{\"ok\":{\"type\":\"boolean\"}},"
                      + "\"required\":[\"ok\"]}"));
    }

    @Test
    void optional_component_is_not_required() {
      assertThat(shape(Contact.class).requestedSchema())
          .isEqualTo(
              json(
                  "{\"type\":\"object\",\"properties\":{\"email\":{\"type\":\"string\"},"
                      + "\"phone\":{\"type\":\"string\"}},\"required\":[\"email\"]}"));
    }

    @Test
    void required_is_omitted_when_every_component_is_optional() {
      assertThat(shape(Choices.class).requestedSchema().has("required")).isFalse();
    }

    @Test
    void integer_and_number_components() {
      ObjectNode integers = shape(Integers.class).requestedSchema();
      ObjectNode numbers = shape(Numbers.class).requestedSchema();

      assertThat(integers.get("properties").properties())
          .hasSize(9)
          .allSatisfy(e -> assertThat(e.getValue()).isEqualTo(json("{\"type\":\"integer\"}")));
      assertThat(integers.get("required"))
          .isEqualTo(
              json(
                  "[\"i\",\"boxedI\",\"l\",\"boxedL\",\"s\",\"boxedS\",\"b\",\"boxedB\",\"big\"]"));
      assertThat(numbers.get("properties").properties())
          .hasSize(5)
          .allSatisfy(e -> assertThat(e.getValue()).isEqualTo(json("{\"type\":\"number\"}")));
      assertThat(numbers.get("required"))
          .isEqualTo(json("[\"d\",\"boxedD\",\"f\",\"boxedF\",\"decimal\"]"));
    }

    @Test
    void enum_values_come_from_the_binding_mapper() {
      assertThat(shape(Paint.class).requestedSchema().get("properties").get("color"))
          .isEqualTo(json(COLOR));
    }

    @Test
    void enum_set_is_a_multi_select_array() {
      JsonNode properties = shape(Palette.class).requestedSchema().get("properties");
      JsonNode multi = json("{\"type\":\"array\",\"items\":{\"anyOf\":" + COLORS + "}}");

      assertThat(properties.get("colors")).isEqualTo(multi);
      assertThat(properties.get("ordered")).isEqualTo(multi);
    }

    @Test
    void optional_of_each_kind_keeps_its_schema() {
      JsonNode properties = shape(Choices.class).requestedSchema().get("properties");

      assertThat(properties.get("color")).isEqualTo(json(COLOR));
      assertThat(properties.get("extras").get("type").stringValue()).isEqualTo("array");
      assertThat(properties.get("count")).isEqualTo(json("{\"type\":\"integer\"}"));
    }

    @Test
    void the_schema_has_only_type_properties_and_required() {
      assertThat(shape(Contact.class).requestedSchema().propertyNames())
          .containsExactly("type", "properties", "required");
    }

    @Test
    void changing_a_returned_schema_does_not_change_the_shape() {
      ElicitationShape shape = shape(Name.class);
      shape.requestedSchema().put("type", "array");

      assertThat(shape.requestedSchema().get("type").stringValue()).isEqualTo("object");
    }

    @Test
    void schema_validates_against_the_spec() {
      List<Class<?>> types =
          List.of(
              Name.class,
              Confirm.class,
              Contact.class,
              Paint.class,
              Palette.class,
              Integers.class,
              Numbers.class,
              Choices.class);

      assertThat(types)
          .isNotEmpty()
          .allSatisfy(type -> {
            ObjectNode params = BINDING.createObjectNode();
            params.put("mode", "form");
            params.put("message", "Please answer");
            params.set("requestedSchema", shape(type).requestedSchema());
            assertThat(
                    SpecSchema.definition("ElicitRequestFormParams")
                        .validate(params.toString(), InputFormat.JSON))
                .isEmpty();
          });
    }
  }

  @Nested
  class Rejected_types {

    @Test
    void nested_record_is_rejected_naming_the_component() {
      assertThatThrownBy(() -> shape(Person.class))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining(Person.class.getName() + " cannot be elicited: address is ")
          .hasMessageContaining(Address.class.getName());
    }

    @Test
    void list_of_string_is_rejected_without_choices() {
      ElicitationShape tags = shape(Tags.class);

      assertThatThrownBy(tags::requestedSchema)
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining(Tags.class.getName() + ".tags: a java.util.List<java.lang.String>")
          .hasMessageContaining("only with choices");
    }

    @Test
    void non_record_is_rejected() {
      assertThatThrownBy(() -> shape(String.class))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageStartingWith("java.lang.String cannot be elicited: it is not a record");
    }

    @Test
    void enum_written_as_numbers_is_rejected() {
      assertThatThrownBy(() -> shape(Leveled.class))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("cannot be elicited: level is ")
          .hasMessageContaining("strings");
    }

    @Test
    void type_variable_component_is_rejected() {
      assertThatThrownBy(() -> shape(Box.class))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("cannot be elicited: value is T");
    }

    @Test
    void optional_of_optional_is_rejected() {
      assertThatThrownBy(() -> shape(DoubleOptional.class))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining(
              "cannot be elicited: value is java.util.Optional<java.util.Optional<java.lang.String>>");
    }

    @Test
    void ignored_component_that_is_not_optional_is_rejected() {
      assertThatThrownBy(() -> shape(Leaky.class))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining(Leaky.class.getName() + " cannot be elicited: secret is ")
          .hasMessageContaining("ignored by the binding mapper");
    }

    @Test
    void record_built_through_another_creator_is_rejected() {
      assertThatThrownBy(() -> shape(Converted.class))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining(Converted.class.getName() + " cannot be elicited: ")
          .hasMessageContaining("canonical constructor");
    }

    @Test
    void record_of_optionals_built_through_another_creator_is_rejected() {
      assertThatThrownBy(() -> shape(ConvertedOptional.class))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining(ConvertedOptional.class.getName() + " cannot be elicited: ")
          .hasMessageContaining("canonical constructor");
    }

    @Test
    void enum_whose_values_do_not_read_back_is_rejected() {
      assertThatThrownBy(() -> shape(Twins.class))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining(Twins.class.getName() + " cannot be elicited: twin is ")
          .hasMessageContaining("read back");
    }

    @Test
    void record_whose_creator_retypes_a_component_is_rejected() {
      assertThatThrownBy(() -> shape(Retyped.class))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining(Retyped.class.getName() + " cannot be elicited: ")
          .hasMessageContaining("does not build it from value through its canonical constructor");
    }

    @Test
    void ignored_component_renamed_by_the_naming_strategy_is_rejected() {
      JsonMapper snake =
          JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build();

      assertThatThrownBy(() -> ElicitationShape.of(SnakeLeaky.class, snake))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("cannot be elicited: secretCode is ")
          .hasMessageContaining("ignored by the binding mapper");
    }

    @Test
    void ignored_component_with_an_explicit_name_is_rejected() {
      assertThatThrownBy(() -> shape(RenamedLeaky.class))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("cannot be elicited: secret is ")
          .hasMessageContaining("ignored by the binding mapper");
    }

    @Test
    void map_keyed_by_an_enum_is_rejected() {
      assertThatThrownBy(() -> shape(Mapped.class))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("cannot be elicited: labels is java.util.Map<");
    }

    @Test
    void collection_of_an_enum_is_rejected() {
      assertThatThrownBy(() -> shape(Collected.class))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("cannot be elicited: colors is java.util.Collection<");
    }

    @Test
    void list_of_a_wildcard_enum_is_rejected() {
      assertThatThrownBy(() -> shape(Bounded.class))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("cannot be elicited: colors is java.util.List<? extends ");
    }

    @Test
    void enum_whose_values_fail_to_read_back_is_rejected() {
      assertThatThrownBy(() -> shape(UsesUnreadable.class))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("cannot be elicited: value is ")
          .hasMessageContaining("does not read back each constant it writes")
          .hasCauseInstanceOf(JacksonException.class);
    }

    @Test
    void enum_whose_values_read_back_as_other_constants_is_rejected() {
      assertThatThrownBy(() -> shape(UsesSwapped.class))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("cannot be elicited: value is ")
          .hasMessageContaining("does not read back each constant it writes")
          .hasNoCause();
    }

    @Test
    void enum_with_no_constants_is_rejected() {
      assertThatThrownBy(() -> shape(Empty.class))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining(Empty.class.getName() + " cannot be elicited: nothing is ")
          .hasMessageContaining("no constants");
    }

    @Test
    void null_type_is_rejected() {
      assertThatThrownBy(() -> ElicitationShape.of(null, BINDING))
          .isExactlyInstanceOf(NullPointerException.class);
    }
  }

  @Nested
  class Reading {

    @Test
    void read_binds_content() {
      assertThat(shape(Name.class).read(json("{\"name\":\"Ada\"}"))).isEqualTo(new Name("Ada"));
    }

    @Test
    void unknown_properties_are_ignored() {
      assertThat(shape(Name.class).read(json("{\"name\":\"Ada\",\"extra\":1}")))
          .isEqualTo(new Name("Ada"));
    }

    @Test
    void read_binds_every_kind() {
      assertThat(
              shape(Integers.class)
                  .read(
                      json(
                          "{\"i\":1,\"boxedI\":2,\"l\":3,\"boxedL\":4,\"s\":5,\"boxedS\":6,"
                              + "\"b\":7,\"boxedB\":8,\"big\":123456789012345678901234567890}")))
          .isEqualTo(
              new Integers(
                  1,
                  2,
                  3L,
                  4L,
                  (short) 5,
                  (short) 6,
                  (byte) 7,
                  (byte) 8,
                  new BigInteger("123456789012345678901234567890")));
      assertThat(
              shape(Numbers.class)
                  .read(json("{\"d\":1.5,\"boxedD\":2,\"f\":3.5,\"boxedF\":4,\"decimal\":0.1}")))
          .isEqualTo(new Numbers(1.5, 2.0, 3.5f, 4.0f, new BigDecimal("0.1")));
      assertThat(shape(Confirm.class).read(json("{\"ok\":true}"))).isEqualTo(new Confirm(true));
      assertThat(shape(Paint.class).read(json("{\"color\":\"green\"}")))
          .isEqualTo(new Paint(Color.GREEN));
      assertThat(
              shape(Palette.class)
                  .read(json("{\"colors\":[\"red\"],\"ordered\":[\"green\",\"red\"]}")))
          .isEqualTo(new Palette(Set.of(Color.RED), List.of(Color.GREEN, Color.RED)));
    }

    @Test
    void absent_optionals_are_empty_and_present_ones_are_bound() {
      assertThat(shape(Choices.class).read(json("{}")))
          .isEqualTo(new Choices(Optional.empty(), Optional.empty(), Optional.empty()));
      assertThat(
              shape(Choices.class)
                  .read(json("{\"color\":\"red\",\"extras\":[\"green\"],\"count\":3}")))
          .isEqualTo(
              new Choices(
                  Optional.of(Color.RED), Optional.of(Set.of(Color.GREEN)), Optional.of(3)));
    }

    @Test
    void read_rejects_missing_required() {
      ElicitationShape shape = shape(Contact.class);
      JsonNode content = json("{\"phone\":\"555\"}");

      assertThatThrownBy(() -> shape.read(content))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageStartingWith(
              "The elicited content does not match the requested schema: /email: required property");
    }

    @Test
    void read_rejects_wrong_json_type() {
      ElicitationShape shape = shape(Name.class);
      JsonNode content = json("{\"name\": 12345}");

      assertThatThrownBy(() -> shape.read(content))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageStartingWith(
              "The elicited content does not match the requested schema: /name: ");
    }

    @Test
    void read_rejects_content_that_is_not_an_object() {
      ElicitationShape shape = shape(Name.class);
      JsonNode content = json("[\"Ada\"]");

      assertThatThrownBy(() -> shape.read(content))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage("The elicited content must be an object");
    }

    @Test
    void read_rejects_null_content() {
      ElicitationShape shape = shape(Name.class);

      assertThatThrownBy(() -> shape.read(null))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage("The elicited content must be an object");
    }

    @Test
    void a_record_that_rejects_the_values_is_an_illegal_argument() {
      ElicitationShape shape = shape(NonBlank.class);
      JsonNode content = json("{\"value\":\"  \"}");

      assertThatThrownBy(() -> shape.read(content))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage(NonBlank.class.getName() + " cannot be read from the elicited content")
          .hasRootCauseMessage("blank");
    }
  }

  @Nested
  class Application_mapper {

    @Test
    void private_record_binds() {
      assertThat(shape(Hidden.class).read(json("{\"value\":\"x\"}"))).isEqualTo(new Hidden("x"));
    }

    @Test
    void package_private_record_in_another_package_binds() {
      Object read = shape(Elsewhere.type()).read(json("{\"value\":\"x\",\"count\":2}"));

      assertThat(read).isEqualTo(Elsewhere.of("x", 2));
    }

    @Test
    void local_record_binds() {
      record Local(String value) {}

      assertThat(shape(Local.class).read(json("{\"value\":\"x\"}"))).isEqualTo(new Local("x"));
    }

    @Test
    void ignored_optional_renamed_by_the_naming_strategy_is_absent() {
      JsonMapper snake =
          JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build();
      ElicitationShape shape = ElicitationShape.of(SnakeMasked.class, snake);

      assertThat(shape.requestedSchema())
          .isEqualTo(
              json(
                  "{\"type\":\"object\",\"properties\":{\"user_name\":{\"type\":\"string\"}},"
                      + "\"required\":[\"user_name\"]}"));
      assertThat(shape.read(json("{\"user_name\":\"Ada\",\"secret_code\":\"s\"}")))
          .isEqualTo(new SnakeMasked("Ada", Optional.empty()));
    }

    @Test
    void naming_strategy_names_the_properties() {
      JsonMapper snake =
          JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build();
      ElicitationShape shape = ElicitationShape.of(Profile.class, snake);

      assertThat(shape.requestedSchema())
          .isEqualTo(
              json(
                  "{\"type\":\"object\",\"properties\":{\"first_name\":{\"type\":\"string\"},"
                      + "\"shoe_size\":{\"type\":\"integer\"}},"
                      + "\"required\":[\"first_name\",\"shoe_size\"]}"));
      assertThat(shape.read(json("{\"first_name\":\"Ada\",\"shoe_size\":7}")))
          .isEqualTo(new Profile("Ada", 7));
    }

    @Test
    void naming_strategy_names_are_the_required_ones() {
      JsonMapper snake =
          JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build();
      ElicitationShape shape = ElicitationShape.of(Profile.class, snake);
      JsonNode content = json("{\"firstName\":\"Ada\",\"shoeSize\":7}");

      assertThatThrownBy(() -> shape.read(content))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageStartingWith(
              "The elicited content does not match the requested schema: /first_name: required property");
    }

    @Test
    void json_property_renames_a_component() {
      ElicitationShape shape = shape(Renamed.class);

      assertThat(shape.requestedSchema().get("properties").propertyNames())
          .containsExactly("user_name");
      assertThat(shape.read(json("{\"user_name\":\"Ada\"}"))).isEqualTo(new Renamed("Ada"));
    }

    @Test
    void ignored_optional_component_is_absent_and_reads_empty() {
      ElicitationShape shape = shape(Masked.class);

      assertThat(shape.requestedSchema())
          .isEqualTo(
              json(
                  "{\"type\":\"object\",\"properties\":{\"name\":{\"type\":\"string\"}},"
                      + "\"required\":[\"name\"]}"));
      assertThat(shape.read(json("{\"name\":\"Ada\",\"secret\":\"s\"}")))
          .isEqualTo(new Masked("Ada", Optional.empty()));
    }

    @Test
    void extra_keys_are_ignored_even_when_the_mapper_fails_on_unknown_properties() {
      JsonMapper strict =
          JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();

      assertThat(
              ElicitationShape.of(Name.class, strict).read(json("{\"name\":\"Ada\",\"extra\":1}")))
          .isEqualTo(new Name("Ada"));
    }

    @Test
    void binding_uses_the_application_mapper() {
      JsonMapper shouting =
          JsonMapper.builder()
              .addModule(new SimpleModule().addDeserializer(String.class, new Shouting()))
              .build();

      assertThat(ElicitationShape.of(Name.class, shouting).read(json("{\"name\":\"ada\"}")))
          .isEqualTo(new Name("ADA"));
    }

    @Test
    void a_missing_primitive_is_required_not_defaulted() {
      ElicitationShape shape = shape(Profile.class);
      JsonNode content = json("{\"firstName\":\"Ada\"}");

      assertThatThrownBy(() -> shape.read(content))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageStartingWith(
              "The elicited content does not match the requested schema: /shoeSize: required property");
    }
  }

  @Nested
  class Strict_binding {

    private void assertRejected(Class<?> type, String content) {
      ElicitationShape shape = shape(type);
      JsonNode node = json(content);

      assertThatThrownBy(() -> shape.read(node))
          .isExactlyInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void fraction_does_not_bind_an_int() {
      assertRejected(OneInt.class, "{\"value\":1.5}");
    }

    @Test
    void whole_decimal_binds_an_int() {
      assertThat(shape(OneInt.class).read(json("{\"value\":1.0}"))).isEqualTo(new OneInt(1));
      assertRejected(OneInt.class, "{\"value\":1.5}");
    }

    @Test
    void whole_decimal_out_of_range_is_rejected() {
      assertRejected(OneInt.class, "{\"value\":3.0e9}");
    }

    @Test
    void big_decimal_with_integral_value_binds() {
      ObjectNode content = JsonNodeFactory.instance.objectNode();
      content.put("value", new BigDecimal("1.2300E+2"));

      assertThat(shape(OneInt.class).read(content)).isEqualTo(new OneInt(123));
      assertThat(shape(OneBig.class).read(content)).isEqualTo(new OneBig(BigInteger.valueOf(123)));
    }

    @Test
    void big_decimal_with_a_fraction_is_rejected() {
      ElicitationShape shape = shape(OneBig.class);
      ObjectNode content = JsonNodeFactory.instance.objectNode();
      content.put("value", new BigDecimal("12.50"));

      assertThatThrownBy(() -> shape.read(content))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageStartingWith(
              "The elicited content does not match the requested schema: /value: ");
    }

    @Test
    void a_decimal_with_a_huge_exponent_is_rejected_without_expanding_it() {
      ElicitationShape shape = shape(OneBig.class);
      ObjectNode content = JsonNodeFactory.instance.objectNode();
      content.put("value", new BigDecimal("1E+999999999"));

      assertThatThrownBy(() -> shape.read(content))
          .isExactlyInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void string_does_not_bind_an_int() {
      assertRejected(OneInt.class, "{\"value\":\"12\"}");
    }

    @Test
    void boolean_does_not_bind_an_int() {
      assertRejected(OneInt.class, "{\"value\":true}");
    }

    @Test
    void number_does_not_bind_a_boolean() {
      assertRejected(Confirm.class, "{\"ok\":1}");
    }

    @Test
    void string_does_not_bind_a_boolean() {
      assertRejected(Confirm.class, "{\"ok\":\"true\"}");
    }

    @Test
    void boolean_does_not_bind_a_string() {
      assertRejected(Name.class, "{\"name\":true}");
    }

    @Test
    void array_does_not_bind_a_string() {
      assertRejected(Name.class, "{\"name\":[\"Ada\"]}");
    }

    @Test
    void string_does_not_bind_a_number() {
      assertRejected(OneDouble.class, "{\"value\":\"1.5\"}");
    }

    @Test
    void string_does_not_bind_a_big_integer() {
      assertRejected(OneBig.class, "{\"value\":\"7\"}");
    }

    @Test
    void null_does_not_bind_a_required_component() {
      assertRejected(Name.class, "{\"name\":null}");
    }

    @Test
    void null_does_not_bind_an_optional_component() {
      assertRejected(Choices.class, "{\"count\":null}");
    }

    @ParameterizedTest
    @ValueSource(strings = {"2147483648", "-2147483649"})
    void out_of_range_int_is_rejected(String value) {
      assertRejected(OneInt.class, "{\"value\":" + value + "}");
    }

    @ParameterizedTest
    @ValueSource(strings = {"9223372036854775808", "-9223372036854775809"})
    void out_of_range_long_is_rejected(String value) {
      assertRejected(OneLong.class, "{\"value\":" + value + "}");
    }

    @ParameterizedTest
    @ValueSource(strings = {"32768", "-32769"})
    void out_of_range_short_is_rejected(String value) {
      assertRejected(OneShort.class, "{\"value\":" + value + "}");
    }

    @ParameterizedTest
    @ValueSource(strings = {"128", "255", "-129"})
    void out_of_range_byte_is_rejected(String value) {
      assertRejected(OneByte.class, "{\"value\":" + value + "}");
    }

    @Test
    void range_limits_are_accepted() {
      assertThat(shape(OneInt.class).read(json("{\"value\":-2147483648}")))
          .isEqualTo(new OneInt(Integer.MIN_VALUE));
      assertThat(shape(OneLong.class).read(json("{\"value\":9223372036854775807}")))
          .isEqualTo(new OneLong(Long.MAX_VALUE));
      assertThat(shape(OneShort.class).read(json("{\"value\":32767}")))
          .isEqualTo(new OneShort(Short.MAX_VALUE));
      assertThat(shape(OneByte.class).read(json("{\"value\":-128}")))
          .isEqualTo(new OneByte(Byte.MIN_VALUE));
    }

    @Test
    void float_max_value_is_accepted() {
      ObjectNode content = JsonNodeFactory.instance.objectNode();
      content.put("value", (double) Float.MAX_VALUE);

      assertThat(shape(OneFloat.class).read(content)).isEqualTo(new OneFloat(Float.MAX_VALUE));
    }

    @Test
    void float_overflow_is_rejected() {
      assertRejected(OneFloat.class, "{\"value\":1e39}");
    }

    @Test
    void double_overflow_is_rejected() {
      assertRejected(OneDouble.class, "{\"value\":1e400}");
    }

    @Test
    void unknown_enum_value_is_rejected() {
      assertRejected(Paint.class, "{\"color\":\"RED\"}");
    }

    @Test
    void single_value_does_not_bind_an_enum_set() {
      assertRejected(Palette.class, "{\"colors\":\"red\",\"ordered\":[]}");
    }

    @Test
    void unknown_value_in_an_enum_set_is_rejected() {
      assertRejected(Palette.class, "{\"colors\":[\"red\",\"blue\"],\"ordered\":[]}");
    }

    @Test
    void non_string_in_an_enum_set_is_rejected() {
      assertRejected(Palette.class, "{\"colors\":[0],\"ordered\":[]}");
    }
  }

  /** Answers no component can hold, each refused with -32602 before the handler sees it. */
  @Nested
  class Refused_answers {

    private static final String KEY = "answer";

    private static final Round.Services SERVICES =
        new Round.Services(
            new ElicitationShapes(BINDING),
            BINDING,
            BINDING,
            new ReplaySettings(Duration.ofMinutes(10), 65_536));

    private Throwable answered(Class<?> type, String content, Consumer<ElicitForm> form) {
      ObjectNode params =
          (ObjectNode)
              json(
                  "{\"inputResponses\":{\""
                      + KEY
                      + "\":{\"action\":\"accept\",\"content\":"
                      + content
                      + "}}}");
      ObjectNode none = BINDING.createObjectNode();
      Round round =
          new Round(
              SERVICES,
              new Round.Execution(
                  "exec",
                  Journal.empty(),
                  InputResponses.parse(params),
                  (ObjectNode) json("{\"elicitation\":{\"form\":{}}}"),
                  none,
                  none),
              false);
      return catchThrowable(() -> round.elicit(KEY, "Answer", type, form));
    }

    private void assertRefused(Class<?> type, String content) {
      assertRefused(type, content, form -> {});
    }

    private void assertRefused(Class<?> type, String content, Consumer<ElicitForm> form) {
      assertThat(answered(type, content, form))
          .isInstanceOf(InvalidParams.class)
          .extracting(e -> ((JsonRpcException) e).code())
          .isEqualTo(ErrorCodes.INVALID_PARAMS);
    }

    @Test
    void an_int_answer_beyond_int_range_is_refused() {
      assertRefused(OneInt.class, "{\"value\":3000000000}");
    }

    @Test
    void a_long_answer_beyond_long_range_is_refused() {
      assertRefused(OneLong.class, "{\"value\":9223372036854775808}");
    }

    @ParameterizedTest
    @ValueSource(strings = {"1e19", "-1e19", "1e300"})
    void a_decimal_far_beyond_long_range_is_refused_for_a_byte(String value) {
      assertRefused(OneByte.class, "{\"value\":" + value + "}");
    }

    @ParameterizedTest
    @ValueSource(strings = {"1e19", "-1e19", "1e300"})
    void a_default_far_beyond_long_range_fails_naming_the_component(String value) {
      ElicitationShape shape = shape(OneByte.class);
      ElicitationOptions options =
          ElicitationOptions.of(form -> form.defaultValue("value", new BigDecimal(value)));

      assertThatThrownBy(() -> shape.requestedSchema(options))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining(OneByte.class.getName() + ".value");
    }

    @Test
    void two_to_the_63_written_as_a_decimal_is_refused_for_a_long() {
      assertRefused(OneLong.class, "{\"value\":9223372036854775808.0}");
    }

    @ParameterizedTest
    @ValueSource(strings = {"9223372036854775807", "-9223372036854775808"})
    void the_long_limits_are_accepted(String value) {
      assertThat(answered(OneLong.class, "{\"value\":" + value + "}", form -> {})).isNull();
    }

    @Test
    void a_float_answer_beyond_float_range_is_refused() {
      assertRefused(OneFloat.class, "{\"value\":1e39}");
    }

    @Test
    void a_fractional_answer_for_an_int_is_refused() {
      assertRefused(OneInt.class, "{\"value\":1.5}");
    }

    @Test
    void a_number_answer_for_a_boolean_is_refused() {
      assertRefused(Confirm.class, "{\"ok\":1}");
    }

    @Test
    void an_answer_outside_the_offered_choices_is_refused() {
      Consumer<ElicitForm> cities = form -> form.choose("name", List.of("cle", "cin"), c -> c);

      assertThat(answered(Name.class, "{\"name\":\"cle\"}", cities)).isNull();
      assertRefused(Name.class, "{\"name\":\"sfo\"}", cities);
    }
  }

  @Nested
  class Shapes {

    @Test
    void a_shape_is_computed_once_per_class() {
      ElicitationShapes shapes = new ElicitationShapes(BINDING);

      assertThat(shapes.shape(Name.class)).isSameAs(shapes.shape(Name.class));
      assertThat(shapes.shape(Confirm.class)).isNotSameAs(shapes.shape(Name.class));
    }

    @Test
    void a_bad_type_fails_every_time() {
      ElicitationShapes shapes = new ElicitationShapes(BINDING);

      assertThatThrownBy(() -> shapes.shape(Person.class))
          .isExactlyInstanceOf(IllegalArgumentException.class);
      assertThatThrownBy(() -> shapes.shape(Person.class))
          .isExactlyInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shapes_use_the_binding_mapper() {
      ElicitationShapes shapes = new ElicitationShapes(BINDING);

      assertThat(shapes.shape(Paint.class).requestedSchema().get("properties").get("color"))
          .isEqualTo(json(COLOR));
    }

    @Test
    void a_null_binding_mapper_is_rejected() {
      assertThatThrownBy(() -> new ElicitationShapes(null))
          .isExactlyInstanceOf(NullPointerException.class);
    }
  }

  @Nested
  class Components_the_binding_mapper_drops {

    @JsonIgnoreProperties({"secret"})
    record ClassIgnored(String name, Optional<String> secret) {}

    @JsonIgnoreProperties({"secret"})
    record ClassIgnoredRequired(String name, String secret) {}

    @JsonIgnoreProperties(
        value = {"secret"},
        allowGetters = true)
    record IgnoredForReading(String name, Optional<String> secret) {}

    @JsonIgnoreProperties(
        value = {"secret"},
        allowSetters = true)
    record IgnoredForWriting(String name, String secret) {}

    @JsonIncludeProperties({"name"})
    record IncludedOnly(String name, Optional<String> secret) {}

    @JsonIncludeProperties({"name"})
    record IncludedOnlyRequired(String name, String secret) {}

    record Overridden(String name, Optional<String> secret) {}

    record OverriddenRequired(String name, String secret) {}

    record MixedIn(String name, Optional<String> secret) {}

    record MixedInRequired(String name, String secret) {}

    @JsonIgnoreProperties({"secret"})
    interface IgnoreSecret {}

    @JsonIncludeProperties({"name"})
    interface IncludeNameOnly {}

    record ReadOnly(
        String name,
        @JsonProperty(access = JsonProperty.Access.READ_ONLY) Optional<String> secret) {}

    record ReadOnlyRequired(
        String name, @JsonProperty(access = JsonProperty.Access.READ_ONLY) String secret) {}

    @JsonIgnoreProperties({"secret_code"})
    record SnakeIgnored(String userName, Optional<String> secretCode) {}

    @JsonIgnoreProperties({"secretCode"})
    record SnakeIgnoredByInternalName(String userName, Optional<String> secretCode) {}

    /** Read as {@code in}, written as {@code out}; reading ignores {@code in}. */
    @JsonIgnoreProperties({"in"})
    record RecIgnIn(String name, @JsonProperty("in") String x) {
      @Override
      @JsonProperty("out")
      public String x() {
        return x;
      }
    }

    @JsonIncludeProperties({"user_name"})
    record SnakeIncluded(String userName, Optional<String> secretCode) {}

    private static final String NAME_ONLY =
        "{\"type\":\"object\",\"properties\":{\"name\":{\"type\":\"string\"}},"
            + "\"required\":[\"name\"]}";

    private void assertNotAsked(ObjectMapper binding, Class<?> type) {
      ElicitationShape shape = ElicitationShape.of(type, binding);

      assertThat(shape.requestedSchema()).isEqualTo(json(NAME_ONLY));
      assertThat(shape.read(json("{\"name\":\"Ada\",\"secret\":\"s\"}")))
          .hasFieldOrPropertyWithValue("secret", Optional.empty());
    }

    private void assertRejected(ObjectMapper binding, Class<?> type) {
      assertThatThrownBy(() -> ElicitationShape.of(type, binding))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage(
              type.getName()
                  + " cannot be elicited: secret is java.lang.String; it is ignored by the binding"
                  + " mapper, so it must be an Optional or a @Nullable");
    }

    private static ObjectMapper overriding(Class<?> type) {
      return JsonMapper.builder()
          .withConfigOverride(
              type, o -> o.setIgnorals(JsonIgnoreProperties.Value.forIgnoredProperties("secret")))
          .build();
    }

    @Test
    void class_level_ignore_properties() {
      assertNotAsked(BINDING, ClassIgnored.class);
      assertRejected(BINDING, ClassIgnoredRequired.class);
    }

    @Test
    void ignore_properties_allowing_getters_drops_the_component_for_reading() {
      assertNotAsked(BINDING, IgnoredForReading.class);
    }

    @Test
    void ignore_properties_allowing_setters_still_asks_for_the_component() {
      ElicitationShape shape = shape(IgnoredForWriting.class);

      assertThat(shape.requestedSchema().get("properties").propertyNames())
          .containsExactlyInAnyOrder("name", "secret");
      assertThat(shape.read(json("{\"name\":\"Ada\",\"secret\":\"s\"}")))
          .isEqualTo(new IgnoredForWriting("Ada", "s"));
    }

    @Test
    void json_include_properties() {
      assertNotAsked(BINDING, IncludedOnly.class);
      assertRejected(BINDING, IncludedOnlyRequired.class);
    }

    @Test
    void config_override_ignorals() {
      assertNotAsked(overriding(Overridden.class), Overridden.class);
      assertRejected(overriding(OverriddenRequired.class), OverriddenRequired.class);
    }

    @Test
    void mixin_with_ignore_properties() {
      assertNotAsked(
          JsonMapper.builder().addMixIn(MixedIn.class, IgnoreSecret.class).build(), MixedIn.class);
      assertRejected(
          JsonMapper.builder().addMixIn(MixedInRequired.class, IgnoreSecret.class).build(),
          MixedInRequired.class);
    }

    @Test
    void mixin_with_include_properties() {
      assertNotAsked(
          JsonMapper.builder().addMixIn(MixedIn.class, IncludeNameOnly.class).build(),
          MixedIn.class);
      assertRejected(
          JsonMapper.builder().addMixIn(MixedInRequired.class, IncludeNameOnly.class).build(),
          MixedInRequired.class);
    }

    @Test
    void read_only_access() {
      assertNotAsked(BINDING, ReadOnly.class);
      assertRejected(BINDING, ReadOnlyRequired.class);
    }

    @Test
    void a_component_ignored_under_its_read_name_is_dropped_though_its_written_name_is_not() {
      JsonMapper plain = JsonMapper.builder().build();

      assertThatThrownBy(() -> ElicitationShape.of(RecIgnIn.class, plain))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage(
              RecIgnIn.class.getName()
                  + " cannot be elicited: x is java.lang.String; it is ignored by the binding"
                  + " mapper, so it must be an Optional or a @Nullable");
    }

    @Test
    void an_ignoral_by_the_internal_name_does_not_drop_a_renamed_component() {
      JsonMapper snake =
          JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build();
      ElicitationShape shape = ElicitationShape.of(SnakeIgnoredByInternalName.class, snake);

      assertThat(shape.requestedSchema().get("properties").propertyNames())
          .containsExactlyInAnyOrder("user_name", "secret_code");
      assertThat(shape.read(json("{\"user_name\":\"Ada\",\"secret_code\":\"s\"}")))
          .isEqualTo(new SnakeIgnoredByInternalName("Ada", Optional.of("s")));
    }

    @Test
    void ignorals_and_inclusions_use_the_names_the_strategy_gives() {
      JsonMapper snake =
          JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build();
      String userNameOnly =
          "{\"type\":\"object\",\"properties\":{\"user_name\":{\"type\":\"string\"}},"
              + "\"required\":[\"user_name\"]}";

      assertThat(ElicitationShape.of(SnakeIgnored.class, snake).requestedSchema())
          .isEqualTo(json(userNameOnly));
      assertThat(ElicitationShape.of(SnakeIncluded.class, snake).requestedSchema())
          .isEqualTo(json(userNameOnly));
    }
  }
}
