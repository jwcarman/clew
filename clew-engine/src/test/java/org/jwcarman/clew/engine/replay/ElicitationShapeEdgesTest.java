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
package org.jwcarman.clew.engine.replay;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ElicitationShapeEdgesTest {

  private static final JsonMapper BINDING = JsonMapper.builder().build();

  record Name(String name) {}

  record Tags(List<String> tags) {}

  record Exact(@Schema(minLength = 3, maxLength = 3) String code) {}

  private static ElicitationShape shape(Class<?> type) {
    return ElicitationShape.of(type, BINDING);
  }

  @Nested
  class The_form_without_options {

    @Test
    void is_built_once_for_a_shape_that_needs_no_choices() {
      ElicitationShape shape = shape(Name.class);

      assertThat(shape.form(ElicitationOptions.none()))
          .isSameAs(shape.form(ElicitationOptions.none()));
    }

    @Test
    void is_built_again_for_a_shape_that_needs_choices() {
      ElicitationShape shape = shape(Tags.class);
      ElicitationOptions options =
          ElicitationOptions.of(form -> form.choose("tags", List.of("a", "b"), item -> item));

      assertThat(shape.form(options)).isNotSameAs(shape.form(options));
    }

    @Test
    void defaults_alone_are_options() {
      ElicitationShape shape = shape(Name.class);
      ElicitationOptions options = ElicitationOptions.of(form -> form.defaultValue("name", "Ada"));

      assertThat(options.isEmpty()).isFalse();
      assertThat(shape.form(options)).isNotSameAs(shape.form(ElicitationOptions.none()));
    }
  }

  @Nested
  class Bounds {

    @Test
    void a_minimum_equal_to_the_maximum_is_satisfiable() {
      assertThatCode(() -> shape(Exact.class)).doesNotThrowAnyException();
    }
  }
}
