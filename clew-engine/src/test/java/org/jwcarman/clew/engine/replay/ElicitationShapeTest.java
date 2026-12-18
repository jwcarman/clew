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

import com.fasterxml.jackson.annotation.JsonValue;
import com.networknt.schema.InputFormat;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.model.SpecSchema;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ElicitationShapeTest {

  private static final JsonMapper BINDING = JsonMapper.builder().build();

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
          .isEqualTo(json("{\"type\":\"string\",\"enum\":[\"red\",\"green\"]}"));
    }

    @Test
    void enum_set_is_a_multi_select_array() {
      JsonNode properties = shape(Palette.class).requestedSchema().get("properties");
      JsonNode multi =
          json("{\"type\":\"array\",\"items\":{\"type\":\"string\",\"enum\":[\"red\",\"green\"]}}");

      assertThat(properties.get("colors")).isEqualTo(multi);
      assertThat(properties.get("ordered")).isEqualTo(multi);
    }

    @Test
    void optional_of_each_kind_keeps_its_schema() {
      JsonNode properties = shape(Choices.class).requestedSchema().get("properties");

      assertThat(properties.get("color"))
          .isEqualTo(json("{\"type\":\"string\",\"enum\":[\"red\",\"green\"]}"));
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
    void list_of_string_is_rejected() {
      assertThatThrownBy(() -> shape(Tags.class))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("cannot be elicited: tags is java.util.List<java.lang.String>");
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
    void inaccessible_record_is_rejected() {
      assertThatThrownBy(() -> shape(Hidden.class))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining(Hidden.class.getName() + " cannot be elicited: ")
          .hasMessageContaining("not accessible");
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
          .hasMessage("email is required");
    }

    @Test
    void read_rejects_wrong_json_type() {
      ElicitationShape shape = shape(Name.class);
      JsonNode content = json("{\"name\": 12345}");

      assertThatThrownBy(() -> shape.read(content))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage("name must be a string");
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
          .hasMessageContaining(NonBlank.class.getName())
          .hasRootCauseMessage("blank");
    }
  }

  @Nested
  class Strict_binding {

    private void assertRejected(Class<?> type, String content, String message) {
      ElicitationShape shape = shape(type);
      JsonNode node = json(content);

      assertThatThrownBy(() -> shape.read(node))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage(message);
    }

    @Test
    void fraction_does_not_bind_an_int() {
      assertRejected(OneInt.class, "{\"value\":1.5}", "value must be an integer");
    }

    @Test
    void whole_decimal_does_not_bind_an_int() {
      assertRejected(OneInt.class, "{\"value\":1.0}", "value must be an integer");
    }

    @Test
    void string_does_not_bind_an_int() {
      assertRejected(OneInt.class, "{\"value\":\"12\"}", "value must be an integer");
    }

    @Test
    void boolean_does_not_bind_an_int() {
      assertRejected(OneInt.class, "{\"value\":true}", "value must be an integer");
    }

    @Test
    void number_does_not_bind_a_boolean() {
      assertRejected(Confirm.class, "{\"ok\":1}", "ok must be a boolean");
    }

    @Test
    void string_does_not_bind_a_boolean() {
      assertRejected(Confirm.class, "{\"ok\":\"true\"}", "ok must be a boolean");
    }

    @Test
    void boolean_does_not_bind_a_string() {
      assertRejected(Name.class, "{\"name\":true}", "name must be a string");
    }

    @Test
    void array_does_not_bind_a_string() {
      assertRejected(Name.class, "{\"name\":[\"Ada\"]}", "name must be a string");
    }

    @Test
    void string_does_not_bind_a_number() {
      assertRejected(OneDouble.class, "{\"value\":\"1.5\"}", "value must be a number");
    }

    @Test
    void string_does_not_bind_a_big_integer() {
      assertRejected(OneBig.class, "{\"value\":\"7\"}", "value must be an integer");
    }

    @Test
    void null_does_not_bind_a_required_component() {
      assertRejected(Name.class, "{\"name\":null}", "name must be a string");
    }

    @Test
    void null_does_not_bind_an_optional_component() {
      assertRejected(Choices.class, "{\"count\":null}", "count must be an integer");
    }

    @ParameterizedTest
    @ValueSource(strings = {"2147483648", "-2147483649"})
    void out_of_range_int_is_rejected(String value) {
      assertRejected(OneInt.class, "{\"value\":" + value + "}", "value is out of range");
    }

    @ParameterizedTest
    @ValueSource(strings = {"9223372036854775808", "-9223372036854775809"})
    void out_of_range_long_is_rejected(String value) {
      assertRejected(OneLong.class, "{\"value\":" + value + "}", "value is out of range");
    }

    @ParameterizedTest
    @ValueSource(strings = {"32768", "-32769"})
    void out_of_range_short_is_rejected(String value) {
      assertRejected(OneShort.class, "{\"value\":" + value + "}", "value is out of range");
    }

    @ParameterizedTest
    @ValueSource(strings = {"128", "255", "-129"})
    void out_of_range_byte_is_rejected(String value) {
      assertRejected(OneByte.class, "{\"value\":" + value + "}", "value is out of range");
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
    void float_overflow_is_rejected() {
      assertRejected(OneFloat.class, "{\"value\":1e39}", "value is out of range");
    }

    @Test
    void double_overflow_is_rejected() {
      assertRejected(OneDouble.class, "{\"value\":1e400}", "value is out of range");
    }

    @Test
    void unknown_enum_value_is_rejected() {
      assertRejected(Paint.class, "{\"color\":\"RED\"}", "color must be one of the enum values");
    }

    @Test
    void single_value_does_not_bind_an_enum_set() {
      assertRejected(
          Palette.class,
          "{\"colors\":\"red\",\"ordered\":[]}",
          "colors must be an array of the enum values");
    }

    @Test
    void unknown_value_in_an_enum_set_is_rejected() {
      assertRejected(
          Palette.class,
          "{\"colors\":[\"red\",\"blue\"],\"ordered\":[]}",
          "colors must be an array of the enum values");
    }

    @Test
    void non_string_in_an_enum_set_is_rejected() {
      assertRejected(
          Palette.class,
          "{\"colors\":[0],\"ordered\":[]}",
          "colors must be an array of the enum values");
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
          .isEqualTo(json("{\"type\":\"string\",\"enum\":[\"red\",\"green\"]}"));
    }

    @Test
    void a_null_binding_mapper_is_rejected() {
      assertThatThrownBy(() -> new ElicitationShapes(null))
          .isExactlyInstanceOf(NullPointerException.class);
    }
  }
}
