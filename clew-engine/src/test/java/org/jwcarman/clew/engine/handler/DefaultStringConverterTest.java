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
package org.jwcarman.clew.engine.handler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URI;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.MonthDay;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.Period;
import java.time.Year;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.jwcarman.specular.TypeRef;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class DefaultStringConverterTest {

  enum Color {
    RED,
    GREEN
  }

  record Person(String name) {}

  private final DefaultStringConverter converter = new DefaultStringConverter();

  private static Type optionalOf(Class<?> type) {
    return TypeRef.optionalOf(TypeRef.of(type)).type();
  }

  static Stream<Arguments> conversions() {
    UUID uuid = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
    return Stream.of(
        arguments(String.class, "plain text", "plain text"),
        arguments(boolean.class, "true", true),
        arguments(Boolean.class, "FALSE", false),
        arguments(byte.class, "7", (byte) 7),
        arguments(Byte.class, "-7", (byte) -7),
        arguments(short.class, "300", (short) 300),
        arguments(Short.class, "301", (short) 301),
        arguments(int.class, "42", 42),
        arguments(Integer.class, "-42", -42),
        arguments(long.class, "9000000000", 9_000_000_000L),
        arguments(Long.class, "9000000001", 9_000_000_001L),
        arguments(float.class, "1.5", 1.5f),
        arguments(Float.class, "2.5", 2.5f),
        arguments(double.class, "3.25", 3.25d),
        arguments(Double.class, "4.75", 4.75d),
        arguments(char.class, "x", 'x'),
        arguments(Character.class, "y", 'y'),
        arguments(Color.class, "GREEN", Color.GREEN),
        arguments(DayOfWeek.class, "MONDAY", DayOfWeek.MONDAY),
        arguments(UUID.class, uuid.toString(), uuid),
        arguments(URI.class, "docs://guide/intro", URI.create("docs://guide/intro")),
        arguments(
            BigInteger.class,
            "123456789012345678901234567890",
            new BigInteger("123456789012345678901234567890")),
        arguments(BigDecimal.class, "1.10", new BigDecimal("1.10")),
        arguments(Instant.class, "2026-12-18T10:15:30Z", Instant.parse("2026-12-18T10:15:30Z")),
        arguments(LocalDate.class, "2026-12-18", LocalDate.of(2026, 12, 18)),
        arguments(LocalTime.class, "10:15:30", LocalTime.of(10, 15, 30)),
        arguments(LocalDateTime.class, "2026-12-18T10:15", LocalDateTime.of(2026, 12, 18, 10, 15)),
        arguments(
            OffsetDateTime.class,
            "2026-12-18T10:15:30+01:00",
            OffsetDateTime.parse("2026-12-18T10:15:30+01:00")),
        arguments(OffsetTime.class, "10:15:30+01:00", OffsetTime.parse("10:15:30+01:00")),
        arguments(
            ZonedDateTime.class,
            "2026-12-18T10:15:30+01:00[Europe/Paris]",
            ZonedDateTime.parse("2026-12-18T10:15:30+01:00[Europe/Paris]")),
        arguments(Duration.class, "PT15M", Duration.ofMinutes(15)),
        arguments(Period.class, "P2D", Period.ofDays(2)),
        arguments(Year.class, "2026", Year.of(2026)),
        arguments(YearMonth.class, "2026-12", YearMonth.of(2026, 12)),
        arguments(MonthDay.class, "--12-18", MonthDay.of(12, 18)),
        arguments(ZoneId.class, "Europe/Paris", ZoneId.of("Europe/Paris")),
        arguments(ZoneOffset.class, "+02:00", ZoneOffset.ofHours(2)));
  }

  static Stream<Arguments> invalid_values() {
    return Stream.of(
        arguments(int.class, "forty-two"),
        arguments(Integer.class, ""),
        arguments(byte.class, "300"),
        arguments(boolean.class, "yes"),
        arguments(char.class, "xy"),
        arguments(Character.class, ""),
        arguments(Color.class, "green"),
        arguments(UUID.class, "not-a-uuid"),
        arguments(URI.class, "a b"),
        arguments(BigDecimal.class, "1.1.1"),
        arguments(LocalDate.class, "18/12/2026"),
        arguments(Duration.class, "15 minutes"),
        arguments(ZoneId.class, "Nowhere/Special"));
  }

  static Stream<Type> unconvertible() {
    return Stream.of(
        Person.class,
        Object.class,
        String[].class,
        TypeRef.listOf(TypeRef.of(String.class)).type(),
        optionalOf(Person.class),
        TypeRef.optionalOf(TypeRef.optionalOf(TypeRef.of(String.class))).type(),
        Optional.class,
        List.class);
  }

  @Nested
  class Converting {

    @ParameterizedTest(name = "{0} from \"{1}\"")
    @MethodSource("org.jwcarman.clew.engine.handler.DefaultStringConverterTest#conversions")
    void converts_each_normal_type(Class<?> type, String value, Object expected) {
      assertThat(converter.canConvert(type)).isTrue();
      assertThat(converter.convert(value, type)).isEqualTo(expected);
    }

    @ParameterizedTest(name = "Optional of {0} from \"{1}\"")
    @MethodSource("org.jwcarman.clew.engine.handler.DefaultStringConverterTest#conversions")
    void converts_an_optional_of_each_normal_type(Class<?> type, String value, Object expected) {
      Type optional = optionalOf(type.isPrimitive() ? TypeRef.of(type).wrap().erasure() : type);

      assertThat(converter.canConvert(optional)).isTrue();
      assertThat(converter.convert(value, optional)).isEqualTo(Optional.of(expected));
    }
  }

  @Nested
  class Rejecting {

    @ParameterizedTest(name = "{0} from \"{1}\"")
    @MethodSource("org.jwcarman.clew.engine.handler.DefaultStringConverterTest#invalid_values")
    void an_invalid_value_is_an_illegal_argument(Class<?> type, String value) {
      assertThatThrownBy(() -> converter.convert(value, type))
          .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @MethodSource("org.jwcarman.clew.engine.handler.DefaultStringConverterTest#unconvertible")
    void other_types_cannot_be_converted(Type type) {
      assertThat(converter.canConvert(type)).isFalse();
    }

    @Test
    void converting_to_a_type_it_cannot_convert_is_an_illegal_argument() {
      assertThatThrownBy(() -> converter.convert("Ada", Person.class))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining(Person.class.getName());
    }
  }
}
