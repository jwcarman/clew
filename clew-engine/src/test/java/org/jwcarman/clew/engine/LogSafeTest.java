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
package org.jwcarman.clew.engine;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class LogSafeTest {

  @Nested
  class Client_strings {

    @Test
    void a_plain_string_is_unchanged() {
      assertThat(LogSafe.clientString("tools/call")).isEqualTo("tools/call");
    }

    @Test
    void a_clean_value_is_returned_as_is() {
      String clean = new StringBuilder("tools").append("/call").toString();

      assertThat(LogSafe.clientString(clean)).isSameAs(clean);
      assertThat(LogSafe.clientString(clean, clean.length())).isSameAs(clean);
    }

    @Test
    void null_is_written_as_null() {
      assertThat(LogSafe.clientString(null)).isEqualTo("null");
    }

    @Test
    void control_characters_are_stripped_so_a_line_cannot_be_forged() {
      assertThat(LogSafe.clientString("tools/call\r\n2026-12-18 ERROR forged\u0000\u001b[31m"))
          .isEqualTo("tools/call2026-12-18 ERROR forged[31m");
    }

    @Test
    void unicode_line_separators_are_stripped() {
      assertThat(LogSafe.clientString("a\u2028b\u2029c\u0085d")).isEqualTo("abcd");
    }

    @Test
    void a_long_string_is_truncated_to_the_limit_with_a_marker() {
      String safe = LogSafe.clientString("x".repeat(500));

      assertThat(safe).hasSize(LogSafe.MAX_LENGTH + 3).startsWith("xxx").endsWith("...");
    }

    @Test
    void a_string_exactly_at_the_limit_is_kept_whole() {
      String exact = "y".repeat(LogSafe.MAX_LENGTH);

      assertThat(LogSafe.clientString(exact)).isEqualTo(exact);
    }

    @Test
    void a_caller_may_choose_another_limit() {
      assertThat(LogSafe.clientString("ab\ncdef", 3)).isEqualTo("abc...");
      assertThat(LogSafe.clientString("abc", 3)).isEqualTo("abc");
      assertThat(LogSafe.clientString(null, 3)).isEqualTo("null");
    }
  }
}
