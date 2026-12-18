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
class ParamHeadersTest {

  @Nested
  class Literal_values {

    @Test
    void literal_value_is_itself() {
      assertThat(ParamHeaders.decode("us-west1")).contains("us-west1");
    }

    @Test
    void an_empty_value_is_itself() {
      assertThat(ParamHeaders.decode("")).contains("");
    }

    @Test
    void inner_spaces_and_tabs_are_kept() {
      assertThat(ParamHeaders.decode("us west\t1")).contains("us west\t1");
    }

    @Test
    void missing_suffix_is_literal() {
      assertThat(ParamHeaders.decode("=?base64?SGVsbG8=")).contains("=?base64?SGVsbG8=");
    }

    @Test
    void missing_prefix_is_literal() {
      assertThat(ParamHeaders.decode("SGVsbG8=")).contains("SGVsbG8=");
    }

    @Test
    void overlapping_markers_are_literal() {
      assertThat(ParamHeaders.decode("=?base64?=")).contains("=?base64?=");
    }

    @Test
    void the_markers_are_case_sensitive() {
      assertThat(ParamHeaders.decode("=?BASE64?SGVsbG8=?=")).contains("=?BASE64?SGVsbG8=?=");
    }

    @Test
    void a_non_ascii_character_is_invalid() {
      assertThat(ParamHeaders.decode("café")).isEmpty();
    }

    @Test
    void a_control_character_is_invalid() {
      assertThat(ParamHeaders.decode("line1\nline2")).isEmpty();
    }
  }

  @Nested
  class Base64_values {

    @Test
    void valid_base64_decodes() {
      assertThat(ParamHeaders.decode("=?base64?SGVsbG8=?=")).contains("Hello");
    }

    @Test
    void utf8_is_decoded() {
      assertThat(ParamHeaders.decode("=?base64?SGVsbG8sIOS4lueVjA==?=")).contains("Hello, 世界");
    }

    @Test
    void the_sentinel_itself_can_be_encoded() {
      assertThat(ParamHeaders.decode("=?base64?PT9iYXNlNjQ/bGl0ZXJhbD89?="))
          .contains("=?base64?literal?=");
    }

    @Test
    void an_empty_payload_is_the_empty_string() {
      assertThat(ParamHeaders.decode("=?base64??=")).contains("");
    }

    @Test
    void missing_padding_is_invalid() {
      assertThat(ParamHeaders.decode("=?base64?SGVsbG8?=")).isEmpty();
    }

    @Test
    void non_alphabet_is_invalid() {
      assertThat(ParamHeaders.decode("=?base64?SGVs!!!bG8=?=")).isEmpty();
    }

    @Test
    void the_url_safe_alphabet_is_invalid() {
      assertThat(ParamHeaders.decode("=?base64?_-8=?=")).isEmpty();
    }

    @Test
    void non_zero_trailing_bits_are_invalid() {
      assertThat(ParamHeaders.decode("=?base64?SGVsbG9=?=")).isEmpty();
    }

    @Test
    void malformed_utf8_is_invalid() {
      assertThat(ParamHeaders.decode("=?base64?/w==?=")).isEmpty();
    }
  }
}
