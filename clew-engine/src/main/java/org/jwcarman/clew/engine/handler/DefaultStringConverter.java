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

import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.DateTimeException;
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
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * The engine's own {@link StringConverter}, for the normal types: {@code String}, the primitives
 * and their wrappers, enums (by constant name), {@code UUID}, {@code URI}, {@code BigInteger},
 * {@code BigDecimal}, the {@code java.time} value types (in their ISO-8601 forms, as their {@code
 * parse} methods read them), and an {@code Optional} of any of those.
 *
 * <p>A {@code boolean} is exactly {@code true} or {@code false}, ignoring case; a {@code char} is
 * exactly one character. Nothing is trimmed.
 */
public final class DefaultStringConverter implements StringConverter {

  private static final Map<Class<?>, Function<String, Object>> PARSERS =
      Map.ofEntries(
          Map.entry(String.class, value -> value),
          Map.entry(Boolean.class, DefaultStringConverter::parseBoolean),
          Map.entry(Byte.class, Byte::valueOf),
          Map.entry(Short.class, Short::valueOf),
          Map.entry(Integer.class, Integer::valueOf),
          Map.entry(Long.class, Long::valueOf),
          Map.entry(Float.class, Float::valueOf),
          Map.entry(Double.class, Double::valueOf),
          Map.entry(Character.class, DefaultStringConverter::parseCharacter),
          Map.entry(UUID.class, UUID::fromString),
          Map.entry(URI.class, DefaultStringConverter::parseUri),
          Map.entry(BigInteger.class, BigInteger::new),
          Map.entry(BigDecimal.class, BigDecimal::new),
          Map.entry(Instant.class, Instant::parse),
          Map.entry(LocalDate.class, LocalDate::parse),
          Map.entry(LocalTime.class, LocalTime::parse),
          Map.entry(LocalDateTime.class, LocalDateTime::parse),
          Map.entry(OffsetDateTime.class, OffsetDateTime::parse),
          Map.entry(OffsetTime.class, OffsetTime::parse),
          Map.entry(ZonedDateTime.class, ZonedDateTime::parse),
          Map.entry(Duration.class, Duration::parse),
          Map.entry(Period.class, Period::parse),
          Map.entry(Year.class, Year::parse),
          Map.entry(YearMonth.class, YearMonth::parse),
          Map.entry(MonthDay.class, MonthDay::parse),
          Map.entry(ZoneId.class, ZoneId::of),
          Map.entry(ZoneOffset.class, ZoneOffset::of));

  private static final Map<Class<?>, Class<?>> WRAPPERS =
      Map.of(
          boolean.class, Boolean.class,
          byte.class, Byte.class,
          short.class, Short.class,
          int.class, Integer.class,
          long.class, Long.class,
          float.class, Float.class,
          double.class, Double.class,
          char.class, Character.class);

  @Override
  public boolean canConvert(Type target) {
    return optionalElement(target).map(DefaultStringConverter::isScalar).orElse(isScalar(target));
  }

  /**
   * {@inheritDoc}
   *
   * @throws IllegalArgumentException also if {@code target} is not a type this converter accepts
   */
  @Override
  public Object convert(String value, Type target) {
    Objects.requireNonNull(value, "value");
    Optional<Type> element = optionalElement(target);
    if (element.isPresent()) {
      return Optional.of(convertScalar(value, element.get()));
    }
    return convertScalar(value, target);
  }

  private static Object convertScalar(String value, Type target) {
    if (!(target instanceof Class<?> type) || !isScalar(type)) {
      throw new IllegalArgumentException("Cannot convert a string to " + target.getTypeName());
    }
    if (type.isEnum()) {
      return enumConstant(type, value);
    }
    try {
      return PARSERS.get(WRAPPERS.getOrDefault(type, type)).apply(value);
    } catch (DateTimeException e) {
      // The java.time parsers' failure is not an IllegalArgumentException; every other one is.
      throw new IllegalArgumentException("Not a valid " + type.getName(), e);
    }
  }

  /** The element type of {@code Optional<T>}, or empty if {@code target} is not one. */
  private static Optional<Type> optionalElement(Type target) {
    if (target instanceof ParameterizedType parameterized
        && parameterized.getRawType() == Optional.class) {
      return Optional.of(parameterized.getActualTypeArguments()[0]);
    }
    return Optional.empty();
  }

  private static boolean isScalar(Type type) {
    return type instanceof Class<?> c
        && (c.isEnum() || PARSERS.containsKey(WRAPPERS.getOrDefault(c, c)));
  }

  private static Object enumConstant(Class<?> type, String value) {
    for (Object constant : type.getEnumConstants()) {
      if (constant instanceof Enum<?> e && e.name().equals(value)) {
        return constant;
      }
    }
    throw new IllegalArgumentException("Not a constant of " + type.getName());
  }

  private static Boolean parseBoolean(String value) {
    return switch (value.toLowerCase(Locale.ROOT)) {
      case "true" -> Boolean.TRUE;
      case "false" -> Boolean.FALSE;
      default -> throw new IllegalArgumentException("Not a boolean");
    };
  }

  private static Character parseCharacter(String value) {
    if (value.length() != 1) {
      throw new IllegalArgumentException("Not a single character");
    }
    return value.charAt(0);
  }

  private static URI parseUri(String value) {
    try {
      return new URI(value);
    } catch (URISyntaxException e) {
      throw new IllegalArgumentException("Not a valid URI", e);
    }
  }
}
