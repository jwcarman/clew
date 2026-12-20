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
package org.jwcarman.clew.engine.resource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class UriTemplateEdgesTest {

  @Nested
  class Text {

    @Test
    void to_string_is_the_template_as_written() {
      assertThat(UriTemplate.parse("a://{b}/c")).hasToString("a://{b}/c");
    }
  }

  @Nested
  class Rejected_expressions {

    @Test
    void a_brace_at_the_start_of_an_expression_is_reported_as_nested() {
      assertThatThrownBy(() -> UriTemplate.parse("a://{{b}"))
          .hasMessageContaining("has a '{' inside an expression");
    }

    @Test
    void a_second_plus_is_reported_as_an_operator() {
      assertThatThrownBy(() -> UriTemplate.parse("a://{++b}"))
          .hasMessageContaining("uses the operator '+'");
    }

    @Test
    void a_colon_at_the_start_is_reported_as_a_modifier() {
      assertThatThrownBy(() -> UriTemplate.parse("a://{:b}"))
          .hasMessageContaining("uses a modifier");
    }
  }

  @Nested
  class Literals_that_are_special_in_a_character_class {

    @Test
    void a_closing_bracket_after_a_variable_ends_it() {
      UriTemplate template = UriTemplate.parse("a://{b}]c");

      assertThat(template.match("a://x]c")).contains(Map.of("b", "x"));
    }

    @Test
    void a_dash_after_a_variable_ends_it() {
      UriTemplate template = UriTemplate.parse("a://{b}-{c}");

      assertThat(template.match("a://x-y")).contains(Map.of("b", "x", "c", "y"));
    }
  }

  @Nested
  class Percent_escapes {

    @Test
    void a_zero_digit_is_a_hex_digit() {
      UriTemplate template = UriTemplate.parse("a://{b}");

      assertThat(template.match("a://x%0Ay")).contains(Map.of("b", "x\ny"));
      assertThat(template.match("a://x%A0")).isEmpty();
    }

    @Test
    void a_lower_case_a_is_a_hex_digit() {
      UriTemplate template = UriTemplate.parse("a://{b}");

      assertThat(template.match("a://caf%c3%a9")).contains(Map.of("b", "café"));
    }

    @Test
    void a_non_hex_high_digit_is_malformed() {
      UriTemplate template = UriTemplate.parse("a://{b}");

      assertThat(template.match("a://x%G1")).isEmpty();
    }

    @Test
    void a_non_hex_low_digit_is_malformed() {
      UriTemplate template = UriTemplate.parse("a://{b}");

      assertThat(template.match("a://x%1G")).isEmpty();
    }

    @Test
    void an_escape_cut_short_is_malformed() {
      UriTemplate template = UriTemplate.parse("a://{b}");

      assertThat(template.match("a://x%4")).isEmpty();
    }

    @Test
    void a_run_of_escapes_decodes_to_one_character() {
      UriTemplate template = UriTemplate.parse("a://{b}");

      assertThat(template.match("a://%e2%82%ac1")).contains(Map.of("b", "€1"));
    }
  }
}
