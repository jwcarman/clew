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

import java.lang.reflect.Method;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.methodical.ParameterResolutionException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** What a client is told about an argument of the wrong JSON kind, parameter type by type. */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ArgumentKindsTest {

  enum Size {
    SMALL
  }

  record Item(String sku) {}

  public static class Handlers {
    public Object bool(boolean value) {
      return value;
    }

    public Object boxedByte(Byte value) {
      return value;
    }

    public Object boxedShort(Short value) {
      return value;
    }

    public Object boxedInt(Integer value) {
      return value;
    }

    public Object boxedLong(Long value) {
      return value;
    }

    public Object big(BigInteger value) {
      return value;
    }

    public Object floating(double value) {
      return value;
    }

    public Object decimal(BigDecimal value) {
      return value;
    }

    public Object text(String value) {
      return value;
    }

    public Object character(char value) {
      return value;
    }

    public Object size(Size value) {
      return value;
    }

    public Object ints(int[] value) {
      return value;
    }

    public Object list(List<String> value) {
      return value;
    }

    public Object map(Map<String, String> value) {
      return value;
    }

    public Object item(Item value) {
      return value;
    }

    public Object day(LocalDate value) {
      return value;
    }

    public Object maybeInt(Optional<Integer> value) {
      return value;
    }
  }

  public static class StringHandlers {
    public Object maybe(Optional<String> text) {
      return text;
    }
  }

  private final ObjectMapper mapper = JsonMapper.builder().build();

  private static Method method(Class<?> type, String name) {
    return Arrays.stream(type.getMethods())
        .filter(m -> m.getName().equals(name))
        .findFirst()
        .orElseThrow();
  }

  private JsonNode json(String text) {
    return mapper.readTree(text);
  }

  static Stream<Arguments> kinds() {
    return Stream.of(
        arguments("bool", "\"x\"", "boolean"),
        arguments("boxedByte", "\"x\"", "integer"),
        arguments("boxedShort", "\"x\"", "integer"),
        arguments("boxedInt", "\"x\"", "integer"),
        arguments("boxedLong", "\"x\"", "integer"),
        arguments("big", "\"x\"", "integer"),
        arguments("floating", "\"x\"", "number"),
        arguments("decimal", "\"x\"", "number"),
        arguments("text", "{}", "string"),
        arguments("character", "{}", "string"),
        arguments("size", "{}", "string"),
        arguments("day", "{}", "string"),
        arguments("ints", "\"x\"", "array"),
        arguments("list", "\"x\"", "array"),
        arguments("map", "\"x\"", "object"),
        arguments("item", "\"x\"", "object"),
        arguments("maybeInt", "\"x\"", "integer"));
  }

  @Nested
  class Json_arguments {

    @ParameterizedTest(name = "{0} says it expects {2}")
    @MethodSource("org.jwcarman.clew.engine.handler.ArgumentKindsTest#kinds")
    void a_value_of_the_wrong_kind_names_the_kind_it_expected(
        String name, String value, String kind) {
      HandlerInvoker invoker =
          new HandlerInvoker(
              HandlerMethod.of(
                  method(Handlers.class, name), Handlers.class, "Handler method", HandlerKind.TOOL),
              new Handlers(),
              mapper);
      JsonNode arguments = json("{\"value\":" + value + "}");

      assertThatThrownBy(() -> invoker.invoke(arguments, null))
          .isInstanceOf(ParameterResolutionException.class)
          .hasMessage("Invalid value for argument 'value': expected " + kind);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"character", "size", "day"})
    void a_bad_value_of_the_right_kind_names_no_kind(String name) {
      HandlerInvoker invoker =
          new HandlerInvoker(
              HandlerMethod.of(
                  method(Handlers.class, name), Handlers.class, "Handler method", HandlerKind.TOOL),
              new Handlers(),
              mapper);
      JsonNode arguments = json("{\"value\":\"NOPE\"}");

      assertThatThrownBy(() -> invoker.invoke(arguments, null))
          .isInstanceOf(ParameterResolutionException.class)
          .hasMessage("Invalid value for argument 'value'");
    }
  }

  @Nested
  class String_arguments {

    /** Converts everything to null. */
    private static final class Nulling implements StringConverter {
      @Override
      public boolean canConvert(Type target) {
        return true;
      }

      @Override
      public Object convert(String value, Type target) {
        return null;
      }
    }

    @Test
    void a_null_conversion_of_an_optional_argument_binds_empty() {
      HandlerInvoker invoker =
          new HandlerInvoker(
              HandlerMethod.of(
                  method(StringHandlers.class, "maybe"),
                  StringHandlers.class,
                  "Handler method",
                  HandlerKind.TOOL),
              new StringHandlers(),
              new Nulling());

      assertThat(invoker.invoke(json("{\"text\":\"x\"}"), null)).isEqualTo(Optional.empty());
    }
  }
}
