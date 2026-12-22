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
package org.jwcarman.clew.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewClaimsTest {

  /** One claim of each kind. */
  private static final ClewClaims CLAIMS =
      ClewClaims.of(
          Map.of(
              "text",
              "u@x",
              "flag",
              true,
              "whole",
              7L,
              "fraction",
              0.5,
              "list",
              List.of("a", "b")));

  /** Values no claim may hold. */
  static List<Object> notClaims() {
    List<Object> values = new ArrayList<>();
    values.add(null);
    values.add(Map.of("k", "v"));
    values.add(Instant.EPOCH);
    values.add(new BigDecimal("1.5"));
    values.add(BigInteger.valueOf(Long.MIN_VALUE).subtract(BigInteger.ONE));
    values.add('c');
    values.add(new Object());
    values.add(Double.NaN);
    values.add(Double.POSITIVE_INFINITY);
    values.add(Float.NEGATIVE_INFINITY);
    values.add(List.of("a", 1));
    values.add(Arrays.asList("a", null));
    values.add(Set.of("a"));
    return values;
  }

  @Nested
  class Typed_getters {

    @Test
    void each_getter_reads_its_own_kind() {
      assertThat(CLAIMS.getString("text")).contains("u@x");
      assertThat(CLAIMS.getBoolean("flag")).contains(true);
      assertThat(CLAIMS.getLong("whole")).contains(7L);
      assertThat(CLAIMS.getDouble("fraction")).contains(0.5);
      assertThat(CLAIMS.getStrings("list")).containsExactly("a", "b");
    }

    @Test
    void an_absent_claim_is_empty() {
      assertThat(CLAIMS.getString("absent")).isEmpty();
      assertThat(CLAIMS.getBoolean("absent")).isEmpty();
      assertThat(CLAIMS.getLong("absent")).isEmpty();
      assertThat(CLAIMS.getDouble("absent")).isEmpty();
      assertThat(CLAIMS.getStrings("absent")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"flag", "whole", "fraction", "list"})
    void another_kind_is_not_a_string(String name) {
      assertThat(CLAIMS.getString(name)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"text", "whole", "fraction", "list"})
    void another_kind_is_not_a_boolean(String name) {
      assertThat(CLAIMS.getBoolean(name)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"text", "flag", "fraction", "list"})
    void another_kind_is_not_a_long(String name) {
      assertThat(CLAIMS.getLong(name)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"text", "flag", "whole", "list"})
    void another_kind_is_not_a_double(String name) {
      assertThat(CLAIMS.getDouble(name)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"flag", "whole", "fraction"})
    void another_kind_is_no_strings(String name) {
      assertThat(CLAIMS.getStrings(name)).isEmpty();
    }

    @Test
    void a_single_string_reads_as_a_list_of_one() {
      assertThat(CLAIMS.getStrings("text")).containsExactly("u@x");
    }

    @ParameterizedTest
    @ValueSource(strings = {"text", "list", "absent"})
    void the_strings_cannot_be_changed(String name) {
      List<String> strings = CLAIMS.getStrings(name);

      assertThatThrownBy(() -> strings.add("c")).isInstanceOf(UnsupportedOperationException.class);
    }
  }

  @Nested
  class Kinds {

    @Test
    void integral_numbers_become_longs() {
      ClewClaims claims = ClewClaims.of(Map.of("i", 7, "s", (short) 3, "b", (byte) 2));

      assertThat(claims.getLong("i")).contains(7L);
      assertThat(claims.getLong("s")).contains(3L);
      assertThat(claims.getLong("b")).contains(2L);
    }

    @ParameterizedTest
    @ValueSource(longs = {10, Long.MAX_VALUE, Long.MIN_VALUE})
    void a_big_integer_claim_that_fits_becomes_a_long(long value) {
      ClewClaims claims = ClewClaims.of(Map.of("c", BigInteger.valueOf(value)));

      assertThat(claims.getLong("c")).contains(value);
    }

    @Test
    void fractions_become_doubles() {
      ClewClaims claims = ClewClaims.of(Map.of("float", 2.5f, "whole", 2.0d));

      assertThat(claims.getDouble("float")).contains(2.5d);
      assertThat(claims.getDouble("whole")).contains(2.0d);
      assertThat(claims.getLong("whole")).isEmpty();
    }

    @Test
    void a_list_of_strings_is_copied() {
      List<String> source = new ArrayList<>(List.of("a", "b"));
      ClewClaims claims = ClewClaims.of(Map.of("c", source));

      source.add("c");

      assertThat(claims.getStrings("c")).containsExactly("a", "b");
    }

    @Test
    void an_empty_list_is_a_list_of_strings() {
      ClewClaims claims = ClewClaims.of(Map.of("c", List.of()));

      assertThat(claims.names()).containsExactly("c");
      assertThat(claims.getStrings("c")).isEmpty();
    }
  }

  @Nested
  class Refusals {

    @Test
    void an_integer_beyond_long_is_refused() {
      Map<String, Object> claims =
          Map.of("huge", BigInteger.valueOf(Long.MAX_VALUE).add(BigInteger.ONE));

      assertThatThrownBy(() -> ClewClaims.of(claims))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage(
              "The claim 'huge' holds a java.math.BigInteger, which no claim may hold: claims are"
                  + " strings, booleans, integers within a long, finite numbers and lists of"
                  + " strings");
    }

    @Test
    void a_null_value_is_refused() {
      Map<String, Object> claims = new HashMap<>();
      claims.put("odd", null);

      assertThatThrownBy(() -> ClewClaims.of(claims))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage(
              "The claim 'odd' holds null, which no claim may hold: claims are strings, booleans,"
                  + " integers within a long, finite numbers and lists of strings");
    }

    @ParameterizedTest
    @MethodSource("org.jwcarman.clew.api.ClewClaimsTest#notClaims")
    void any_other_value_is_refused_naming_the_claim(Object value) {
      Map<String, Object> claims = new HashMap<>();
      claims.put("odd", value);

      assertThatThrownBy(() -> ClewClaims.of(claims))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("odd");
    }

    @Test
    void a_refusal_never_shows_the_value() {
      Map<String, Object> claims = Map.of("odd", Map.of("secret", "hunter2"));

      assertThatThrownBy(() -> ClewClaims.of(claims)).hasMessageNotContaining("hunter2");
    }

    @Test
    void a_null_name_is_refused() {
      Map<String, Object> claims = new HashMap<>();
      claims.put(null, "x");

      assertThatThrownBy(() -> ClewClaims.of(claims))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage("A claim's name must not be null");
    }
  }

  @Nested
  class Contents {

    @Test
    void no_map_is_no_claims() {
      assertThat(ClewClaims.of(null)).isSameAs(ClewClaims.NONE);
    }

    @Test
    void none_is_empty() {
      assertThat(ClewClaims.NONE.isEmpty()).isTrue();
      assertThat(ClewClaims.NONE.names()).isEmpty();
      assertThat(ClewClaims.NONE.asMap()).isEmpty();
    }

    @Test
    void names_are_the_claims_held() {
      Set<String> names = CLAIMS.names();

      assertThat(CLAIMS.isEmpty()).isFalse();
      assertThat(names).containsExactlyInAnyOrder("text", "flag", "whole", "fraction", "list");
      assertThatThrownBy(() -> names.remove("text"))
          .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void the_source_map_is_copied() {
      Map<String, Object> source = new HashMap<>(Map.of("email", "u@x"));
      ClewClaims claims = ClewClaims.of(source);

      source.put("role", "admin");

      assertThat(claims.names()).containsExactly("email");
    }

    @Test
    void the_map_view_holds_each_claim_in_its_kind() {
      assertThat(CLAIMS.asMap())
          .containsOnly(
              Map.entry("text", "u@x"),
              Map.entry("flag", true),
              Map.entry("whole", 7L),
              Map.entry("fraction", 0.5),
              Map.entry("list", List.of("a", "b")));
    }

    @Test
    void the_map_view_cannot_be_changed() {
      Map<String, Object> view = CLAIMS.asMap();

      assertThatThrownBy(() -> view.put("role", "admin"))
          .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void equality_is_by_content() {
      ClewClaims seven = ClewClaims.of(Map.of("level", 7));

      assertThat(seven)
          .isEqualTo(ClewClaims.of(Map.of("level", 7L)))
          .hasSameHashCodeAs(ClewClaims.of(Map.of("level", 7L)))
          .isNotEqualTo(ClewClaims.of(Map.of("level", 8L)))
          .isNotEqualTo(ClewClaims.of(Map.of("level", 7.0)))
          .isNotEqualTo(Map.of("level", 7L));
      assertThat(ClewClaims.of(Map.of())).isEqualTo(ClewClaims.NONE);
    }

    @Test
    void to_string_shows_names_but_no_values() {
      ClewClaims claims = ClewClaims.of(Map.of("role", "admin", "email", "secret@example.com"));

      assertThat(claims).hasToString("ClewClaims[email, role]");
      assertThat(ClewClaims.NONE).hasToString("ClewClaims[]");
    }
  }

  /** The application's mapper may write or read an identity, in a tool's result or a step's. */
  @Nested
  class Json {

    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    void claims_are_written_as_a_plain_object() {
      ClewClaims claims = ClewClaims.of(Map.of("groups", List.of("a", "b")));

      assertThat(mapper.writeValueAsString(claims)).isEqualTo("{\"groups\":[\"a\",\"b\"]}");
      assertThat(mapper.writeValueAsString(ClewClaims.NONE)).isEqualTo("{}");
    }

    @Test
    void claims_come_back_equal() {
      String json = mapper.writeValueAsString(CLAIMS);

      assertThat(mapper.readValue(json, ClewClaims.class)).isEqualTo(CLAIMS);
    }

    @Test
    void an_identity_keeps_its_json() {
      ClewIdentity identity =
          new ClewIdentity("https://kc/realms/a", "u1", ClewClaims.of(Map.of("level", 3)));
      String json = mapper.writeValueAsString(identity);

      assertThat(json)
          .isEqualTo(
              "{\"issuer\":\"https://kc/realms/a\",\"subject\":\"u1\",\"claims\":{\"level\":3},"
                  + "\"anonymous\":false}");
      assertThat(mapper.readValue(json, ClewIdentity.class)).isEqualTo(identity);
    }
  }
}
