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

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.OptBoolean;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewTool;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * A record component, or a bean property the binding mapper reads, is {@code required} at every
 * depth unless it is an {@code Optional} or carries a {@code @Nullable}.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ToolSchemaRequiredTest {

  record Address(String street, String city) {}

  record Person(String name, Address address, List<Address> previous) {}

  /**
   * Stands in for Spring's {@code @Nullable}, which is deprecated since Spring 7 and cannot be used
   * under {@code -Werror}; the generator matches the annotation by its simple name.
   */
  static final class Spring {
    private Spring() {}

    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.FIELD, ElementType.METHOD, ElementType.PARAMETER})
    @interface Nullable {}
  }

  // JSpecify's @Nullable is imported; Jakarta's shares its simple name, so it is qualified.
  record Profile(
      String name,
      Optional<String> nickname,
      @Nullable String jspecify,
      @jakarta.annotation.Nullable String jakarta,
      @Spring.Nullable String spring,
      int age) {}

  record Renamed(
      @JsonProperty("temp_c") double tempC,
      @JsonProperty(value = "wind_kph", required = true) double windKph,
      @JsonProperty("note_text") @Nullable String noteText,
      @JsonProperty(value = "gust_kph", isRequired = OptBoolean.FALSE) Double gustKph,
      @JsonProperty(value = "dir", isRequired = OptBoolean.TRUE) String direction) {}

  record Shipment(String trackingNumber, int itemCount, @JsonIgnore String secret) {}

  /** A bean: the property is read through its getter, and annotated there. */
  public static class Bean {
    private String name;
    private String nick;
    private String hidden;

    public String getName() {
      return name;
    }

    public void setName(String name) {
      this.name = name;
    }

    @Spring.Nullable
    public String getNick() {
      return nick;
    }

    public void setNick(String nick) {
      this.nick = nick;
    }

    @JsonIgnore
    public String getHidden() {
      return hidden;
    }

    public void setHidden(String hidden) {
      this.hidden = hidden;
    }
  }

  static class Tools {
    @ClewTool
    public Person people(Person person) {
      return person;
    }

    @ClewTool
    public Profile profile(Profile profile) {
      return profile;
    }

    @ClewTool
    public Renamed renamed(Renamed renamed) {
      return renamed;
    }

    @ClewTool
    public Shipment ship(Shipment shipment) {
      return shipment;
    }

    @ClewTool
    public Bean bean(Bean bean) {
      return bean;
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
    if (required == null) {
      return List.of();
    }
    return required.valueStream().map(JsonNode::asString).toList();
  }

  private final ObjectMapper mapper = JsonMapper.builder().build();
  private final ToolSchemaGenerator generator = new ToolSchemaGenerator(mapper);

  private ObjectNode input(String tool) {
    return generator.inputSchema(signature(tool));
  }

  @Nested
  class Required_at_every_depth {

    @Test
    void required_applies_at_every_depth() {
      var schema = input("people");

      var person = deref(schema, schema.at("/properties/person"));
      assertThat(required(person)).containsExactlyInAnyOrder("name", "address", "previous");
      var address = deref(schema, person.at("/properties/address"));
      assertThat(required(address)).containsExactlyInAnyOrder("street", "city");
      var previous = deref(schema, deref(schema, person.at("/properties/previous")).get("items"));
      assertThat(required(previous)).containsExactlyInAnyOrder("street", "city");
    }

    @Test
    void output_schemas_mark_required_fields() {
      var schema = generator.outputSchema(signature("people")).orElseThrow();

      var person = deref(schema, schema);
      assertThat(required(person)).containsExactlyInAnyOrder("name", "address", "previous");
      var address = deref(schema, person.at("/properties/address"));
      assertThat(required(address)).containsExactlyInAnyOrder("street", "city");
    }
  }

  @Nested
  class Optional_and_nullable {

    @Test
    void optional_and_nullable_fields_are_not_required() {
      var schema = input("profile");

      var profile = deref(schema, schema.at("/properties/profile"));
      assertThat(profile.get("properties").propertyNames())
          .containsExactlyInAnyOrder("name", "nickname", "jspecify", "jakarta", "spring", "age");
      assertThat(required(profile)).containsExactlyInAnyOrder("name", "age");
    }

    @Test
    void a_nullable_on_a_bean_getter_makes_the_property_optional() {
      var schema = input("bean");

      var bean = deref(schema, schema.at("/properties/bean"));
      assertThat(required(bean)).containsExactlyInAnyOrder("name");
    }
  }

  @Nested
  class Json_property {

    @Test
    void json_property_names_the_required_field_by_its_wire_name() {
      var schema = input("renamed");

      var renamed = deref(schema, schema.at("/properties/renamed"));
      assertThat(required(renamed)).containsExactlyInAnyOrder("temp_c", "wind_kph", "dir");
    }

    @Test
    void json_property_required_false_is_honoured() {
      var schema = input("renamed");

      var renamed = deref(schema, schema.at("/properties/renamed"));
      assertThat(renamed.get("properties").propertyNames()).contains("gust_kph");
      assertThat(required(renamed)).doesNotContain("gust_kph");
    }
  }

  @Nested
  class Binding_mapper {

    private final ObjectMapper snakeCase =
        JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build();
    private final ToolSchemaGenerator snakeCaseGenerator = new ToolSchemaGenerator(snakeCase);

    @Test
    void required_follows_the_binding_mapper() {
      var input = snakeCaseGenerator.inputSchema(signature("ship"));
      var output = snakeCaseGenerator.outputSchema(signature("ship")).orElseThrow();

      assertThat(required(deref(input, input.at("/properties/shipment"))))
          .containsExactlyInAnyOrder("tracking_number", "item_count");
      assertThat(required(deref(output, output)))
          .containsExactlyInAnyOrder("tracking_number", "item_count");
    }

    @Test
    void an_ignored_property_is_never_required() {
      var schema = input("bean");

      var bean = deref(schema, schema.at("/properties/bean"));
      assertThat(required(bean)).doesNotContain("hidden");
      assertThat(bean.get("properties").propertyNames()).doesNotContain("hidden");
    }
  }
}
