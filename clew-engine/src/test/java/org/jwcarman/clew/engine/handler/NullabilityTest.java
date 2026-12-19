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

import jakarta.annotation.Nullable;
import java.lang.annotation.Annotation;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.reflect.AnnotatedType;
import java.lang.reflect.Parameter;
import java.util.Arrays;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class NullabilityTest {

  /** An application's own annotation named {@code Nullable}, which is not one clew knows. */
  static final class Custom {
    private Custom() {}

    @Retention(RetentionPolicy.RUNTIME)
    @interface Nullable {}
  }

  static class Handlers {
    public void all(
        Optional<String> optional,
        OptionalInt optionalInt,
        OptionalLong optionalLong,
        OptionalDouble optionalDouble,
        @Nullable String declared,
        @Nullable int primitive,
        @Custom.Nullable String custom,
        String plain) {
      // only its parameters are read
    }
  }

  private static Parameter parameter(String name) throws NoSuchMethodException {
    return parameter(Handlers.class, name);
  }

  private static Parameter parameter(Class<?> handlers, String name) throws NoSuchMethodException {
    return Arrays.stream(
            Arrays.stream(handlers.getMethods())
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
      assertThat(Nullability.isNullable(parameter(TypeUseHandlers.class, "typeUse"))).isTrue();
      assertThat(Nullability.isNullable(parameter("declared"))).isTrue();
    }

    @Test
    void a_primitive_and_an_unannotated_reference_are_not_nullable() throws Exception {
      assertThat(Nullability.isNullable(parameter("primitive"))).isFalse();
      assertThat(Nullability.isNullable(parameter(TypeUseHandlers.class, "primitive"))).isFalse();
      assertThat(Nullability.isNullable(parameter("plain"))).isFalse();
    }

    @Test
    void an_unknown_annotation_named_nullable_is_not_honoured() throws Exception {
      assertThat(Nullability.isNullable(parameter("custom"))).isFalse();
    }
  }

  @Nested
  class Annotations {

    @Test
    void the_known_nullables_present_on_the_class_path_match_by_type() throws Exception {
      Annotation jakarta = parameter("declared").getAnnotations()[0];
      Annotation jspecify =
          parameter(TypeUseHandlers.class, "typeUse").getAnnotatedType().getAnnotations()[0];
      Annotation custom = parameter("custom").getAnnotations()[0];

      assertThat(Nullability.isNullable(jakarta)).isTrue();
      assertThat(Nullability.isNullable(jspecify)).isTrue();
      assertThat(Nullability.isNullable(custom)).isFalse();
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
