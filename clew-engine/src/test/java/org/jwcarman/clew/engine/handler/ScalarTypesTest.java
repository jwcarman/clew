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
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Method;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.jwcarman.clew.api.ClewContext;
import org.jwcarman.specular.TypeRef;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ScalarTypesTest {

  enum Color {
    RED,
    GREEN
  }

  record Person(String name) {}

  static class Handlers {
    public String scalars(String name, int count, Optional<Color> color, ClewContext ctx) {
      return name + count + color + ctx;
    }

    public String record(String name, Person person) {
      return name + person;
    }
  }

  static Stream<TypeRef<?>> allowed() {
    return Stream.of(
        TypeRef.of(String.class),
        TypeRef.of(boolean.class),
        TypeRef.of(Boolean.class),
        TypeRef.of(byte.class),
        TypeRef.of(Byte.class),
        TypeRef.of(short.class),
        TypeRef.of(Short.class),
        TypeRef.of(int.class),
        TypeRef.of(Integer.class),
        TypeRef.of(long.class),
        TypeRef.of(Long.class),
        TypeRef.of(float.class),
        TypeRef.of(Float.class),
        TypeRef.of(double.class),
        TypeRef.of(Double.class),
        TypeRef.of(char.class),
        TypeRef.of(Character.class),
        TypeRef.of(Color.class),
        TypeRef.optionalOf(TypeRef.of(String.class)),
        TypeRef.optionalOf(TypeRef.of(Integer.class)),
        TypeRef.optionalOf(TypeRef.of(Color.class)));
  }

  static Stream<TypeRef<?>> rejected() {
    return Stream.of(
        TypeRef.of(Person.class),
        TypeRef.of(Object.class),
        TypeRef.of(BigDecimal.class),
        TypeRef.of(String[].class),
        TypeRef.listOf(TypeRef.of(String.class)),
        TypeRef.optionalOf(TypeRef.of(Person.class)),
        TypeRef.optionalOf(TypeRef.optionalOf(TypeRef.of(String.class))),
        TypeRef.of((Type) Optional.class));
  }

  private static Method method(String name) {
    return Arrays.stream(Handlers.class.getMethods())
        .filter(m -> m.getName().equals(name))
        .findFirst()
        .orElseThrow();
  }

  @Nested
  class Is_string_sourced {

    @ParameterizedTest
    @MethodSource("org.jwcarman.clew.engine.handler.ScalarTypesTest#allowed")
    void accepts_strings_primitives_wrappers_enums_and_optionals_of_them(TypeRef<?> type) {
      assertThat(ScalarTypes.isStringSourced(type)).isTrue();
    }

    @ParameterizedTest
    @MethodSource("org.jwcarman.clew.engine.handler.ScalarTypesTest#rejected")
    void rejects_records_objects_collections_and_nested_optionals(TypeRef<?> type) {
      assertThat(ScalarTypes.isStringSourced(type)).isFalse();
    }
  }

  @Nested
  class Require_string_sourced {

    @Test
    void accepts_scalar_parameters_and_skips_the_context() {
      HandlerMethod handler = HandlerMethod.of(method("scalars"), Handlers.class, "Prompt method");

      assertThatCode(() -> ScalarTypes.requireStringSourced(handler, "Prompt method"))
          .doesNotThrowAnyException();
    }

    @Test
    void a_record_parameter_fails_startup_naming_the_method_and_the_parameter() {
      HandlerMethod handler = HandlerMethod.of(method("record"), Handlers.class, "Prompt method");

      assertThatThrownBy(() -> ScalarTypes.requireStringSourced(handler, "Prompt method"))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("Prompt method " + Handlers.class.getName() + ".record")
          .hasMessageContaining("'person'")
          .hasMessageContaining(Person.class.getName());
    }
  }
}
