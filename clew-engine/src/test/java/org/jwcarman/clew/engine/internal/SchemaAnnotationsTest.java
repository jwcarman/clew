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
package org.jwcarman.clew.engine.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.swagger.v3.oas.annotations.media.Schema;
import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Proxy;
import java.util.function.Supplier;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class SchemaAnnotationsTest {

  /**
   * A {@code @Schema} whose every member is its default but {@code required}, which {@code
   * required} supplies. Built by hand so the test names the deprecated member only as a string.
   */
  private static Schema schema(Supplier<Object> required) {
    return (Schema)
        Proxy.newProxyInstance(
            Schema.class.getClassLoader(),
            new Class<?>[] {Schema.class},
            (proxy, method, args) ->
                switch (method.getName()) {
                  case "required" -> required.get();
                  case "annotationType" -> Schema.class;
                  case "hashCode" -> System.identityHashCode(proxy);
                  case "equals" -> proxy == args[0];
                  case "toString" -> "@Schema";
                  default -> method.getDefaultValue();
                });
  }

  /** An element carrying only {@code annotation}. */
  private static AnnotatedElement carrying(Schema annotation) {
    return new AnnotatedElement() {
      @Override
      public <T extends Annotation> T getAnnotation(Class<T> type) {
        return type == Schema.class ? type.cast(annotation) : null;
      }

      @Override
      public Annotation[] getAnnotations() {
        return new Annotation[] {annotation};
      }

      @Override
      public Annotation[] getDeclaredAnnotations() {
        return getAnnotations();
      }
    };
  }

  @Nested
  class Deprecated_required {

    @Test
    void a_deprecated_required_true_is_refused() {
      AnnotatedElement element = carrying(schema(() -> true));

      assertThat(SchemaAnnotations.optionality(element)).contains("@Schema(required = true)");
    }

    @Test
    void a_schema_left_at_its_defaults_decides_nothing() {
      AnnotatedElement element = carrying(schema(() -> false));

      assertThat(SchemaAnnotations.optionality(element)).isEmpty();
    }

    @Test
    void a_required_that_cannot_be_read_fails_closed_naming_the_annotation() {
      AnnotatedElement element =
          carrying(
              schema(() -> {
                throw new IllegalStateException("unreadable");
              }));

      assertThatThrownBy(() -> SchemaAnnotations.optionality(element))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("@Schema(required)")
          .hasRootCauseMessage("unreadable");
    }
  }
}
