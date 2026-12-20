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

import java.lang.reflect.RecordComponent;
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
import tools.jackson.databind.node.ArrayNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewIdentityTest {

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

  /** A mapper built as clew's wire mapper is, which the key must match byte for byte. */
  private static final JsonMapper WIRE = JsonMapper.builder().build();

  @Nested
  class Anonymous {

    @Test
    void anonymous_has_a_null_key() {
      assertThat(ClewIdentity.ANONYMOUS.key()).isNull();
    }

    @Test
    void anonymous_has_no_issuer_subject_or_claims() {
      assertThat(ClewIdentity.ANONYMOUS.issuer()).isNull();
      assertThat(ClewIdentity.ANONYMOUS.subject()).isNull();
      assertThat(ClewIdentity.ANONYMOUS.claims()).isEmpty();
      assertThat(ClewIdentity.ANONYMOUS.isAnonymous()).isTrue();
    }

    @Test
    void an_identity_with_a_subject_is_not_anonymous() {
      assertThat(new ClewIdentity(null, "bob", Map.of()).isAnonymous()).isFalse();
    }

    @Test
    void anonymous_may_have_null_claims() {
      assertThat(new ClewIdentity(null, null, null)).isEqualTo(ClewIdentity.ANONYMOUS);
    }

    @Test
    void claims_without_a_subject_are_rejected() {
      Map<String, Object> claims = Map.of("email", "u@x");

      assertThatThrownBy(() -> new ClewIdentity(null, null, claims))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("subject");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "\t\n"})
    void a_blank_subject_is_rejected(String subject) {
      Map<String, Object> claims = Map.of();

      assertThatThrownBy(() -> new ClewIdentity(null, subject, claims))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("subject");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "\t\n"})
    void a_blank_issuer_is_rejected(String issuer) {
      Map<String, Object> claims = Map.of();

      assertThatThrownBy(() -> new ClewIdentity(issuer, "alice", claims))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("issuer");
    }

    @Test
    void an_issuer_without_a_subject_is_rejected() {
      Map<String, Object> claims = Map.of();

      assertThatThrownBy(() -> new ClewIdentity("https://kc/realms/a", null, claims))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("subject");
    }
  }

  @Nested
  class Keys {

    @Test
    void an_issuer_and_subject_key_is_a_json_array() {
      ClewIdentity identity = new ClewIdentity("https://kc/realms/a", "u1", Map.of());

      assertThat(identity.key()).isEqualTo("[\"https://kc/realms/a\",\"u1\"]");
    }

    @Test
    void a_subject_without_issuer_keys_on_null_and_the_subject() {
      assertThat(new ClewIdentity(null, "bob", Map.of()).key()).isEqualTo("[null,\"bob\"]");
    }

    @Test
    void keys_are_unambiguous() {
      ClewIdentity first = new ClewIdentity("a\",\"b", "c", Map.of());
      ClewIdentity second = new ClewIdentity("a", "b\",\"c", Map.of());

      assertThat(first.key()).isNotEqualTo(second.key());
    }

    @Test
    void keys_differ_when_a_quote_moves_between_issuer_and_subject() {
      ClewIdentity first = new ClewIdentity("a\"", "b", Map.of());
      ClewIdentity second = new ClewIdentity("a", "\"b", Map.of());

      assertThat(first.key()).isEqualTo("[\"a\\\"\",\"b\"]");
      assertThat(second.key()).isEqualTo("[\"a\",\"\\\"b\"]");
    }

    @Test
    void a_null_issuer_and_the_issuer_null_have_different_keys() {
      ClewIdentity none = new ClewIdentity(null, "bob", Map.of());
      ClewIdentity named = new ClewIdentity("null", "bob", Map.of());

      assertThat(none.key()).isEqualTo("[null,\"bob\"]");
      assertThat(named.key()).isEqualTo("[\"null\",\"bob\"]");
    }

    @Test
    void control_characters_are_escaped_as_json() {
      ClewIdentity identity = new ClewIdentity("\b\f\n\r\t", "\u0000\u001f\\/\u007f", Map.of());

      assertThat(identity.key()).isEqualTo("[\"\\b\\f\\n\\r\\t\",\"\\u0000\\u001F\\\\/\u007f\"]");
    }

    @Test
    void an_issuerless_subject_that_looks_like_a_key_does_not_share_it() {
      ClewIdentity spoof = new ClewIdentity(null, "[\"iss\",\"sub\"]", Map.of());
      ClewIdentity real = new ClewIdentity("iss", "sub", Map.of());

      assertThat(spoof.key()).isNotEqualTo(real.key());
    }

    @Test
    void every_key_is_a_two_element_array() {
      assertThat(new ClewIdentity(null, "bob", Map.of()).key()).startsWith("[").endsWith("]");
      assertThat(new ClewIdentity("iss", "bob", Map.of()).key()).startsWith("[").endsWith("]");
    }

    @Test
    void claims_do_not_change_the_key() {
      ClewIdentity bare = new ClewIdentity("https://kc/realms/a", "u1", Map.of());
      ClewIdentity rich = new ClewIdentity("https://kc/realms/a", "u1", Map.of("email", "u@x"));

      assertThat(rich.key()).isEqualTo(bare.key());
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "plain",
          "https://kc/realms/a",
          "quote \" and backslash \\",
          "a\",\"b",
          "]",
          "\b\f\n\r\t",
          "\u0000\u0001\u001f",
          "\u007f é ✓     😀",
          "</script>"
        })
    void the_key_is_exactly_what_the_wire_mapper_writes(String text) {
      ArrayNode array = WIRE.createArrayNode().add(text).add(text + "-sub");
      ClewIdentity identity = new ClewIdentity(text, text + "-sub", Map.of());

      assertThat(identity.key()).isEqualTo(WIRE.writeValueAsString(array));
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "plain",
          "quote \" and backslash \\",
          "[\"iss\",\"sub\"]",
          "\b\f\n\r\t",
          "\u007f é ✓ 😀"
        })
    void an_issuerless_key_is_exactly_what_the_wire_mapper_writes(String text) {
      ArrayNode array = WIRE.createArrayNode().addNull().add(text);

      assertThat(new ClewIdentity(null, text, Map.of()).key())
          .isEqualTo(WIRE.writeValueAsString(array));
    }

    @Test
    void every_control_character_is_escaped_as_the_wire_mapper_does() {
      StringBuilder controls = new StringBuilder();
      for (char c = 0; c < 0x20; c++) {
        controls.append(c);
      }
      String text = controls.toString();
      ArrayNode array = WIRE.createArrayNode().add(text).add(text);

      assertThat(new ClewIdentity(text, text, Map.of()).key())
          .isEqualTo(WIRE.writeValueAsString(array));
    }
  }

  @Nested
  class Claims {

    @Test
    void claims_are_copied_and_immutable() {
      Map<String, Object> source = new HashMap<>();
      source.put("email", "u@x");
      ClewIdentity identity = new ClewIdentity("https://kc/realms/a", "u1", source);

      source.put("role", "admin");
      Map<String, Object> claims = identity.claims();

      assertThat(claims).containsExactly(Map.entry("email", "u@x"));
      assertThatThrownBy(() -> claims.put("role", "admin"))
          .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void null_claims_become_empty() {
      assertThat(new ClewIdentity(null, "bob", null).claims()).isEmpty();
    }

    @Test
    void a_null_claim_name_is_rejected() {
      Map<String, Object> claims = new HashMap<>();
      claims.put(null, "x");

      assertThatThrownBy(() -> new ClewIdentity(null, "bob", claims))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("name");
    }
  }

  @Nested
  class Claim_kinds {

    private Object kept(Object value) {
      return new ClewIdentity(null, "bob", Map.of("c", value)).claims().get("c");
    }

    @Test
    void strings_and_booleans_stay() {
      assertThat(kept("text")).isEqualTo("text");
      assertThat(kept(Boolean.TRUE)).isEqualTo(true);
    }

    @Test
    void integral_numbers_become_longs() {
      assertThat(kept(7)).isEqualTo(7L);
      assertThat(kept((short) 3)).isEqualTo(3L);
      assertThat(kept((byte) 2)).isEqualTo(2L);
      assertThat(kept(5_000_000_000L)).isEqualTo(5_000_000_000L);
    }

    @Test
    void a_big_integer_claim_that_fits_becomes_a_long() {
      assertThat(kept(BigInteger.TEN)).isEqualTo(10L);
      assertThat(kept(BigInteger.valueOf(Long.MAX_VALUE))).isEqualTo(Long.MAX_VALUE);
      assertThat(kept(BigInteger.valueOf(Long.MIN_VALUE))).isEqualTo(Long.MIN_VALUE);
    }

    @Test
    void an_integer_beyond_long_is_refused() {
      Map<String, Object> claims =
          Map.of("huge", BigInteger.valueOf(Long.MAX_VALUE).add(BigInteger.ONE));

      assertThatThrownBy(() -> new ClewIdentity(null, "bob", claims))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("huge")
          .hasMessageContaining("java.math.BigInteger");
    }

    @Test
    void fractions_become_doubles() {
      assertThat(kept(2.5f)).isEqualTo(2.5d);
      assertThat(kept(0.25d)).isEqualTo(0.25d);
      assertThat(kept(2.0d)).isEqualTo(2.0d);
    }

    @Test
    void a_list_of_strings_is_copied_and_immutable() {
      List<String> source = new ArrayList<>(List.of("a", "b"));
      Object kept = kept(source);

      source.add("c");

      assertThat(kept)
          .isEqualTo(List.of("a", "b"))
          .isInstanceOfSatisfying(
              List.class,
              list ->
                  assertThatThrownBy(list::clear)
                      .isInstanceOf(UnsupportedOperationException.class));
    }

    @Test
    void an_empty_list_is_a_list_of_strings() {
      assertThat(kept(List.of())).isEqualTo(List.of());
    }

    @ParameterizedTest
    @MethodSource("org.jwcarman.clew.api.ClewIdentityTest#notClaims")
    void any_other_value_is_rejected_naming_the_claim(Object value) {
      Map<String, Object> claims = new HashMap<>();
      claims.put("odd", value);

      assertThatThrownBy(() -> new ClewIdentity(null, "bob", claims))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("odd");
    }

    @Test
    void a_rejection_never_shows_the_value() {
      Map<String, Object> claims = Map.of("odd", Map.of("secret", "hunter2"));

      assertThatThrownBy(() -> new ClewIdentity(null, "bob", claims))
          .hasMessageNotContaining("hunter2");
    }
  }

  @Nested
  class Text {

    @Test
    void to_string_shows_the_issuer_and_subject() {
      ClewIdentity identity = new ClewIdentity("https://kc/realms/a", "u1", Map.of());

      assertThat(identity).hasToString("ClewIdentity[issuer=https://kc/realms/a, subject=u1]");
    }

    @Test
    void to_string_never_shows_the_claims() {
      ClewIdentity identity =
          new ClewIdentity("https://kc/realms/a", "u1", Map.of("email", "secret@example.com"));

      assertThat(identity.toString()).doesNotContain("secret@example.com").doesNotContain("email");
    }
  }

  @Nested
  class Shape {

    @Test
    void the_identity_holds_no_token() {
      List<String> components =
          Arrays.stream(ClewIdentity.class.getRecordComponents())
              .map(RecordComponent::getName)
              .toList();

      assertThat(components).containsExactly("issuer", "subject", "claims");
    }
  }
}
