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

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Size;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * Runs in its own surefire execution with {@code jakarta.validation-api} off the class path: a form
 * gets no keywords from its constraints, but {@code @Schema} still gives the title and description.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ElicitationWithoutJakartaValidationTest {

  record Annotated(
      @Size(max = 4) @Schema(title = "Name") String name,
      @Schema(title = "Age", description = "In years") int age) {}

  @Test
  void a_form_without_jakarta_validation_has_only_what_schema_says() {
    JsonMapper binding = JsonMapper.builder().build();

    assertThat(ElicitationShape.of(Annotated.class, binding).requestedSchema().at("/properties"))
        .isEqualTo(
            binding.readTree(
                "{\"name\":{\"type\":\"string\",\"title\":\"Name\"},"
                    + "\"age\":{\"type\":\"integer\",\"title\":\"Age\","
                    + "\"description\":\"In years\"}}"));
  }
}
