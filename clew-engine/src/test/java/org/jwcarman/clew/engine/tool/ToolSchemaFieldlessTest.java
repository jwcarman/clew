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
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.fasterxml.jackson.annotation.JsonValue;
import io.swagger.v3.oas.annotations.media.Schema;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.engine.handler.AnnotationText;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.annotation.JsonDeserialize;
import tools.jackson.databind.annotation.JsonPOJOBuilder;
import tools.jackson.databind.json.JsonMapper;

/**
 * clew's own rules hold for a property that the mapper reads to a setter, a creator parameter or a
 * builder and that has no field of its name, as they do for one with a field.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ToolSchemaFieldlessTest {

  /** Holds what each type below is given, under a name that is not the property's. */
  public static class Holder {
    String held = "";
  }

  public static class DescribedGetter extends Holder {
    @Schema(title = "A ${what}", description = "The ${what}")
    public String getCity() {
      return held;
    }

    public void setCity(String city) {
      held = city;
    }
  }

  public static class DescribedSetter extends Holder {
    public void setCity(@Schema(title = "A ${what}", description = "The ${what}") String city) {
      held = city;
    }
  }

  public static class DescribedCreator extends Holder {
    @JsonCreator
    public DescribedCreator(
        @JsonProperty("city") @Schema(title = "A ${what}", description = "The ${what}")
            String city) {
      held = city;
    }
  }

  public static class DescribedBoth extends Holder {
    @Schema(title = "Unused ${what}", description = "Unused ${what}")
    public String getCity() {
      return held;
    }

    public void setCity(@Schema(title = "A ${what}", description = "The ${what}") String city) {
      held = city;
    }
  }

  public static class Unresolvable extends Holder {
    public void setCity(@Schema(description = "The ${missing}") String city) {
      held = city;
    }
  }

  public static class BareSetter extends Holder {
    public void setCity(String city) {
      held = city;
    }
  }

  public static class BareCreator extends Holder {
    @JsonCreator
    public BareCreator(@JsonProperty("city") String city) {
      held = city;
    }
  }

  /**
   * The mapper reads the city to the constructor, so what the setter says never reaches a model.
   */
  public static class DescribedOnUnusedSetter extends Holder {
    @JsonCreator
    public DescribedOnUnusedSetter(@JsonProperty("city") String city) {
      held = city;
    }

    public void setCity(@Schema(description = "The city") String city) {
      held = city;
    }
  }

  public static class ModeOnGetter extends Holder {
    @Schema(description = "The city", requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    public String getCity() {
      return held;
    }

    public void setCity(String city) {
      held = city;
    }
  }

  public static class ForcedCreator extends Holder {
    @JsonCreator
    public ForcedCreator(
        @JsonProperty(value = "city", required = true) @Schema(description = "The city")
            String city) {
      held = city;
    }
  }

  public static class ForcedSetter extends Holder {
    @JsonProperty(required = true)
    public void setCity(@Schema(description = "The city") String city) {
      held = city;
    }
  }

  public static class NullablePrimitive extends Holder {
    public void setMiles(@Schema(description = "The miles") @Nullable int miles) {
      held = String.valueOf(miles);
    }
  }

  @JsonDeserialize(builder = DescribedBuilder.Builder.class)
  public static class DescribedBuilder extends Holder {

    public static class Builder extends Holder {
      public Builder withCity(
          @Schema(title = "A ${what}", description = "The ${what}") String city) {
        held = city;
        return this;
      }

      public DescribedBuilder build() {
        DescribedBuilder place = new DescribedBuilder();
        place.held = held;
        return place;
      }
    }
  }

  @JsonDeserialize(builder = BareBuilder.Builder.class)
  public static class BareBuilder extends Holder {

    public static class Builder extends Holder {
      public Builder withCity(String city) {
        held = city;
        return this;
      }

      public BareBuilder build() {
        BareBuilder place = new BareBuilder();
        place.held = held;
        return place;
      }
    }
  }

  @JsonDeserialize(builder = BareFluentBuilder.Builder.class)
  public static class BareFluentBuilder extends Holder {

    @JsonPOJOBuilder(withPrefix = "")
    public static class Builder extends Holder {
      public Builder city(String city) {
        held = city;
        return this;
      }

      public BareFluentBuilder build() {
        BareFluentBuilder place = new BareFluentBuilder();
        place.held = held;
        return place;
      }
    }
  }

  @JsonDeserialize(builder = ForcedBuilder.Builder.class)
  public static class ForcedBuilder extends Holder {

    public static class Builder extends Holder {
      @JsonProperty(required = true)
      public Builder withCity(@Schema(description = "The city") String city) {
        held = city;
        return this;
      }

      public ForcedBuilder build() {
        ForcedBuilder place = new ForcedBuilder();
        place.held = held;
        return place;
      }
    }
  }

  /** As most builders are: with a field of the property's name, which no schema describes. */
  @JsonDeserialize(builder = BareBuilderWithField.Builder.class)
  public static class BareBuilderWithField extends Holder {

    public static class Builder {
      private String city;

      public Builder withCity(String city) {
        this.city = city;
        return this;
      }

      public BareBuilderWithField build() {
        BareBuilderWithField place = new BareBuilderWithField();
        place.held = String.valueOf(city);
        return place;
      }
    }
  }

  @JsonDeserialize(builder = NullablePrimitiveBuilder.Builder.class)
  public static class NullablePrimitiveBuilder extends Holder {

    public static class Builder {
      private int city;

      public Builder withCity(@Schema(description = "The city") @Nullable int city) {
        this.city = city;
        return this;
      }

      public NullablePrimitiveBuilder build() {
        NullablePrimitiveBuilder place = new NullablePrimitiveBuilder();
        place.held = String.valueOf(city);
        return place;
      }
    }
  }

  @JsonDeserialize(builder = BuilderOfDescribedField.Builder.class)
  public static class BuilderOfDescribedField {
    @Schema(description = "The ${what}")
    private String city;

    public String getCity() {
      return city;
    }

    public static class Builder {
      private String city;

      public Builder withCity(String city) {
        this.city = city;
        return this;
      }

      public BuilderOfDescribedField build() {
        BuilderOfDescribedField place = new BuilderOfDescribedField();
        place.city = city;
        return place;
      }
    }
  }

  @Schema(description = "A town")
  public record Town(@Schema(description = "The name") String name) {}

  public static class BareSetterOfDescribedType extends Holder {
    public void setCity(Town city) {
      held = city.name();
    }
  }

  /** The mapper and the generator pass a transient field over, so only the setter counts. */
  public static class BareSetterOfTransientField {
    private transient String city = "";

    public void setCity(String city) {
      this.city = city;
    }

    public String shout() {
      return city.toUpperCase(Locale.ROOT);
    }
  }

  public enum Sky {
    CLEAR,
    CLOUDY
  }

  public record DescribedOptional(
      @Schema(title = "A ${what}", description = "The ${what}") Optional<Sky> city) {}

  /** Bound from the string itself, so it has no property for a model to fill in. */
  public static class Code extends Holder {
    @JsonCreator
    public Code(String code) {
      held = code;
    }

    @JsonValue
    public String getCode() {
      return held;
    }
  }

  public static class Unwrapped extends Holder {
    @JsonUnwrapped
    public void setPlace(DescribedSetter place) {
      held = place.held;
    }
  }

  public interface Tools {
    @ClewTool(name = "code", description = "d")
    void code(@Schema(description = "p") Code place);

    @ClewTool(name = "unwrapped", description = "d")
    void unwrapped(@Schema(description = "p") Unwrapped place);

    @ClewTool(name = "describedGetter", description = "d")
    void describedGetter(@Schema(description = "p") DescribedGetter place);

    @ClewTool(name = "describedSetter", description = "d")
    void describedSetter(@Schema(description = "p") DescribedSetter place);

    @ClewTool(name = "describedCreator", description = "d")
    void describedCreator(@Schema(description = "p") DescribedCreator place);

    @ClewTool(name = "describedBoth", description = "d")
    void describedBoth(@Schema(description = "p") DescribedBoth place);

    @ClewTool(name = "unresolvable", description = "d")
    void unresolvable(@Schema(description = "p") Unresolvable place);

    @ClewTool(name = "bareSetter", description = "d")
    void bareSetter(@Schema(description = "p") BareSetter place);

    @ClewTool(name = "bareCreator", description = "d")
    void bareCreator(@Schema(description = "p") BareCreator place);

    @ClewTool(name = "describedOnUnusedSetter", description = "d")
    void describedOnUnusedSetter(@Schema(description = "p") DescribedOnUnusedSetter place);

    @ClewTool(name = "modeOnGetter", description = "d")
    void modeOnGetter(@Schema(description = "p") ModeOnGetter place);

    @ClewTool(name = "forcedCreator", description = "d")
    void forcedCreator(@Schema(description = "p") ForcedCreator place);

    @ClewTool(name = "forcedSetter", description = "d")
    void forcedSetter(@Schema(description = "p") ForcedSetter place);

    @ClewTool(name = "describedBuilder", description = "d")
    void describedBuilder(@Schema(description = "p") DescribedBuilder place);

    @ClewTool(name = "bareBuilder", description = "d")
    void bareBuilder(@Schema(description = "p") BareBuilder place);

    @ClewTool(name = "bareFluentBuilder", description = "d")
    void bareFluentBuilder(@Schema(description = "p") BareFluentBuilder place);

    @ClewTool(name = "forcedBuilder", description = "d")
    void forcedBuilder(@Schema(description = "p") ForcedBuilder place);

    @ClewTool(name = "nullablePrimitive", description = "d")
    void nullablePrimitive(@Schema(description = "p") NullablePrimitive place);

    @ClewTool(name = "bareBuilderWithField", description = "d")
    void bareBuilderWithField(@Schema(description = "p") BareBuilderWithField place);

    @ClewTool(name = "nullablePrimitiveBuilder", description = "d")
    void nullablePrimitiveBuilder(@Schema(description = "p") NullablePrimitiveBuilder place);

    @ClewTool(name = "builderOfDescribedField", description = "d")
    void builderOfDescribedField(@Schema(description = "p") BuilderOfDescribedField place);

    @ClewTool(name = "bareSetterOfDescribedType", description = "d")
    void bareSetterOfDescribedType(@Schema(description = "p") BareSetterOfDescribedType place);

    @ClewTool(name = "bareSetterOfTransientField", description = "d")
    void bareSetterOfTransientField(@Schema(description = "p") BareSetterOfTransientField place);

    @ClewTool(name = "describedOptional", description = "d")
    void describedOptional(@Schema(description = "p") DescribedOptional place);

    /** A tool that looks like a setter: its parameter is an argument, not a property. */
    @ClewTool(name = "setPlace", description = "d")
    void setPlace(@Schema(title = "A ${what}", description = "The ${what}") String place);

    /** As {@link #setPlace(String)}, so the class as a bean has two setters for one property. */
    @ClewTool(name = "setPlaceById", description = "d")
    void setPlace(@Schema(description = "The id") Integer place);
  }

  private static final AnnotationText TEXT =
      raw -> {
        if (raw.contains("${missing}")) {
          throw new IllegalArgumentException("no value for missing");
        }
        return raw.replace("${what}", "city");
      };

  private final ToolSchemaGenerator generator =
      new ToolSchemaGenerator(JsonMapper.builder().build(), TEXT);

  private static ToolSignature signature(String tool) {
    Method method =
        Arrays.stream(Tools.class.getDeclaredMethods())
            .filter(m -> m.isAnnotationPresent(ClewTool.class))
            .filter(m -> m.getAnnotation(ClewTool.class).name().equals(tool))
            .findFirst()
            .orElseThrow();
    return ToolSignature.of(method, Tools.class, TEXT);
  }

  private JsonNode city(String tool) {
    return generator.inputSchema(signature(tool)).at("/properties/place/properties/city");
  }

  private void assertCityIsResolved(String tool) {
    JsonNode city = city(tool);
    assertThat(city.path("title").asString()).isEqualTo("A city");
    assertThat(city.path("description").asString()).isEqualTo("The city");
  }

  @Nested
  class Placeholders_are_resolved {

    @Test
    void on_a_getter() {
      assertCityIsResolved("describedGetter");
    }

    @Test
    void on_a_setter_parameter() {
      assertCityIsResolved("describedSetter");
    }

    @Test
    void on_a_creator_parameter() {
      assertCityIsResolved("describedCreator");
    }

    @Test
    void on_the_parameter_of_a_builder_method() {
      assertCityIsResolved("describedBuilder");
    }

    @Test
    void on_the_parameter_when_the_getter_has_a_text_too() {
      assertCityIsResolved("describedBoth");
    }

    @Test
    void on_an_optional_property() {
      assertCityIsResolved("describedOptional");
      assertThat(city("describedOptional").toString()).doesNotContain("${what}");
    }

    @Test
    void on_the_field_of_a_type_read_with_a_builder() {
      assertThat(city("builderOfDescribedField").path("description").asString())
          .isEqualTo("The city");
    }

    @Test
    void or_startup_fails_naming_the_setter() {
      ToolSignature unresolvable = signature("unresolvable");

      assertThatThrownBy(() -> generator.inputSchema(unresolvable))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(Unresolvable.class.getName())
          .hasMessageContaining("@Schema description on 'setCity'")
          .hasMessageContaining("no value for missing");
    }
  }

  @Nested
  class A_description_is_required {

    @Test
    void of_a_property_read_by_a_setter() {
      ToolSignature bare = signature("bareSetter");

      assertThatThrownBy(() -> generator.inputSchema(bare))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith(bare.subject())
          .hasMessageEndingWith(
              "add @Schema(description = \"…\") to the parameter that sets city of class"
                  + " BareSetter");
    }

    @Test
    void of_a_property_read_by_a_creator() {
      ToolSignature bare = signature("bareCreator");

      assertThatThrownBy(() -> generator.inputSchema(bare))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageEndingWith("to the parameter that sets city of class BareCreator");
    }

    @Test
    void of_a_property_read_by_a_builder() {
      ToolSignature bare = signature("bareBuilder");

      assertThatThrownBy(() -> generator.inputSchema(bare))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith(bare.subject())
          .hasMessageEndingWith("to the parameter that sets city of class Builder");
    }

    @Test
    void of_a_property_read_by_a_builder_with_a_prefix_of_its_own() {
      ToolSignature bare = signature("bareFluentBuilder");

      assertThatThrownBy(() -> generator.inputSchema(bare))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageEndingWith("to the parameter that sets city of class Builder");
    }

    @ParameterizedTest
    @CsvSource({
      "bareBuilderWithField, Builder",
      "bareSetterOfDescribedType, BareSetterOfDescribedType",
      "bareSetterOfTransientField, BareSetterOfTransientField"
    })
    void whatever_field_or_type_the_property_has(String tool, String owner) {
      ToolSignature bare = signature(tool);

      assertThatThrownBy(() -> generator.inputSchema(bare))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageEndingWith("to the parameter that sets city of class " + owner);
    }

    @Test
    void where_the_mapper_reads_it_not_on_a_setter_it_does_not_use() {
      ToolSignature unused = signature("describedOnUnusedSetter");

      assertThatThrownBy(() -> generator.inputSchema(unused))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageEndingWith("to the parameter that sets city of class DescribedOnUnusedSetter");
    }

    @Test
    void but_not_when_the_type_is_only_elicited() {
      assertThat(generator.argumentSchema(BareSetter.class).at("/properties").propertyNames())
          .containsExactly("city");
    }
  }

  @Nested
  class The_java_type_alone_decides_what_is_optional {

    @Test
    void so_a_required_mode_on_the_getter_is_refused() {
      assertRefused("modeOnGetter", "@Schema(requiredMode = NOT_REQUIRED)");
    }

    @Test
    void so_a_required_json_property_on_the_creator_parameter_is_refused() {
      assertRefused("forcedCreator", "@JsonProperty(required = true)");
    }

    @Test
    void so_a_required_json_property_on_the_setter_is_refused() {
      assertRefused("forcedSetter", "@JsonProperty(required = true)");
    }

    @Test
    void so_a_required_json_property_on_a_builder_method_is_refused() {
      ToolSignature forced = signature("forcedBuilder");

      assertThatThrownBy(() -> generator.inputSchema(forced))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(ForcedBuilder.Builder.class.getName())
          .hasMessageContaining("@JsonProperty(required = true)");
    }

    @Test
    void so_a_nullable_primitive_on_a_builder_method_is_refused() {
      ToolSignature nullable = signature("nullablePrimitiveBuilder");

      assertThatThrownBy(() -> generator.inputSchema(nullable))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(NullablePrimitiveBuilder.Builder.class.getName())
          .hasMessageContaining("is a primitive but carries @Nullable");
    }

    private void assertRefused(String tool, String attribute) {
      ToolSignature refused = signature(tool);

      assertThatThrownBy(() -> generator.inputSchema(refused))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("property 'city' of")
          .hasMessageContaining(attribute)
          .hasMessageContaining("declare it Optional or @Nullable instead");
    }
  }

  @Test
  void a_nullable_primitive_is_refused() {
    ToolSignature primitive = signature("nullablePrimitive");

    assertThatThrownBy(() -> generator.inputSchema(primitive))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("property 'miles' of")
        .hasMessageContaining("is a primitive but carries @Nullable");
  }

  @Test
  void a_tool_that_looks_like_a_setter_is_not_a_property() {
    JsonNode place = generator.inputSchema(signature("setPlace")).at("/properties/place");

    assertThat(place.path("title").asString()).isEqualTo("A city");
    assertThat(place.path("description").asString()).isEqualTo("The city");
  }

  @Test
  void a_type_bound_from_a_single_value_has_no_property_to_describe() {
    JsonNode place = generator.inputSchema(signature("code")).at("/properties/place");

    assertThat(place.path("type").asString()).isEqualTo("string");
  }

  @Test
  void an_unwrapped_property_needs_no_description_since_the_ones_in_its_place_have_theirs() {
    assertCityIsResolved("unwrapped");
  }
}
