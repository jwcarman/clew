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

package org.jwcarman.clew.autoconfigure.skills;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigInteger;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class PlainScalarsTest {

  @Nested
  class Timestamps {

    @ParameterizedTest
    @ValueSource(
        strings = {
          "2001-12-14",
          "2001-12-14t21:59:43.10",
          "2001-12-14 21:59:43.10",
          "2001-12-14T21:59:43",
          "2001-12-14 21:59:43.10 -5",
          "2001-12-14T21:59:43Z",
          "2001-12-14 21:59:43 +05:30",
          "2001-12-14T21:59:43.10-05:00"
        })
    void a_date_or_a_timestamp_with_or_without_a_zone_is_a_timestamp(String plain) {
      assertThat(PlainScalars.isTimestamp(plain)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "2001-12-1",
          "2001-12-14T21:59",
          "2001-12-14T21:59:43 junk",
          "2001-12-14T21:59:43junk",
          "2001-12-14T21:59:43Zjunk",
          "not a date"
        })
    void anything_else_is_not_a_timestamp(String plain) {
      assertThat(PlainScalars.isTimestamp(plain)).isFalse();
    }
  }

  @Nested
  class Ambiguity {

    @ParameterizedTest
    @ValueSource(
        strings = {
          "yes", "Y", "=", "010", "0o17", "0b101", "+0x1F", "0x1_F", "1_000", "1e5", "1E5", "1e+5",
          "1E-5", "1.5e3", "1.5E3", "+.5"
        })
    void a_scalar_yaml_1_1_and_the_core_schema_read_differently_is_ambiguous(String plain) {
      assertThat(PlainScalars.isAmbiguous(plain)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "1_0e3", "1_0E3", "-1_0e-3", "1_e5", "0_1e5", "1__.e5", "1_0.5", "._5", "._", "-._",
          "+._5e3", "._5E-3", ".5_"
        })
    void a_string_in_the_core_schema_that_classic_snakeyaml_reads_as_a_float_is_ambiguous(
        String plain) {
      assertThat(PlainScalars.isAmbiguous(plain)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "1.2.3", "0.1.0", "-foo", ".hidden", "._x", "1e", "1_0e", "1.5e", "1_0e3x", "._5e", "e5"
        })
    void a_string_no_reading_takes_for_a_number_is_not_ambiguous(String plain) {
      assertThat(PlainScalars.isAmbiguous(plain)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(
        strings = {"12", "0", "1.5", "-0.25", "1.5e+3", "1.5E-3", "2.5e-7", "plain text", "true"})
    void a_scalar_every_reading_agrees_on_is_not_ambiguous(String plain) {
      assertThat(PlainScalars.isAmbiguous(plain)).isFalse();
    }
  }

  @Nested
  class Finiteness {

    @ParameterizedTest
    @ValueSource(
        strings = {".inf", "-.inf", "+.Inf", ".INF", ".nan", ".NaN", ".NAN", "1e999", "-1e999"})
    void infinities_and_not_a_number_are_not_finite(String plain) {
      assertThat(PlainScalars.isNotFinite(plain)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.5", "1e5", "12", "inf", "nan", "text"})
    void finite_numbers_and_words_are_finite(String plain) {
      assertThat(PlainScalars.isNotFinite(plain)).isFalse();
    }

    @Test
    void an_integer_too_big_for_a_double_is_still_finite() {
      assertThat(PlainScalars.isNotFinite("9".repeat(400))).isFalse();
    }
  }

  @Nested
  class Resolving {

    @Test
    void words_resolve_to_null_and_booleans() {
      assertThat(PlainScalars.resolve("null")).isNull();
      assertThat(PlainScalars.resolve("")).isNull();
      assertThat(PlainScalars.resolve("True")).isEqualTo(Boolean.TRUE);
      assertThat(PlainScalars.resolve("FALSE")).isEqualTo(Boolean.FALSE);
    }

    @Test
    void integers_resolve_to_a_long_until_a_long_cannot_hold_them() {
      assertThat(PlainScalars.resolve("-7")).isEqualTo(-7L);
      assertThat(PlainScalars.resolve("9223372036854775807")).isEqualTo(Long.MAX_VALUE);
      assertThat(PlainScalars.resolve("9223372036854775808"))
          .isEqualTo(new BigInteger("9223372036854775808"));
    }

    @Test
    void a_hexadecimal_resolves_to_its_value() {
      assertThat(PlainScalars.resolve("0x1F")).isEqualTo(31L);
      assertThat(PlainScalars.resolve("0xFFFFFFFFFFFFFFFF"))
          .isEqualTo(new BigInteger("18446744073709551615"));
    }

    @Test
    void floats_resolve_to_a_double_and_anything_else_to_itself() {
      assertThat(PlainScalars.resolve("1.5")).isEqualTo(1.5);
      assertThat(PlainScalars.resolve(".5e1")).isEqualTo(5.0);
      assertThat(PlainScalars.resolve("plain text")).isEqualTo("plain text");
    }
  }
}
