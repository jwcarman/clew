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
package org.jwcarman.clew.autoconfigure.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ArgumentReferencesTest {

  private static final List<String> PARAMETERS = List.of("owner", "id");

  @Nested
  class Argument_dependent {

    @ParameterizedTest
    @ValueSource(
        strings = {
          "#owner == authentication.name",
          "#p0 == 'x'",
          "#a1 > 3",
          "@svc.can(#id)",
          "hasRole('X') and #owner.length() > 2",
          "#id",
          "{#owner}"
        })
    void argument_references(String expression) {
      assertThat(ArgumentReferences.references(expression, PARAMETERS)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"hasRole(", "#owner ==", "hasRole('{role}') and {value"})
    void an_unparseable_expression_is_argument_dependent(String expression) {
      assertThat(ArgumentReferences.references(expression, PARAMETERS)).isTrue();
    }
  }

  @Nested
  class Argument_free {

    @ParameterizedTest
    @ValueSource(
        strings = {
          "hasRole('X')",
          "#root",
          "#this",
          "authentication.name",
          "#other == 'x'",
          "#pa == 1",
          "@svc.can(principal)",
          "isAuthenticated()"
        })
    void argument_references(String expression) {
      assertThat(ArgumentReferences.references(expression, PARAMETERS)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"#p0", "#a0"})
    void positional_names_need_a_parameter_at_that_position(String expression) {
      assertThat(ArgumentReferences.references(expression, List.of())).isFalse();
    }
  }
}
