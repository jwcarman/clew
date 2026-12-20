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

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonValue;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.Month;
import java.time.MonthDay;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.Period;
import java.time.Year;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.jwcarman.clew.api.ClewTool;
import org.jwcarman.clew.engine.RecordingSink;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.TestReplays;
import org.jwcarman.clew.engine.dispatch.MethodHandler;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.handler.ExceptionTranslators;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.internal.SchemaValidator;
import org.jwcarman.clew.model.server.ProtocolVersion;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Validation must never refuse a call that binding would take: for every type a tool parameter may
 * have, the value the binding mapper writes passes the generated input schema, and the call binds
 * it back to an equal value.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ToolSchemaRoundTripTest {

  private static final RequestContext CTX =
      RequestContext.of(
          new RequestMeta(ProtocolVersion.CURRENT, JsonNodeFactory.instance.objectNode(), null));

  private static final String VALUE = "value";

  enum Color {
    RED,
    GREEN
  }

  enum Coded {
    ONE("one"),
    TWO("two");

    private final String code;

    Coded(String code) {
      this.code = code;
    }

    @JsonValue
    public String code() {
      return code;
    }
  }

  enum Renamed {
    @JsonProperty("first")
    FIRST,
    @JsonProperty("second")
    SECOND
  }

  enum Numbered {
    LOW(1),
    HIGH(2);

    private final int level;

    Numbered(int level) {
      this.level = level;
    }

    @JsonValue
    public int level() {
      return level;
    }
  }

  record Address(String street, int number) {}

  record Person(
      String name,
      Address address,
      List<Address> previous,
      @Nullable String nickname,
      Optional<Integer> age,
      Map<String, Address> homes,
      Color color) {}

  record Numbers(
      boolean flag,
      byte tiny,
      short small,
      int count,
      long big,
      float ratio,
      double precise,
      char letter,
      Boolean boxedFlag,
      Byte boxedTiny,
      Short boxedSmall,
      Integer boxedCount,
      Long boxedBig,
      Float boxedRatio,
      Double boxedPrecise,
      Character boxedLetter,
      BigDecimal amount,
      BigInteger huge) {}

  record Scalars(
      UUID id,
      URI link,
      LocalDate day,
      LocalTime time,
      LocalDateTime local,
      Instant at,
      OffsetDateTime offset,
      Duration length,
      Coded coded,
      Renamed renamed) {}

  record Containers(
      Set<String> tags,
      int[] numbers,
      String[] words,
      List<List<Integer>> grid,
      Map<String, Integer> counts,
      Optional<Person> owner,
      OptionalInt maybeCount,
      OptionalLong maybeBig,
      OptionalDouble maybeRatio) {}

  /** A JavaBean argument, bound through its setters. */
  public static class Bean {
    private String label;
    private List<Integer> values;

    public String getLabel() {
      return label;
    }

    public void setLabel(String label) {
      this.label = label;
    }

    public List<Integer> getValues() {
      return values;
    }

    public void setValues(List<Integer> values) {
      this.values = values;
    }

    @Override
    public boolean equals(Object other) {
      return other instanceof Bean bean
          && Objects.equals(label, bean.label)
          && Objects.equals(values, bean.values);
    }

    @Override
    public int hashCode() {
      return Objects.hash(label, values);
    }
  }

  /** One tool per parameter type; each records the value it was bound with. */
  public static class Tools {
    private Object seen;

    private String saw(Object value) {
      seen = value;
      return "ok";
    }

    @ClewTool
    public String primitiveBoolean(boolean value) {
      return saw(value);
    }

    @ClewTool
    public String primitiveByte(byte value) {
      return saw(value);
    }

    @ClewTool
    public String primitiveShort(short value) {
      return saw(value);
    }

    @ClewTool
    public String primitiveInt(int value) {
      return saw(value);
    }

    @ClewTool
    public String primitiveLong(long value) {
      return saw(value);
    }

    @ClewTool
    public String primitiveFloat(float value) {
      return saw(value);
    }

    @ClewTool
    public String primitiveDouble(double value) {
      return saw(value);
    }

    @ClewTool
    public String primitiveChar(char value) {
      return saw(value);
    }

    @ClewTool
    public String boxedInteger(Integer value) {
      return saw(value);
    }

    @ClewTool
    public String boxedDouble(Double value) {
      return saw(value);
    }

    @ClewTool
    public String boxedBoolean(Boolean value) {
      return saw(value);
    }

    @ClewTool
    public String string(String value) {
      return saw(value);
    }

    @ClewTool
    public String color(Color value) {
      return saw(value);
    }

    @ClewTool
    public String coded(Coded value) {
      return saw(value);
    }

    @ClewTool
    public String renamed(Renamed value) {
      return saw(value);
    }

    @ClewTool
    public String bigDecimal(BigDecimal value) {
      return saw(value);
    }

    @ClewTool
    public String bigInteger(BigInteger value) {
      return saw(value);
    }

    @ClewTool
    public String uuid(UUID value) {
      return saw(value);
    }

    @ClewTool
    public String uri(URI value) {
      return saw(value);
    }

    @ClewTool
    public String localDate(LocalDate value) {
      return saw(value);
    }

    @ClewTool
    public String localTime(LocalTime value) {
      return saw(value);
    }

    @ClewTool
    public String localDateTime(LocalDateTime value) {
      return saw(value);
    }

    @ClewTool
    public String instant(Instant value) {
      return saw(value);
    }

    @ClewTool
    public String offsetDateTime(OffsetDateTime value) {
      return saw(value);
    }

    @ClewTool
    public String duration(Duration value) {
      return saw(value);
    }

    @ClewTool
    public String address(Address value) {
      return saw(value);
    }

    @ClewTool
    public String person(Person value) {
      return saw(value);
    }

    @ClewTool
    public String numbers(Numbers value) {
      return saw(value);
    }

    @ClewTool
    public String scalars(Scalars value) {
      return saw(value);
    }

    @ClewTool
    public String containers(Containers value) {
      return saw(value);
    }

    @ClewTool
    public String bean(Bean value) {
      return saw(value);
    }

    @ClewTool
    public String stringList(List<String> value) {
      return saw(value);
    }

    @ClewTool
    public String integerSet(Set<Integer> value) {
      return saw(value);
    }

    @ClewTool
    public String addressList(List<Address> value) {
      return saw(value);
    }

    @ClewTool
    public String intArray(int[] value) {
      return saw(value);
    }

    @ClewTool
    public String stringArray(String[] value) {
      return saw(value);
    }

    @ClewTool
    public String addressArray(Address[] value) {
      return saw(value);
    }

    @ClewTool
    public String stringMap(Map<String, String> value) {
      return saw(value);
    }

    @ClewTool
    public String addressMap(Map<String, Address> value) {
      return saw(value);
    }

    @ClewTool
    public String optionalString(Optional<String> value) {
      return saw(value);
    }

    @ClewTool
    public String optionalAddress(Optional<Address> value) {
      return saw(value);
    }

    @ClewTool
    public String optionalInt(OptionalInt value) {
      return saw(value);
    }

    @ClewTool
    public String optionalLong(OptionalLong value) {
      return saw(value);
    }

    @ClewTool
    public String optionalDouble(OptionalDouble value) {
      return saw(value);
    }

    @ClewTool
    public String nullableString(@Nullable String value) {
      return saw(value);
    }

    @ClewTool
    public String nullableAddress(@Nullable Address value) {
      return saw(value);
    }

    @ClewTool
    public String nullableColor(@Nullable Color value) {
      return saw(value);
    }

    @ClewTool
    public String json(JsonNode value) {
      return saw(value);
    }

    @ClewTool
    public String anything(Object value) {
      return saw(value);
    }

    @ClewTool
    public String bytes(byte[] value) {
      return saw(value);
    }

    @ClewTool
    public String chars(char[] value) {
      return saw(value);
    }

    @ClewTool
    public String offsetTime(OffsetTime value) {
      return saw(value);
    }

    @ClewTool
    public String zonedDateTime(ZonedDateTime value) {
      return saw(value);
    }

    @ClewTool
    public String period(Period value) {
      return saw(value);
    }

    @ClewTool
    public String yearMonth(YearMonth value) {
      return saw(value);
    }

    @ClewTool
    public String year(Year value) {
      return saw(value);
    }

    @ClewTool
    public String url(URL value) {
      return saw(value);
    }

    @ClewTool
    public String locale(Locale value) {
      return saw(value);
    }

    @ClewTool
    public String monthDay(MonthDay value) {
      return saw(value);
    }

    @ClewTool
    public String zoneId(ZoneId value) {
      return saw(value);
    }

    @ClewTool
    public String zoneOffset(ZoneOffset value) {
      return saw(value);
    }

    @ClewTool
    public String date(Date value) {
      return saw(value);
    }

    @ClewTool
    public String month(Month value) {
      return saw(value);
    }

    @ClewTool
    public String numbered(Numbered value) {
      return saw(value);
    }
  }

  private static final Address HOME = new Address("Main", 1);

  private static final Person PERSON =
      new Person(
          "Ann",
          HOME,
          List.of(new Address("Elm", 2)),
          null,
          Optional.of(42),
          new LinkedHashMap<>(Map.of("summer", new Address("Lake", 3))),
          Color.GREEN);

  /** Each tool with a value of its parameter's type, as the application would hold it. */
  static Stream<Arguments> values() {
    return Stream.of(
        Arguments.of("primitiveBoolean", true),
        Arguments.of("primitiveByte", (byte) -7),
        Arguments.of("primitiveShort", (short) 300),
        Arguments.of("primitiveInt", Integer.MIN_VALUE),
        Arguments.of("primitiveLong", Long.MAX_VALUE),
        Arguments.of("primitiveFloat", 1.5f),
        Arguments.of("primitiveDouble", -0.25),
        Arguments.of("primitiveChar", 'x'),
        Arguments.of("boxedInteger", 12),
        Arguments.of("boxedDouble", 3.0),
        Arguments.of("boxedBoolean", false),
        Arguments.of("string", "héllo, world"),
        Arguments.of("color", Color.RED),
        Arguments.of("coded", Coded.TWO),
        Arguments.of("renamed", Renamed.SECOND),
        Arguments.of("bigDecimal", new BigDecimal("1234.5")),
        Arguments.of("bigInteger", new BigInteger("123456789012345678901234567890")),
        Arguments.of("uuid", UUID.fromString("0b5a3f2e-8c1d-4e6f-9a7b-1c2d3e4f5a6b")),
        Arguments.of("uri", URI.create("https://example.com/a?b=c")),
        Arguments.of("localDate", LocalDate.of(2026, 12, 19)),
        Arguments.of("localTime", LocalTime.of(13, 45, 30)),
        Arguments.of("localDateTime", LocalDateTime.of(2026, 12, 19, 13, 45, 30)),
        Arguments.of("instant", Instant.parse("2026-12-19T13:45:30.123Z")),
        Arguments.of(
            "offsetDateTime", OffsetDateTime.of(2026, 12, 19, 13, 45, 30, 0, ZoneOffset.UTC)),
        Arguments.of("duration", Duration.ofMinutes(90)),
        Arguments.of("duration", Duration.ofSeconds(-90)),
        Arguments.of("period", Period.of(1, 2, 3)),
        Arguments.of("period", Period.ofDays(-3)),
        Arguments.of("offsetTime", OffsetTime.of(13, 45, 30, 0, ZoneOffset.UTC)),
        Arguments.of(
            "zonedDateTime", ZonedDateTime.of(2026, 12, 19, 13, 45, 30, 0, ZoneOffset.UTC)),
        Arguments.of("yearMonth", YearMonth.of(2026, 12)),
        Arguments.of("year", Year.of(2026)),
        Arguments.of("monthDay", MonthDay.of(12, 19)),
        Arguments.of("zoneId", ZoneId.of("Europe/Paris")),
        Arguments.of("zoneOffset", ZoneOffset.ofHours(-5)),
        Arguments.of("date", Date.from(Instant.parse("2026-12-19T13:45:30Z"))),
        Arguments.of("month", Month.DECEMBER),
        Arguments.of("numbered", Numbered.HIGH),
        Arguments.of("uri", URI.create("relative/path?q=1")),
        Arguments.of("url", url("https://example.com/a")),
        Arguments.of("locale", Locale.CANADA_FRENCH),
        Arguments.of("bytes", new byte[] {0, 1, -1, 127}),
        Arguments.of("chars", new char[] {'h', 'i'}),
        Arguments.of("anything", "any value at all"),
        Arguments.of("json", JsonNodeFactory.instance.arrayNode().add(1)),
        Arguments.of("address", HOME),
        Arguments.of("person", PERSON),
        Arguments.of(
            "numbers",
            new Numbers(
                true,
                (byte) 1,
                (short) 2,
                3,
                4L,
                5.5f,
                6.25,
                'c',
                Boolean.FALSE,
                (byte) -1,
                (short) -2,
                -3,
                -4L,
                -5.5f,
                -6.25,
                'd',
                new BigDecimal("0.1"),
                BigInteger.TEN)),
        Arguments.of(
            "scalars",
            new Scalars(
                UUID.fromString("0b5a3f2e-8c1d-4e6f-9a7b-1c2d3e4f5a6b"),
                URI.create("urn:isbn:0451450523"),
                LocalDate.of(2000, 1, 1),
                LocalTime.NOON,
                LocalDateTime.of(2000, 1, 1, 0, 0),
                Instant.EPOCH,
                OffsetDateTime.of(2000, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC),
                Duration.ofSeconds(5),
                Coded.ONE,
                Renamed.FIRST)),
        Arguments.of(
            "containers",
            new Containers(
                new LinkedHashSet<>(List.of("a", "b")),
                new int[] {1, 2, 3},
                new String[] {"x", "y"},
                List.of(List.of(1, 2), List.of()),
                new LinkedHashMap<>(Map.of("k", 1)),
                Optional.of(PERSON),
                OptionalInt.of(7),
                OptionalLong.empty(),
                OptionalDouble.of(0.5))),
        Arguments.of("bean", bean("label", List.of(1, 2))),
        Arguments.of("stringList", List.of("a", "b")),
        Arguments.of("integerSet", new LinkedHashSet<>(List.of(1, 2))),
        Arguments.of("addressList", List.of(HOME)),
        Arguments.of("intArray", new int[] {4, 5}),
        Arguments.of("stringArray", new String[] {"p", "q"}),
        Arguments.of("addressArray", new Address[] {HOME}),
        Arguments.of("stringMap", new LinkedHashMap<>(Map.of("a", "b"))),
        Arguments.of("addressMap", new LinkedHashMap<>(Map.of("home", HOME))),
        Arguments.of("optionalString", Optional.of("s")),
        Arguments.of("optionalAddress", Optional.of(HOME)),
        Arguments.of("optionalInt", OptionalInt.of(1)),
        Arguments.of("optionalLong", OptionalLong.of(2L)),
        Arguments.of("optionalDouble", OptionalDouble.of(2.5)),
        Arguments.of("nullableString", "n"),
        Arguments.of("nullableAddress", HOME),
        Arguments.of("nullableColor", Color.GREEN),
        Arguments.of("json", JsonNodeFactory.instance.objectNode().put("any", "thing")));
  }

  /** The tools whose argument may be absent or null, with the value either binds to. */
  static Stream<Arguments> absentValues() {
    return Stream.of(
        Arguments.of("optionalString", Optional.empty()),
        Arguments.of("optionalAddress", Optional.empty()),
        Arguments.of("optionalInt", OptionalInt.empty()),
        Arguments.of("optionalLong", OptionalLong.empty()),
        Arguments.of("optionalDouble", OptionalDouble.empty()),
        Arguments.of("nullableString", null),
        Arguments.of("nullableAddress", null),
        Arguments.of("nullableColor", null));
  }

  private static URL url(String spec) {
    try {
      return URI.create(spec).toURL();
    } catch (MalformedURLException e) {
      throw new IllegalArgumentException(e);
    }
  }

  private static Bean bean(String label, List<Integer> values) {
    Bean bean = new Bean();
    bean.setLabel(label);
    bean.setValues(values);
    return bean;
  }

  private final JsonMapper json = JsonMapper.builder().build();
  private final Tools bean = new Tools();
  private final ToolRegistry tools = new ToolRegistry();
  private MethodHandler call;

  @BeforeEach
  void register_tools() {
    ToolSchemaGenerator schemas = new ToolSchemaGenerator(json);
    Arrays.stream(Tools.class.getDeclaredMethods())
        .filter(m -> m.isAnnotationPresent(ClewTool.class))
        .map(m -> RegisteredTool.of(ToolSignature.of(m, Tools.class), schemas, bean, json, false))
        .forEach(tools::register);
    ExceptionTranslators none = new ExceptionTranslators(List.of());
    MethodRegistry methods = new MethodRegistry();
    new ToolHandlers(
            tools,
            new ToolResultMapper(json),
            none,
            new HandlerFailures(none, json, json),
            json,
            TestReplays.replay(json),
            new ToolHandlers.Options(null, true))
        .registerWith(methods);
    call = methods.find("tools/call").orElseThrow();
  }

  /** The tool declared by the method {@code method}. */
  private RegisteredTool tool(String method) {
    return tools.all().stream()
        .filter(tool -> tool.signature().handler().method().getName().equals(method))
        .findFirst()
        .orElseThrow();
  }

  private JsonNode call(String method, ObjectNode arguments) {
    ObjectNode params = json.createObjectNode().put("name", tool(method).signature().name());
    params.set("arguments", arguments);
    return call.handle(params, CTX, new RecordingSink());
  }

  @Nested
  class Generated_schemas_accept_what_the_binding_mapper_accepts {

    @ParameterizedTest(name = "{0}")
    @MethodSource("org.jwcarman.clew.engine.tool.ToolSchemaRoundTripTest#values")
    void a_written_value_validates_and_binds_back(String tool, Object value) {
      // As a client sends it: the JSON text the binding mapper writes, parsed again.
      ObjectNode arguments = json.createObjectNode();
      arguments.set(VALUE, json.readTree(json.writeValueAsString(value)));

      assertThat(SchemaValidator.compile(tool(tool).inputSchema()).validate(arguments)).isEmpty();
      JsonNode result = call(tool, arguments);

      assertThat(result.at("/content/0/text").asString()).isEqualTo("ok");
      assertThat(bean.seen).usingRecursiveComparison().ignoringCollectionOrder().isEqualTo(value);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("org.jwcarman.clew.engine.tool.ToolSchemaRoundTripTest#absentValues")
    void an_absent_optional_argument_validates_and_binds(String tool, Object empty) {
      JsonNode result = call(tool, json.createObjectNode());

      assertThat(result.at("/content/0/text").asString()).isEqualTo("ok");
      assertThat(bean.seen).isEqualTo(empty);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("org.jwcarman.clew.engine.tool.ToolSchemaRoundTripTest#absentValues")
    void a_null_optional_argument_validates_and_binds(String tool, Object empty) {
      ObjectNode arguments = json.createObjectNode();
      arguments.putNull(VALUE);

      JsonNode result = call(tool, arguments);

      assertThat(result.at("/content/0/text").asString()).isEqualTo("ok");
      assertThat(bean.seen).isEqualTo(empty);
    }
  }
}
