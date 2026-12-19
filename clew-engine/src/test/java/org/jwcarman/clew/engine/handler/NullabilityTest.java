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

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.reflect.AnnotatedType;
import java.lang.reflect.Parameter;
import java.util.Arrays;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class NullabilityTest {

  /** A declaration annotation named {@code Nullable}, as Jakarta's is. */
  static final class Declared {
    private Declared() {}

    @Retention(RetentionPolicy.RUNTIME)
    @interface Nullable {}
  }

  static class Handlers {
    public void all(
        Optional<String> optional,
        OptionalInt optionalInt,
        OptionalLong optionalLong,
        OptionalDouble optionalDouble,
        @Nullable String typeUse,
        @Declared.Nullable String declared,
        @Declared.Nullable int primitive,
        String plain) {
      // only its parameters are read
    }
  }

  private static Parameter parameter(String name) throws NoSuchMethodException {
    return Arrays.stream(
            Arrays.stream(Handlers.class.getMethods())
                .filter(m -> m.getName().equals("all"))
                .findFirst()
                .orElseThrow()
                .getParameters())
        .filter(p -> p.getName().equals(name))
        .findFirst()
        .orElseThrow(() -> new NoSuchMethodException(name));
  }

  @Nested
  class Parameters {

    @Test
    void every_optional_kind_is_nullable() throws Exception {
      for (String name :
          new String[] {"optional", "optionalInt", "optionalLong", "optionalDouble"}) {
        assertThat(Nullability.isNullable(parameter(name))).as(name).isTrue();
      }
    }

    @Test
    void a_type_use_or_declaration_nullable_makes_a_reference_nullable() throws Exception {
      assertThat(Nullability.isNullable(parameter("typeUse"))).isTrue();
      assertThat(Nullability.isNullable(parameter("declared"))).isTrue();
    }

    @Test
    void a_primitive_and_an_unannotated_reference_are_not_nullable() throws Exception {
      assertThat(Nullability.isNullable(parameter("primitive"))).isFalse();
      assertThat(Nullability.isNullable(parameter("plain"))).isFalse();
    }
  }

  @Nested
  class Annotated_types {

    @Test
    void no_annotated_type_is_not_nullable() {
      assertThat(Nullability.isNullable((AnnotatedType) null)).isFalse();
    }

    @Test
    void only_the_optional_kinds_are_optional() {
      assertThat(Nullability.isOptional(OptionalLong.class)).isTrue();
      assertThat(Nullability.isOptional(String.class)).isFalse();
    }
  }
}
