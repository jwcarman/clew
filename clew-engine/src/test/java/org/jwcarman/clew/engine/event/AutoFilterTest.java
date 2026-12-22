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
package org.jwcarman.clew.engine.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonFilter;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import jakarta.annotation.Nullable;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.engine.tool.ToolSchemaGenerator;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.ValueSerializer;
import tools.jackson.databind.annotation.JsonSerialize;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.ser.std.SimpleBeanPropertyFilter;
import tools.jackson.databind.ser.std.SimpleFilterProvider;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class AutoFilterTest {

  enum Severity {
    LOW,
    HIGH {
      @Override
      boolean pages() {
        return true;
      }
    };

    boolean pages() {
      return false;
    }
  }

  record Payload(
      String team, Severity severity, int count, Long total, UUID key, Optional<String> region) {}

  record ByTeam(String team) {}

  record BySeverity(Optional<Severity> severity) {}

  record ByNullableTeam(@Nullable String team) {}

  record ByTypeUseNullableTeam(@org.jspecify.annotations.Nullable String team) {}

  record ByTeamAndSeverity(String team, Optional<Severity> severity) {}

  record ByCountAndTotal(Integer count, long total) {}

  record ByKey(UUID key) {}

  record ByRegion(String region) {}

  record ByOptionalRegion(Optional<String> region) {}

  record ByOptionalNumbers(OptionalInt count, OptionalLong total) {}

  private static final UUID KEY = UUID.fromString("0b7cbd2c-6f0e-4c93-9f3b-3c0f5f0a1d11");

  private static final Payload EVENT =
      new Payload("payments", Severity.HIGH, 300, 5_000_000_000L, KEY, Optional.of("eu"));

  private static final Payload BLANK = new Payload(null, null, 0, null, null, Optional.empty());

  private final JsonMapper json = JsonMapper.builder().build();
  private final ToolSchemaGenerator schemas = new ToolSchemaGenerator(json);

  private AutoFilter filter(Class<?> payload, Class<?> input) {
    return filter(schemas, payload, input).orElseThrow();
  }

  private static Optional<AutoFilter> filter(
      ToolSchemaGenerator generator, Class<?> payload, Class<?> input) {
    return AutoFilter.of(
        payload, input, generator.argumentSchema(input), generator, "Event 'thing'");
  }

  private AutoFilter filter(Class<?> input) {
    return filter(Payload.class, input);
  }

  private boolean matches(Object input) {
    return filter(input.getClass()).matches(EVENT, input);
  }

  @Nested
  class Matching {

    @Test
    void no_input_has_no_filter() {
      assertThat(filter(schemas, Payload.class, Void.class)).isEmpty();
    }

    @Test
    void required_component_always_filters() {
      assertThat(matches(new ByTeam("payments"))).isTrue();
      assertThat(matches(new ByTeam("search"))).isFalse();
      assertThat(matches(new ByTeam(""))).isFalse();
    }

    @Test
    void a_null_in_a_required_component_matches_nothing() {
      assertThat(matches(new ByTeam(null))).isFalse();
      assertThat(filter(ByTeam.class).matches(BLANK, new ByTeam(null))).isFalse();
    }

    @Test
    void optional_component_filters_only_when_present() {
      assertThat(matches(new BySeverity(Optional.of(Severity.HIGH)))).isTrue();
      assertThat(matches(new BySeverity(Optional.of(Severity.LOW)))).isFalse();
      assertThat(matches(new BySeverity(Optional.empty()))).isTrue();
      assertThat(matches(new BySeverity(null))).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"severity\": null}"})
    void optional_component_read_from_json_without_a_value_matches_everything(String arguments) {
      BySeverity input = json.readValue(arguments, BySeverity.class);

      assertThat(matches(input)).isTrue();
      assertThat(filter(BySeverity.class).matches(BLANK, input)).isTrue();
    }

    @Test
    void nullable_component_filters_only_when_present() {
      assertThat(matches(new ByNullableTeam("search"))).isFalse();
      assertThat(matches(new ByNullableTeam(null))).isTrue();
      assertThat(matches(new ByTypeUseNullableTeam("search"))).isFalse();
      assertThat(matches(new ByTypeUseNullableTeam(null))).isTrue();
    }

    @Test
    void every_component_must_match() {
      Optional<Severity> high = Optional.of(Severity.HIGH);

      assertThat(matches(new ByTeamAndSeverity("payments", high))).isTrue();
      assertThat(matches(new ByTeamAndSeverity("search", high))).isFalse();
      assertThat(matches(new ByTeamAndSeverity("payments", Optional.of(Severity.LOW)))).isFalse();
      assertThat(matches(new ByTeamAndSeverity("payments", Optional.empty()))).isTrue();
    }

    @Test
    void optional_input_matches_plain_payload_component() {
      assertThat(matches(new ByOptionalNumbers(OptionalInt.of(300), OptionalLong.empty())))
          .isTrue();
      assertThat(matches(new ByOptionalNumbers(OptionalInt.empty(), OptionalLong.of(5)))).isFalse();
      assertThat(matches(new ByOptionalNumbers(OptionalInt.empty(), OptionalLong.empty())))
          .isTrue();
    }

    @Test
    void plain_or_optional_input_matches_optional_payload_component() {
      assertThat(matches(new ByRegion("eu"))).isTrue();
      assertThat(matches(new ByRegion("us"))).isFalse();
      assertThat(matches(new ByOptionalRegion(Optional.of("eu")))).isTrue();
      assertThat(matches(new ByOptionalRegion(Optional.of("us")))).isFalse();
    }

    @Test
    void an_empty_or_null_payload_value_never_equals_a_present_one() {
      assertThat(filter(ByRegion.class).matches(BLANK, new ByRegion("eu"))).isFalse();
      assertThat(filter(ByTeam.class).matches(BLANK, new ByTeam("payments"))).isFalse();
    }

    @Test
    void primitive_and_boxed_match() {
      assertThat(matches(new ByCountAndTotal(300, 5_000_000_000L))).isTrue();
      assertThat(matches(new ByCountAndTotal(301, 5_000_000_000L))).isFalse();
      assertThat(matches(new ByCountAndTotal(300, 5L))).isFalse();
    }

    @Test
    void enum_and_uuid_compare_by_value() {
      assertThat(matches(new BySeverity(Optional.of(Severity.valueOf("HIGH"))))).isTrue();
      assertThat(matches(new ByKey(UUID.fromString(KEY.toString())))).isTrue();
      assertThat(matches(new ByKey(new UUID(0, 0)))).isFalse();
    }

    record Scalars(
        boolean open, Boolean urgent, byte tiny, short small, BigInteger huge, Severity severity) {}

    @Test
    void every_comparable_type_is_accepted() {
      Scalars scalars =
          new Scalars(true, false, (byte) 1, (short) 2, BigInteger.TEN.pow(30), Severity.LOW);
      Scalars same =
          new Scalars(true, false, (byte) 1, (short) 2, BigInteger.TEN.pow(30), Severity.LOW);
      Scalars other =
          new Scalars(true, false, (byte) 1, (short) 2, BigInteger.TEN.pow(31), Severity.LOW);

      AutoFilter filter = filter(Scalars.class, Scalars.class);

      assertThat(filter.matches(scalars, same)).isTrue();
      assertThat(filter.matches(scalars, other)).isFalse();
    }
  }

  /** What is optional here is exactly what the input schema leaves out of {@code required}. */
  @Nested
  class Agreeing_with_the_input_schema {

    record NullableAccessor(String team) {
      @Override
      @Nullable
      public String team() {
        return team;
      }
    }

    record NullableCreator(String team) {
      @JsonCreator
      static NullableCreator of(@JsonProperty("team") @Nullable String team) {
        return new NullableCreator(team);
      }
    }

    interface NullableMixin {
      @Nullable
      String team();
    }

    /** The schema has only {@code team}, by its name there, and requires it or not. */
    private void assertAgrees(
        ToolSchemaGenerator generator, Object input, String name, boolean required) {
      ObjectNode schema = generator.argumentSchema(input.getClass());

      assertThat(generator.argumentNames(input.getClass())).isEqualTo(Map.of("team", name));
      assertThat(schema.path("properties").propertyNames()).containsExactly(name);
      assertThat(schema.path("required").valueStream().map(JsonNode::asString))
          .isEqualTo(required ? List.of(name) : List.of());
      AutoFilter filter = filter(generator, Payload.class, input.getClass()).orElseThrow();
      assertThat(filter.matches(EVENT, input)).isEqualTo(!required);
    }

    @Test
    void plain_component_is_required() {
      assertAgrees(schemas, new ByTeam(null), "team", true);
    }

    @Test
    void nullable_component_is_optional() {
      assertAgrees(schemas, new ByNullableTeam(null), "team", false);
      assertAgrees(schemas, new ByTypeUseNullableTeam(null), "team", false);
    }

    @Test
    void nullable_on_the_accessor_or_creator_parameter_is_optional() {
      assertAgrees(schemas, new NullableAccessor(null), "team", false);
      assertAgrees(schemas, new NullableCreator(null), "team", false);
    }

    @Test
    void nullable_on_a_mixin_is_optional() {
      JsonMapper mapper = JsonMapper.builder().addMixIn(ByTeam.class, NullableMixin.class).build();

      assertAgrees(new ToolSchemaGenerator(mapper), new ByTeam(null), "team", false);
    }

    @Test
    void a_renamed_component_is_compared_by_its_java_name() {
      JsonMapper mapper =
          JsonMapper.builder()
              .propertyNamingStrategy(PropertyNamingStrategies.UPPER_CAMEL_CASE)
              .build();

      assertAgrees(new ToolSchemaGenerator(mapper), new ByTeam(null), "Team", true);
    }

    record Ignoring(String team, @JsonIgnore String note) {}

    @Test
    void a_component_the_mapper_ignores_is_no_argument_and_no_filter() {
      Ignoring input = json.readValue("{\"team\": \"payments\"}", Ignoring.class);

      assertThat(schemas.argumentSchema(Ignoring.class).path("properties").size()).isEqualTo(1);
      assertThat(matches(input)).isTrue();
    }
  }

  @Nested
  class Startup_failures {

    record ByOwner(Optional<String> owner) {}

    record ByCountAsLong(long count) {}

    record Priced(BigDecimal price, double rate, Payload nested, OptionalDouble ratio) {}

    record ByPrice(BigDecimal price) {}

    record ByRate(double rate) {}

    record ByNested(Payload nested) {}

    record ByRatio(OptionalDouble ratio) {}

    private void assertRefused(Class<?> payload, Class<?> input, String message) {
      assertThatThrownBy(() -> filter(payload, input))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage(message);
    }

    private static String noTwin(String component, String type) {
      return ("Event 'thing': input component '%s' (%s) has no payload component of the same name"
              + " and type in %s; rename it, or add a ClewEventPredicate to define what it means")
          .formatted(component, type, Payload.class.getName());
    }

    private static String notComparable(String component, String type) {
      return ("Event 'thing': input component '%s' has type %s, which clew cannot compare by"
              + " equality; use String, boolean, an integral type, an enum or UUID, or add a"
              + " ClewEventPredicate")
          .formatted(component, type);
    }

    @Test
    void a_component_without_a_payload_twin_is_refused() {
      assertRefused(
          Payload.class, ByOwner.class, noTwin("owner", "java.util.Optional<java.lang.String>"));
    }

    @Test
    void a_component_whose_twin_has_another_type_is_refused() {
      assertRefused(Payload.class, ByCountAsLong.class, noTwin("count", "long"));
    }

    @Test
    void a_component_equality_is_not_safe_for_is_refused() {
      assertRefused(Priced.class, ByPrice.class, notComparable("price", "java.math.BigDecimal"));
      assertRefused(Priced.class, ByRate.class, notComparable("rate", "double"));
      assertRefused(Priced.class, ByNested.class, notComparable("nested", Payload.class.getName()));
      assertRefused(
          Priced.class, ByRatio.class, notComparable("ratio", "java.util.OptionalDouble"));
    }
  }

  @Nested
  class Payload_components_through_the_mapper {

    record Ignored(@JsonIgnore String team, String id) {}

    record WriteOnly(
        @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) String team, String id) {}

    record ReadOnly(@JsonProperty(access = JsonProperty.Access.READ_ONLY) String team, String id) {}

    record LeftOut(String team, String id) {
      @JsonCreator
      static LeftOut of(@JsonProperty("id") String id) {
        return new LeftOut(null, id);
      }
    }

    @JsonIgnoreProperties("team")
    record IgnoredByClass(String team, String id) {}

    /** Written as {@code crew}, read as {@code squad}. */
    record ReadByAnotherName(String team, String id) {
      @Override
      @JsonProperty("crew")
      public String team() {
        return team;
      }

      @JsonCreator
      static ReadByAnotherName of(
          @JsonProperty("squad") String team, @JsonProperty("id") String id) {
        return new ReadByAnotherName(team, id);
      }
    }

    /** The mapper writes the component by its creator's name too. */
    record RenamedByCreator(String team) {
      @JsonCreator
      static RenamedByCreator of(@JsonProperty("squad") String team) {
        return new RenamedByCreator(team);
      }
    }

    /** Written as {@code crew}, read as {@code squad} or {@code crew}. */
    record ReadByAlias(String team) {
      @JsonCreator
      static ReadByAlias of(@JsonProperty("squad") @JsonAlias("crew") String team) {
        return new ReadByAlias(team);
      }

      @Override
      @JsonProperty("crew")
      public String team() {
        return team;
      }
    }

    record Renamed(@JsonProperty("squad") String team, @JsonIgnore String id) {}

    record ByRenamedTeam(@JsonProperty("crew") String team) {}

    static Stream<Record> unreadable() {
      return Stream.of(
          new Ignored("payments", "1"),
          new WriteOnly("payments", "1"),
          new ReadOnly("payments", "1"),
          new LeftOut("payments", "1"),
          new IgnoredByClass("payments", "1"),
          new ReadByAnotherName("payments", "1"));
    }

    @ParameterizedTest
    @MethodSource("unreadable")
    void a_payload_component_that_is_not_written_and_read_back_is_refused(Record payload) {
      Class<?> type = payload.getClass();

      assertThat(roundTrip(json, payload)).isNotEqualTo(payload);
      assertThatThrownBy(() -> filter(type, ByTeam.class))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage(
              ("Event 'thing': input component 'team' is compared with a component of %s that the"
                      + " application's JsonMapper does not both write and read back, so its value would"
                      + " be lost; let the mapper write and read the component, or add a"
                      + " ClewEventPredicate")
                  .formatted(type.getName()));
    }

    record ByHidden(int hidden) {}

    record Shown(int hidden) {}

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME)
    record Typed(int hidden) {}

    @JsonFilter("brief")
    record Filtered(String name, int hidden) {}

    @JsonFilter("brief")
    record FilteredBoxed(String name, Integer hidden) {}

    @JsonSerialize(using = NameOnly.class)
    record OwnSerializer(String name, int hidden) {}

    record RegisteredSerializer(String name, int hidden) {}

    /** Writes only a name, whatever else the record has. */
    static final class NameOnly extends ValueSerializer<Record> {
      @Override
      public void serialize(Record value, JsonGenerator json, SerializationContext context) {
        json.writeStartObject();
        json.writeStringProperty("name", "n");
        json.writeEndObject();
      }
    }

    private static JsonMapper.Builder hiding() {
      return JsonMapper.builder()
          .filterProvider(
              new SimpleFilterProvider()
                  .addFilter("brief", SimpleBeanPropertyFilter.serializeAllExcept("hidden")))
          .addModule(new SimpleModule().addSerializer(RegisteredSerializer.class, new NameOnly()));
    }

    /** An omitted 7 would read as 0, and a subscriber with 0 would get the event. */
    @ParameterizedTest
    @ValueSource(classes = {Filtered.class, OwnSerializer.class, RegisteredSerializer.class})
    void a_primitive_that_the_type_may_leave_out_is_refused(Class<?> type) {
      ToolSchemaGenerator generator = new ToolSchemaGenerator(hiding().build());

      assertThatThrownBy(() -> filter(generator, type, ByHidden.class))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage(
              ("Event 'thing': input component 'hidden' is compared with a primitive component of"
                      + " %s, which has a serializer of its own or a @JsonFilter; if that leaves the"
                      + " component out, it reads back as 0 or false, which clew cannot tell from a"
                      + " published value; add a ClewEventPredicate")
                  .formatted(type.getName()));
    }

    @ParameterizedTest
    @ValueSource(classes = {Shown.class, Typed.class, FilteredBoxed.class})
    void a_component_that_reads_back_as_published_or_null_is_accepted(Class<?> type) {
      JsonMapper mapper =
          hiding()
              .changeDefaultPropertyInclusion(
                  value -> value.withValueInclusion(JsonInclude.Include.NON_DEFAULT))
              .build();
      JsonMapper wrapping = hiding().enable(SerializationFeature.WRAP_ROOT_VALUE).build();

      assertThat(filter(new ToolSchemaGenerator(mapper), type, ByHidden.class)).isPresent();
      assertThat(filter(new ToolSchemaGenerator(wrapping), type, ByHidden.class)).isPresent();
    }

    @Test
    void a_component_the_filter_does_not_use_may_be_ignored() {
      assertRoundTripMatches(
          json, new Renamed("payments", "1"), "{\"team\": \"payments\"}", ByTeam.class);
    }

    @Test
    void a_rename_on_either_side_keeps_matching() {
      Payload payload = new Payload("payments", Severity.LOW, 1, 2L, KEY, Optional.empty());

      assertRoundTripMatches(json, payload, "{\"crew\": \"payments\"}", ByRenamedTeam.class);
      assertRoundTripMatches(
          json, new Renamed("payments", "1"), "{\"crew\": \"payments\"}", ByRenamedTeam.class);
    }

    @Test
    void a_component_read_by_the_name_it_is_written_with_keeps_matching() {
      String arguments = "{\"team\": \"payments\"}";

      assertRoundTripMatches(json, new RenamedByCreator("payments"), arguments, ByTeam.class);
      assertRoundTripMatches(json, new ReadByAlias("payments"), arguments, ByTeam.class);
    }

    @Test
    void a_naming_strategy_keeps_matching() {
      JsonMapper mapper =
          JsonMapper.builder()
              .propertyNamingStrategy(PropertyNamingStrategies.UPPER_CAMEL_CASE)
              .build();

      assertRoundTripMatches(
          mapper, new ByTeam("payments"), "{\"Team\": \"payments\"}", ByTeam.class);
    }

    private void assertRoundTripMatches(
        JsonMapper mapper, Record payload, String arguments, Class<?> input) {
      AutoFilter filter =
          filter(new ToolSchemaGenerator(mapper), payload.getClass(), input).orElseThrow();
      String others = arguments.replace("payments", "search");

      assertThat(filter.matches(roundTrip(mapper, payload), mapper.readValue(arguments, input)))
          .isTrue();
      assertThat(filter.matches(roundTrip(mapper, payload), mapper.readValue(others, input)))
          .isFalse();
    }

    private static Object roundTrip(JsonMapper mapper, Record payload) {
      return mapper.readValue(mapper.writeValueAsString(payload), payload.getClass());
    }
  }

  @Nested
  class A_failing_accessor {

    record Failing(String team) {
      @Override
      public String team() {
        throw new UnsupportedOperationException(team);
      }
    }

    record Broken(String team) {
      @Override
      public String team() {
        throw new AssertionError(team);
      }
    }

    @Test
    void throws_its_own_exception() {
      AutoFilter filter = filter(ByTeam.class, Failing.class);
      ByTeam payload = new ByTeam("payments");
      Failing input = new Failing("why");

      assertThatThrownBy(() -> filter.matches(payload, input))
          .isExactlyInstanceOf(UnsupportedOperationException.class)
          .hasMessage("why");
    }

    @Test
    void throws_its_own_error() {
      AutoFilter filter = filter(ByTeam.class, Broken.class);
      ByTeam payload = new ByTeam("payments");
      Broken input = new Broken("why");

      assertThatThrownBy(() -> filter.matches(payload, input))
          .isExactlyInstanceOf(AssertionError.class)
          .hasMessage("why");
    }
  }
}
