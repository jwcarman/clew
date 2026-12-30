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

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.annotation.OptBoolean;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import io.swagger.v3.oas.annotations.media.Schema;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.jwcarman.clew.api.tool.ClewTool;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.MapperFeature;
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

  record Address(
      @Schema(description = "The street") String street,
      @Schema(description = "The city") String city) {}

  record Person(
      @Schema(description = "The name") String name,
      @Schema(description = "The address") Address address,
      @Schema(description = "The previous") List<Address> previous) {}

  /** An application's own annotation named {@code Nullable}, which is not one clew knows. */
  static final class Custom {
    private Custom() {}

    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.FIELD, ElementType.METHOD, ElementType.PARAMETER})
    @interface Nullable {}
  }

  record Profile(
      @Schema(description = "The name") String name,
      @Schema(description = "The nickname") Optional<String> nickname,
      @Schema(description = "The jspecify") @Nullable String jspecify,
      @Schema(description = "The custom") @Custom.Nullable String custom,
      @Schema(description = "The age") int age) {}

  record Renamed(
      @Schema(description = "The temp c") @JsonProperty("temp_c") double tempC,
      @Schema(description = "The wind kph") @JsonProperty("wind_kph") double windKph,
      @Schema(description = "The note text") @JsonProperty("note_text") @Nullable String noteText,
      @Schema(description = "The gust kph") @JsonProperty("gust_kph") @Nullable Double gustKph,
      @Schema(description = "The direction") @JsonProperty("dir") String direction) {}

  record OptedOut(
      @Schema(description = "The gust") @JsonProperty(isRequired = OptBoolean.FALSE) String gust) {}

  record OptedIn(
      @Schema(description = "The direction") @JsonProperty(isRequired = OptBoolean.TRUE)
          String direction) {}

  record Forced(
      @Schema(description = "The wind") @JsonProperty(value = "wind", required = true)
          String wind) {}

  record OptionalForced(
      @Schema(description = "The wind") @JsonProperty(isRequired = OptBoolean.TRUE)
          Optional<String> wind) {}

  /** The opt-out sits on the getter, not the field. */
  public static class GetterOptOut {
    @Schema(description = "The gust")
    private String gust;

    @JsonProperty(value = "gust", isRequired = OptBoolean.FALSE)
    public String getGust() {
      return gust;
    }

    public void setGust(String gust) {
      this.gust = gust;
    }
  }

  record Shipment(
      @Schema(description = "The tracking number") String trackingNumber,
      @Schema(description = "The item count") int itemCount,
      @Schema(description = "The secret") @JsonIgnore String secret) {}

  /** A bean: the property is read through its getter, and annotated there. */
  public static class Bean {
    @Schema(description = "The name")
    private String name;

    @Schema(description = "The nick")
    private String nick;

    @Schema(description = "The hidden")
    private String hidden;

    public String getName() {
      return name;
    }

    public void setName(String name) {
      this.name = name;
    }

    @Nullable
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

  record Node(
      @Schema(description = "The label") String label,
      @Schema(description = "The next") Node next) {}

  enum Sky {
    CLEAR,
    CLOUDY
  }

  record Inventory(
      @Schema(description = "The by city") Map<String, Address> byCity,
      @Schema(description = "The sky") Sky sky,
      @Schema(description = "The list") List<Address> list,
      @Schema(description = "The array") Address[] array,
      @Schema(description = "The count") OptionalInt count) {}

  record Page<T>(
      @Schema(description = "The items") List<T> items,
      @Schema(description = "The total") int total) {}

  record Created(@Schema(description = "The a") String a, @Schema(description = "The b") String b) {
    @JsonCreator
    static Created of(@JsonProperty("a") String a, @Nullable @JsonProperty("b") String b) {
      return new Created(a, b);
    }
  }

  record Tagged(
      @Schema(description = "The tags") List<@Nullable String> tags,
      @Schema(description = "The lines") @Nullable String[] lines) {}

  record Counted(
      @Schema(description = "The label") String label,
      @Schema(description = "The count") int count) {}

  record Mixed(
      @Schema(description = "The maybe") @JsonInclude(JsonInclude.Include.NON_NULL) String maybe,
      @Schema(description = "The sure") @JsonInclude(JsonInclude.Include.ALWAYS) String sure,
      @Schema(description = "The plain") String plain) {}

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record Lean(@Schema(description = "The a") String a, @Schema(description = "The n") int n) {}

  record Homes(
      @Schema(description = "The home") Optional<Address> home,
      @Schema(description = "The work") @Nullable Address work) {}

  /** Each way a field may hold null, and two that may not. */
  record Maybe(
      @Schema(description = "The nick") Optional<String> nick,
      @Schema(description = "The alert") @Nullable String alert,
      @Schema(description = "The home") Optional<Address> home,
      @Schema(description = "The work") @Nullable Address work,
      @Schema(description = "The boxed") @Nullable Integer boxed,
      @Schema(description = "The count") int count) {}

  record Outer(@Schema(description = "The inner") Maybe inner) {}

  record Weather(@Schema(description = "The sky") @Nullable Sky sky) {}

  /** A polymorphic type, which the Jackson module describes with a type-less {@code anyOf}. */
  @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind")
  @JsonSubTypes({
    @JsonSubTypes.Type(value = Circle.class, name = "circle"),
    @JsonSubTypes.Type(value = Square.class, name = "square")
  })
  public sealed interface Shape permits Circle, Square {}

  public record Circle(@Schema(description = "The radius") double radius) implements Shape {}

  public record Square(@Schema(description = "The side") double side) implements Shape {}

  record Wide(
      @Schema(description = "The big") OptionalLong big,
      @Schema(description = "The ratio") OptionalDouble ratio) {}

  record Kinds(
      @Schema(description = "The primitive") int primitive,
      @Schema(description = "The wrapper") Integer wrapper) {}

  /** The odd-cased getter Jackson links to its field by fixing the upper-case prefix. */
  public static class OddCased {
    @Schema(description = "The a field")
    private String aField;

    @Nullable
    public String getAField() {
      return aField;
    }

    public void setAField(String aField) {
      this.aField = aField;
    }
  }

  abstract static class OptingOutPersonMixin {
    @JsonProperty(value = "previous", isRequired = OptBoolean.FALSE)
    List<Address> previous;
  }

  /** The nullables sit on the getter and the setter, not the field. */
  public static class Accessors {
    @Schema(description = "The gust")
    private String gust;

    @Schema(description = "The note")
    private String note;

    @Schema(description = "The id")
    private String id;

    @Nullable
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
    @Schema(description = "The extra")
    private String extra;

    @Schema(description = "The maybe")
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
    @ClewTool(description = "People")
    public Person people(@Schema(description = "The person") Person person) {
      return person;
    }

    @ClewTool(description = "Profile")
    public Profile profile(@Schema(description = "The profile") Profile profile) {
      return profile;
    }

    @ClewTool(description = "Opted out")
    public String optedOut(@Schema(description = "The value") OptedOut value) {
      return String.valueOf(value);
    }

    @ClewTool(description = "Opted in")
    public String optedIn(@Schema(description = "The value") OptedIn value) {
      return String.valueOf(value);
    }

    @ClewTool(description = "Forced")
    public String forced(@Schema(description = "The value") Forced value) {
      return String.valueOf(value);
    }

    @ClewTool(description = "Optional forced")
    public String optionalForced(@Schema(description = "The value") OptionalForced value) {
      return String.valueOf(value);
    }

    @ClewTool(description = "Getter opt out")
    public String getterOptOut(@Schema(description = "The value") GetterOptOut value) {
      return String.valueOf(value);
    }

    @ClewTool(description = "Opted out result")
    public OptedOut optedOutResult() {
      return new OptedOut("calm");
    }

    @ClewTool(description = "Renamed")
    public Renamed renamed(@Schema(description = "The renamed") Renamed renamed) {
      return renamed;
    }

    @ClewTool(description = "Ship")
    public Shipment ship(@Schema(description = "The shipment") Shipment shipment) {
      return shipment;
    }

    @ClewTool(description = "Bean")
    public Bean bean(@Schema(description = "The bean") Bean bean) {
      return bean;
    }

    @ClewTool(description = "Node")
    public Node node(@Schema(description = "The node") Node node) {
      return node;
    }

    @ClewTool(description = "Inventory")
    public Inventory inventory(@Schema(description = "The inventory") Inventory inventory) {
      return inventory;
    }

    @ClewTool(description = "Page")
    public Page<Address> page(@Schema(description = "The page") Page<Address> page) {
      return page;
    }

    @ClewTool(description = "Created")
    public Created created(@Schema(description = "The created") Created created) {
      return created;
    }

    @ClewTool(description = "Tagged")
    public Tagged tagged(@Schema(description = "The tagged") Tagged tagged) {
      return tagged;
    }

    @ClewTool(description = "Counted")
    public Counted counted(@Schema(description = "The counted") Counted counted) {
      return counted;
    }

    @ClewTool(description = "Mixed")
    public Mixed mixed(@Schema(description = "The mixed") Mixed mixed) {
      return mixed;
    }

    @ClewTool(description = "Lean")
    public Lean lean(@Schema(description = "The lean") Lean lean) {
      return lean;
    }

    @ClewTool(description = "Homes")
    public Homes homes(@Schema(description = "The homes") Homes homes) {
      return homes;
    }

    @ClewTool(description = "Child")
    public Child child(@Schema(description = "The child") Child child) {
      return child;
    }

    @ClewTool(description = "Maybe")
    public Maybe maybe(@Schema(description = "The maybe") Maybe maybe) {
      return maybe;
    }

    @ClewTool(description = "Outer")
    public Outer outer(@Schema(description = "The outer") Outer outer) {
      return outer;
    }

    @ClewTool(description = "Wide")
    public Wide wide(@Schema(description = "The wide") Wide wide) {
      return wide;
    }

    @ClewTool(description = "Kinds")
    public Kinds kinds(@Schema(description = "The kinds") Kinds kinds) {
      return kinds;
    }

    @ClewTool(description = "Odd cased")
    public OddCased oddCased(@Schema(description = "The odd cased") OddCased oddCased) {
      return oddCased;
    }

    @ClewTool(description = "Shared")
    public String shared(
        @Schema(description = "The home") @Nullable Address home,
        @Schema(description = "The work") Optional<Address> work,
        @Schema(description = "The any") @Nullable Object any) {
      return "";
    }

    @ClewTool(description = "Weather")
    public Weather weather(@Schema(description = "The weather") Weather weather) {
      return weather;
    }

    @ClewTool(description = "Draw")
    public String draw(@Schema(description = "The shape") @Nullable Shape shape) {
      return "";
    }

    @ClewTool(description = "Params")
    public String params(
        @Schema(description = "The nick") Optional<String> nick,
        @Schema(description = "The alert") @Nullable String alert,
        @Schema(description = "The home") @Nullable Address home,
        @Schema(description = "The sky") Optional<Sky> sky,
        @Schema(description = "The limit") OptionalInt limit,
        @Schema(description = "The count") int count) {
      return "";
    }
  }

  private static ToolSignature signature(String name) {
    return signature(Tools.class, name);
  }

  private static ToolSignature signature(Class<?> tools, String name) {
    Method method =
        Arrays.stream(tools.getMethods())
            .filter(m -> m.getName().equals(name))
            .findFirst()
            .orElseThrow();
    return ToolSignature.of(method, tools);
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

  private static final SchemaRegistry REGISTRY =
      SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);

  private static Function<JsonNode, List<?>> compiled(JsonNode schema) {
    return REGISTRY.getSchema(schema)::validate;
  }

  /** The property's types, after following a {@code $ref}. */
  private static List<String> types(JsonNode root, JsonNode property) {
    JsonNode described = deref(root, property);
    if (described.has("anyOf")) {
      return described
          .get("anyOf")
          .valueStream()
          .flatMap(choice -> types(root, choice).stream())
          .sorted(Comparator.comparing("null"::equals))
          .toList();
    }
    JsonNode type = described.get("type");
    return type.isArray()
        ? type.valueStream().map(JsonNode::asString).toList()
        : List.of(type.asString());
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
          .containsExactlyInAnyOrder("name", "nickname", "jspecify", "custom", "age");
      assertThat(required(profile)).containsExactlyInAnyOrder("name", "custom", "age");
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
    void json_property_is_required_false_fails_startup_naming_the_fix() {
      ToolSignature sig = signature("optedOut");

      assertThatThrownBy(() -> generator.inputSchema(sig))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("component 'gust' of " + OptedOut.class.getName())
          .hasMessageContaining("@JsonProperty(isRequired = FALSE)")
          .hasMessageContaining("declare it Optional or @Nullable instead");
    }

    @Test
    void json_property_is_required_false_on_a_result_fails_startup_naming_the_fix() {
      ToolSignature sig = signature("optedOutResult");

      assertThatThrownBy(() -> generator.outputSchema(sig))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("component 'gust' of " + OptedOut.class.getName())
          .hasMessageContaining("declare it Optional or @Nullable instead");
    }

    @Test
    void json_property_is_required_true_fails_startup_naming_the_fix() {
      ToolSignature sig = signature("optedIn");

      assertThatThrownBy(() -> generator.inputSchema(sig))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("component 'direction' of " + OptedIn.class.getName())
          .hasMessageContaining("@JsonProperty(isRequired = TRUE)")
          .hasMessageContaining("declare it Optional or @Nullable instead");
    }

    @Test
    void json_property_required_true_fails_startup_naming_the_fix() {
      ToolSignature sig = signature("forced");

      assertThatThrownBy(() -> generator.inputSchema(sig))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("component 'wind' of " + Forced.class.getName())
          .hasMessageContaining("@JsonProperty(required = true)")
          .hasMessageContaining("declare it Optional or @Nullable instead");
    }

    @Test
    void json_property_is_required_on_an_optional_fails_startup_naming_the_fix() {
      ToolSignature sig = signature("optionalForced");

      assertThatThrownBy(() -> generator.inputSchema(sig))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("component 'wind' of " + OptionalForced.class.getName())
          .hasMessageContaining("@JsonProperty(isRequired = TRUE)");
    }

    @Test
    void json_property_is_required_on_a_getter_fails_startup_naming_the_fix() {
      ToolSignature sig = signature("getterOptOut");

      assertThatThrownBy(() -> generator.inputSchema(sig))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("field 'gust' of " + GetterOptOut.class.getName())
          .hasMessageContaining("@JsonProperty(isRequired = FALSE)");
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
  class Known_nullables_match_by_type {

    @Test
    void a_jakarta_nullable_makes_a_field_optional_and_a_reference_nullable() {
      var schema = generator.inputSchema(signature(JakartaTools.class, "declared"));

      var declared = deref(schema, schema.at("/properties/declared"));
      assertThat(required(declared)).containsExactly("plain");
      assertThat(types(schema, declared.at("/properties/note"))).containsExactly("string", "null");
    }

    @Test
    void a_jakarta_nullable_parameter_is_optional_and_admits_null() {
      var schema = generator.inputSchema(signature(JakartaTools.class, "params"));

      assertThat(required(schema)).containsExactly("count");
      assertThat(types(schema, schema.at("/properties/home"))).containsExactly("object", "null");
    }

    @Test
    void an_unknown_annotation_named_nullable_leaves_the_field_required_and_non_null() {
      var schema = generator.outputSchema(signature("profile")).orElseThrow();

      var profile = deref(schema, schema);
      assertThat(required(profile)).contains("custom");
      assertThat(types(schema, profile.at("/properties/custom"))).containsExactly("string");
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
    void a_nullable_on_a_getter_and_on_a_setter_parameter_are_honoured() {
      var schema = input("child");

      var child = deref(schema, schema.at("/properties/child"));
      assertThat(child.get("properties").propertyNames())
          .containsExactlyInAnyOrder("gust", "note", "id", "extra", "maybe");
      assertThat(required(child)).containsExactlyInAnyOrder("id", "extra");
    }

    @Test
    void a_mixin_may_supply_the_nullable() {
      ObjectMapper mixedIn =
          JsonMapper.builder().addMixIn(Address.class, JakartaTools.AddressMixin.class).build();
      var schema = new ToolSchemaGenerator(mixedIn).inputSchema(signature("people"));

      var person = deref(schema, schema.at("/properties/person"));
      assertThat(required(person)).containsExactlyInAnyOrder("name", "address", "previous");
      var address = deref(schema, person.at("/properties/address"));
      assertThat(required(address)).containsExactlyInAnyOrder("street");
    }

    @Test
    void a_mixin_is_required_false_fails_startup_naming_the_fix() {
      ObjectMapper mixedIn =
          JsonMapper.builder().addMixIn(Person.class, OptingOutPersonMixin.class).build();
      ToolSchemaGenerator mixedInGenerator = new ToolSchemaGenerator(mixedIn);
      ToolSignature sig = signature("people");

      assertThatThrownBy(() -> mixedInGenerator.inputSchema(sig))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("component 'previous' of " + Person.class.getName())
          .hasMessageContaining("@JsonProperty(isRequired = FALSE)")
          .hasMessageContaining("declare it Optional or @Nullable instead");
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

  @Nested
  class Nullable_fields_accept_null {

    private final Maybe empty = new Maybe(Optional.empty(), null, Optional.empty(), null, null, 0);

    @Test
    void an_output_schema_types_optional_and_nullable_fields_as_nullable() {
      var schema = generator.outputSchema(signature("maybe")).orElseThrow();
      var maybe = deref(schema, schema);

      for (String name : List.of("nick", "alert", "boxed", "home", "work")) {
        assertThat(types(schema, maybe.at("/properties/" + name))).as(name).contains("null");
      }
      assertThat(types(schema, maybe.at("/properties/alert"))).containsExactly("string", "null");
      assertThat(types(schema, maybe.at("/properties/boxed"))).containsExactly("integer", "null");
      assertThat(types(schema, maybe.at("/properties/work"))).containsExactly("object", "null");
    }

    @Test
    void a_primitive_stays_non_null_and_required() {
      var schema = generator.outputSchema(signature("maybe")).orElseThrow();
      var maybe = deref(schema, schema);

      assertThat(types(schema, maybe.at("/properties/count"))).containsExactly("integer");
      assertThat(required(maybe)).containsExactlyInAnyOrder("count");
    }

    @Test
    void what_the_default_mapper_writes_for_null_fields_validates_against_the_output_schema() {
      var schema = generator.outputSchema(signature("maybe")).orElseThrow();
      JsonNode written = mapper.valueToTree(empty);

      assertThat(written.get("alert").isNull()).isTrue();
      assertThat(written.get("work").isNull()).isTrue();
      assertThat(compiled(schema).apply(written)).isEmpty();
    }

    @Test
    void null_validates_at_every_depth() {
      var schema = generator.outputSchema(signature("outer")).orElseThrow();
      var inner = deref(schema, deref(schema, schema).at("/properties/inner"));

      assertThat(types(schema, inner.at("/properties/alert"))).containsExactly("string", "null");
      assertThat(compiled(schema).apply(mapper.valueToTree(new Outer(empty)))).isEmpty();
    }

    @Test
    void an_input_schema_accepts_null_for_optional_and_nullable_fields() {
      var schema = input("maybe");
      ObjectNode arguments = mapper.createObjectNode();
      arguments.set("maybe", mapper.valueToTree(empty));

      var maybe = deref(schema, schema.at("/properties/maybe"));
      assertThat(types(schema, maybe.at("/properties/alert"))).containsExactly("string", "null");
      assertThat(types(schema, maybe.at("/properties/work"))).containsExactly("object", "null");
      assertThat(types(schema, maybe.at("/properties/count"))).containsExactly("integer");
      assertThat(compiled(schema).apply(arguments)).isEmpty();
    }

    @Test
    void optional_int_long_and_double_are_typed_as_numbers_that_admit_null() {
      var schema = generator.outputSchema(signature("wide")).orElseThrow();
      var wide = deref(schema, schema);
      ObjectNode present = mapper.createObjectNode().put("big", 5).put("ratio", 1.5);
      ObjectNode absent = mapper.createObjectNode().putNull("big").putNull("ratio");

      assertThat(types(schema, wide.at("/properties/big"))).containsExactly("integer", "null");
      assertThat(types(schema, wide.at("/properties/ratio"))).containsExactly("number", "null");
      assertThat(compiled(schema).apply(present)).isEmpty();
      assertThat(compiled(schema).apply(absent)).isEmpty();
      assertThat(
              compiled(schema)
                  .apply(mapper.valueToTree(new Wide(OptionalLong.of(5), OptionalDouble.empty()))))
          .isEmpty();
    }

    @Test
    void an_optional_int_field_is_typed_as_an_integer_on_input() {
      var schema = input("inventory");

      var inventory = deref(schema, schema.at("/properties/inventory"));
      assertThat(types(schema, inventory.at("/properties/count")))
          .containsExactly("integer", "null");
    }

    @Test
    void optional_and_nullable_top_level_parameters_admit_null() {
      var schema = input("params");
      ObjectNode nulls = mapper.createObjectNode().put("count", 1);
      for (String name : List.of("nick", "alert", "home", "sky", "limit")) {
        nulls.putNull(name);
      }

      assertThat(types(schema, schema.at("/properties/nick"))).containsExactly("string", "null");
      assertThat(types(schema, schema.at("/properties/alert"))).containsExactly("string", "null");
      assertThat(types(schema, schema.at("/properties/limit"))).containsExactly("integer", "null");
      assertThat(types(schema, schema.at("/properties/home"))).containsExactly("object", "null");
      assertThat(schema.at("/properties/sky/anyOf").valueStream().map(JsonNode::toString))
          .containsExactly(
              "{\"type\":\"string\",\"enum\":[\"CLEAR\",\"CLOUDY\"]}", "{\"type\":\"null\"}");
      assertThat(types(schema, schema.at("/properties/count"))).containsExactly("integer");
      assertThat(required(schema)).containsExactly("count");
      assertThat(compiled(schema).apply(nulls)).isEmpty();
      nulls.putNull("count");
      assertThat(compiled(schema).apply(nulls)).isNotEmpty();
    }

    @Test
    void a_nullable_parameter_of_a_shared_type_is_any_of_its_reference_and_null() {
      var schema = input("shared");
      ObjectNode nulls = mapper.createObjectNode().putNull("home").putNull("work").putNull("any");

      assertThat(schema.at("/properties/home/anyOf").valueStream().map(JsonNode::toString))
          .containsExactly("{\"$ref\":\"#/$defs/Address\"}", "{\"type\":\"null\"}");
      assertThat(schema.at("/properties/any").has("type")).isFalse();
      assertThat(schema.at("/properties/any").has("anyOf")).isFalse();
      assertThat(compiled(schema).apply(nulls)).isEmpty();
    }

    @Test
    void a_nullable_enum_field_admits_null_and_its_constants_only() {
      var schema = generator.outputSchema(signature("weather")).orElseThrow();
      var validator = compiled(schema);

      assertThat(validator.apply(mapper.valueToTree(new Weather(null)))).isEmpty();
      assertThat(validator.apply(mapper.valueToTree(new Weather(Sky.CLEAR)))).isEmpty();
      assertThat(validator.apply(mapper.createObjectNode().put("sky", "FOGGY"))).isNotEmpty();
    }

    @Test
    void a_nullable_polymorphic_parameter_admits_null() {
      var schema = input("draw");
      ObjectNode circle = mapper.createObjectNode();
      circle.putObject("shape").put("kind", "circle").put("radius", 1.0);

      assertThat(schema.at("/properties/shape").has("$ref")).isFalse();
      assertThat(compiled(schema).apply(mapper.createObjectNode().putNull("shape"))).isEmpty();
      assertThat(compiled(schema).apply(circle)).isEmpty();
    }

    @Test
    void null_is_still_rejected_where_the_field_is_not_nullable() {
      var schema = generator.outputSchema(signature("maybe")).orElseThrow();
      ObjectNode written = mapper.valueToTree(empty);
      written.putNull("count");

      assertThat(compiled(schema).apply(written)).isNotEmpty();
    }
  }

  @Nested
  class Inclusion_values {

    private ToolSchemaGenerator under(JsonInclude.Include inclusion) {
      return new ToolSchemaGenerator(
          JsonMapper.builder()
              .changeDefaultPropertyInclusion(v -> v.withValueInclusion(inclusion))
              .build());
    }

    @ParameterizedTest
    @CsvSource({
      "ALWAYS, true, true",
      "USE_DEFAULTS, true, true",
      "NON_NULL, true, false",
      "NON_ABSENT, true, false",
      "NON_EMPTY, true, false",
      "NON_DEFAULT, false, false",
      "CUSTOM, false, false"
    })
    void each_inclusion_decides_what_an_output_requires(
        JsonInclude.Include inclusion, boolean primitive, boolean wrapper) {
      var output = under(inclusion).outputSchema(signature("kinds")).orElseThrow();

      var required = required(deref(output, output));
      assertThat(required.contains("primitive")).isEqualTo(primitive);
      assertThat(required.contains("wrapper")).isEqualTo(wrapper);
    }

    @Test
    void a_config_override_on_the_bean_class_beats_its_json_include_as_in_binding() {
      ObjectMapper overridden =
          JsonMapper.builder()
              .withConfigOverride(
                  Lean.class,
                  o -> o.setInclude(JsonInclude.Value.construct(JsonInclude.Include.ALWAYS, null)))
              .build();
      var output =
          new ToolSchemaGenerator(overridden).outputSchema(signature("lean")).orElseThrow();

      assertThat(overridden.writeValueAsString(new Lean(null, 1)))
          .isEqualTo("{\"a\":null,\"n\":1}");
      assertThat(required(deref(output, output))).containsExactlyInAnyOrder("a", "n");
    }

    @Test
    void a_config_override_on_the_property_type_applies_as_in_binding() {
      ObjectMapper overridden =
          JsonMapper.builder()
              .withConfigOverride(
                  String.class,
                  o ->
                      o.setInclude(JsonInclude.Value.construct(JsonInclude.Include.NON_NULL, null)))
              .build();
      var output =
          new ToolSchemaGenerator(overridden).outputSchema(signature("counted")).orElseThrow();

      assertThat(overridden.writeValueAsString(new Counted(null, 1))).isEqualTo("{\"count\":1}");
      assertThat(required(deref(output, output))).containsExactlyInAnyOrder("count");
    }
  }

  @Nested
  class Every_optional_kind {

    @Test
    void optional_long_and_optional_double_are_not_required() {
      var schema = input("wide");

      var wide = deref(schema, schema.at("/properties/wide"));
      assertThat(wide.get("properties").propertyNames()).containsExactlyInAnyOrder("big", "ratio");
      assertThat(required(wide)).isEmpty();
    }

    @Test
    void a_nullable_on_an_odd_cased_getter_is_honoured() {
      var schema = input("oddCased");

      var odd = deref(schema, schema.at("/properties/oddCased"));
      assertThat(odd.get("properties").propertyNames()).containsExactly("aField");
      assertThat(required(odd)).isEmpty();
      assertThat(
              JsonMapper.builder()
                  .build()
                  .isEnabled(MapperFeature.FIX_FIELD_NAME_UPPER_CASE_PREFIX))
          .isTrue();
    }
  }
}
