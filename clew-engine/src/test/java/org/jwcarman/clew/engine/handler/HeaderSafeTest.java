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

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class HeaderSafeTest {

  @Nested
  class Accepted {

    @ParameterizedTest
    @ValueSource(strings = {"get-weather", "spaced name", "a", "~!@#$%^&*()"})
    void printable_ascii_has_no_problem(String value) {
      assertThat(HeaderSafe.problem(value)).isEmpty();
    }
  }

  @Nested
  class Rejected {

    @ParameterizedTest
    @ValueSource(strings = {" leading", "trailing ", "\ttab"})
    void surrounding_whitespace_is_a_problem(String value) {
      assertThat(HeaderSafe.problem(value))
          .hasValueSatisfying(problem -> assertThat(problem).contains("whitespace"));
    }

    @Test
    void a_control_character_is_a_problem_naming_its_index() {
      assertThat(HeaderSafe.problem("bad\nname"))
          .hasValueSatisfying(
              problem -> assertThat(problem).contains("control").contains("index 3"));
    }

    @Test
    void a_non_ascii_character_is_a_problem_naming_its_index() {
      assertThat(HeaderSafe.problem("caf\u00e9"))
          .hasValueSatisfying(problem -> assertThat(problem).contains("ASCII").contains("index 3"));
    }

    @Test
    void delete_is_a_problem() {
      assertThat(HeaderSafe.problem("del\u007f")).isPresent();
    }
  }

  @Nested
  class Require_name {

    @Test
    void a_safe_name_passes() {
      assertThatCode(() -> HeaderSafe.requireName("Prompt method a.B.c", "greet"))
          .doesNotThrowAnyException();
    }

    @Test
    void an_unsafe_name_fails_naming_the_subject_with_control_characters_masked() {
      assertThatThrownBy(() -> HeaderSafe.requireName("Prompt method a.B.c", "bad\nname"))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("Prompt method a.B.c has the name 'bad?name'")
          .hasMessageContaining("Mcp-Name")
          .hasMessageContaining("control");
    }
  }

  @Nested
  class Require_uri {

    @Test
    void a_safe_uri_passes() {
      assertThatCode(() -> HeaderSafe.requireUri("Resource method a.B.c", "test://doc"))
          .doesNotThrowAnyException();
    }

    @Test
    void an_unsafe_uri_fails_naming_the_subject() {
      assertThatThrownBy(() -> HeaderSafe.requireUri("Resource method a.B.c", "test://caf\u00e9"))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("Resource method a.B.c has the URI 'test://caf\u00e9'")
          .hasMessageContaining("Mcp-Name")
          .hasMessageContaining("clew requires header-safe names and URIs")
          .hasMessageNotContaining("could never")
          .hasMessageContaining("ASCII");
    }
  }
}
