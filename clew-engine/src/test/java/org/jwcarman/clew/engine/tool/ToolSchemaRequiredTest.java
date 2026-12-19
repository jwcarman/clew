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

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.OptBoolean;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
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

  /**
   * Stands in for Jakarta's {@code @Nullable}, a declaration annotation with no target, so as to
   * leave JSpecify's, a type-use annotation, the one imported.
   */
  static final class Jakarta {
    private Jakarta() {}

    @Retention(RetentionPolicy.RUNTIME)
    @interface Nullable {}
  }

  record Profile(
      String name,
      Optional<String> nickname,
      @Nullable String jspecify,
      @Jakarta.Nullable String jakarta,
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

  record Node(String label, Node next) {}

  enum Sky {
    CLEAR,
    CLOUDY
  }

  record Inventory(
      Map<String, Address> byCity,
      Sky sky,
      List<Address> list,
      Address[] array,
      OptionalInt count) {}

  record Page<T>(List<T> items, int total) {}

  record Created(String a, String b) {
    @JsonCreator
    static Created of(@JsonProperty("a") String a, @Nullable @JsonProperty("b") String b) {
      return new Created(a, b);
    }
  }

  record Tagged(List<@Nullable String> tags, @Nullable String[] lines) {}

  record Counted(String label, int count) {}

  record Mixed(
      @JsonInclude(JsonInclude.Include.NON_NULL) String maybe,
      @JsonInclude(JsonInclude.Include.ALWAYS) String sure,
      String plain) {}

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record Lean(String a, int n) {}

  record Homes(Optional<Address> home, @Nullable Address work) {}

  abstract static class AddressMixin {
    @Spring.Nullable String city;
  }

  abstract static class PersonMixin {
    @JsonProperty(value = "previous", isRequired = OptBoolean.FALSE)
    List<Address> previous;
  }

  /** The opt-outs sit on the getter and the setter, not the field. */
  public static class Accessors {
    private String gust;
    private String note;
    private String id;

    @JsonProperty(value = "gust", isRequired = OptBoolean.FALSE)
    public String getGust() {
      return gust;
    }

    public void setGust(String gust) {
      this.gust = gust;
    }

    public String getNote() {
      return note;
    }

    public void setNote(@Nullable String note) {
      this.note = note;
    }

    public String getId() {
      return id;
    }

    public void setId(String id) {
      this.id = id;
    }
  }

  public static class Child extends Accessors {
    private String extra;
    private String maybe;

    public String getExtra() {
      return extra;
    }

    public void setExtra(String extra) {
      this.extra = extra;
    }

    @Nullable
    public String getMaybe() {
      return maybe;
    }

    public void setMaybe(String maybe) {
      this.maybe = maybe;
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

    @ClewTool
    public Node node(Node node) {
      return node;
    }

    @ClewTool
    public Inventory inventory(Inventory inventory) {
      return inventory;
    }

    @ClewTool
    public Page<Address> page(Page<Address> page) {
      return page;
    }

    @ClewTool
    public Created created(Created created) {
      return created;
    }

    @ClewTool
    public Tagged tagged(Tagged tagged) {
      return tagged;
    }

    @ClewTool
    public Counted counted(Counted counted) {
      return counted;
    }

    @ClewTool
    public Mixed mixed(Mixed mixed) {
      return mixed;
    }

    @ClewTool
    public Lean lean(Lean lean) {
      return lean;
    }

    @ClewTool
    public Homes homes(Homes homes) {
      return homes;
    }

    @ClewTool
    public Child child(Child child) {
      return child;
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

  @Nested
  class Every_kind_of_nested_type {

    @Test
    void a_recursive_record_is_required_through_its_self_reference() {
      var schema = input("node");

      var node = deref(schema, schema.at("/properties/node"));
      assertThat(required(node)).containsExactlyInAnyOrder("label", "next");
    }

    @Test
    void map_enum_and_array_fields_are_required_and_array_elements_described() {
      var schema = input("inventory");

      var inventory = deref(schema, schema.at("/properties/inventory"));
      assertThat(required(inventory)).containsExactlyInAnyOrder("byCity", "sky", "list", "array");
      var element = deref(schema, deref(schema, inventory.at("/properties/array")).get("items"));
      assertThat(required(element)).containsExactlyInAnyOrder("street", "city");
    }

    @Test
    void a_generic_record_is_required_with_its_type_argument_described() {
      var schema = input("page");

      var page = deref(schema, schema.at("/properties/page"));
      assertThat(required(page)).containsExactlyInAnyOrder("items", "total");
      var element = deref(schema, deref(schema, page.at("/properties/items")).get("items"));
      assertThat(required(element)).containsExactlyInAnyOrder("street", "city");
    }

    @Test
    void a_nullable_on_a_type_argument_or_array_element_does_not_make_the_field_optional() {
      var schema = input("tagged");

      var tagged = deref(schema, schema.at("/properties/tagged"));
      assertThat(required(tagged)).containsExactlyInAnyOrder("tags", "lines");
    }

    @Test
    void an_optional_inside_an_output_record_is_not_required() {
      var schema = generator.outputSchema(signature("homes")).orElseThrow();

      assertThat(required(deref(schema, schema))).isEmpty();
    }
  }

  @Nested
  class Opt_outs_read_through_the_binding_mapper {

    @Test
    void a_json_creator_parameter_may_carry_the_nullable() {
      var schema = input("created");

      var created = deref(schema, schema.at("/properties/created"));
      assertThat(required(created)).containsExactlyInAnyOrder("a");
    }

    @Test
    void is_required_false_on_a_getter_and_nullable_on_a_setter_parameter_are_honoured() {
      var schema = input("child");

      var child = deref(schema, schema.at("/properties/child"));
      assertThat(child.get("properties").propertyNames())
          .containsExactlyInAnyOrder("gust", "note", "id", "extra", "maybe");
      assertThat(required(child)).containsExactlyInAnyOrder("id", "extra");
    }

    @Test
    void a_mixin_may_supply_the_nullable_and_the_is_required_false() {
      ObjectMapper mixedIn =
          JsonMapper.builder()
              .addMixIn(Address.class, AddressMixin.class)
              .addMixIn(Person.class, PersonMixin.class)
              .build();
      var schema = new ToolSchemaGenerator(mixedIn).inputSchema(signature("people"));

      var person = deref(schema, schema.at("/properties/person"));
      assertThat(required(person)).containsExactlyInAnyOrder("name", "address");
      var address = deref(schema, person.at("/properties/address"));
      assertThat(required(address)).containsExactlyInAnyOrder("street");
    }

    @Test
    void an_optional_int_is_not_required() {
      var schema = input("inventory");

      var inventory = deref(schema, schema.at("/properties/inventory"));
      assertThat(inventory.get("properties").propertyNames()).contains("count");
      assertThat(required(inventory)).doesNotContain("count");
    }
  }

  @Nested
  class Output_follows_what_the_mapper_writes {

    private final ObjectMapper nonNull =
        JsonMapper.builder()
            .changeDefaultPropertyInclusion(v -> v.withValueInclusion(JsonInclude.Include.NON_NULL))
            .build();
    private final ToolSchemaGenerator nonNullGenerator = new ToolSchemaGenerator(nonNull);

    @Test
    void a_default_non_null_mapper_leaves_only_primitives_required_on_output() {
      var output = nonNullGenerator.outputSchema(signature("counted")).orElseThrow();
      var input = nonNullGenerator.inputSchema(signature("counted"));

      assertThat(required(deref(output, output))).containsExactlyInAnyOrder("count");
      assertThat(required(deref(input, input.at("/properties/counted"))))
          .containsExactlyInAnyOrder("label", "count");
    }

    @Test
    void a_property_level_inclusion_wins_over_the_mapper_default() {
      var output = nonNullGenerator.outputSchema(signature("mixed")).orElseThrow();
      var plain = generator.outputSchema(signature("mixed")).orElseThrow();

      assertThat(required(deref(output, output))).containsExactlyInAnyOrder("sure");
      assertThat(required(deref(plain, plain))).containsExactlyInAnyOrder("sure", "plain");
    }

    @Test
    void a_class_level_inclusion_applies_under_the_default_mapper() {
      var output = generator.outputSchema(signature("lean")).orElseThrow();

      assertThat(required(deref(output, output))).containsExactlyInAnyOrder("n");
    }
  }
}
