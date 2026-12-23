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
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewIdentityTest {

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
      assertThat(ClewIdentity.ANONYMOUS.claims()).isSameAs(ClewClaims.NONE);
      assertThat(ClewIdentity.ANONYMOUS.isAnonymous()).isTrue();
    }

    @Test
    void an_identity_with_a_subject_is_not_anonymous() {
      assertThat(new ClewIdentity(null, "bob", ClewClaims.NONE).isAnonymous()).isFalse();
    }

    @Test
    void anonymous_may_have_null_claims() {
      assertThat(new ClewIdentity(null, null, null)).isEqualTo(ClewIdentity.ANONYMOUS);
    }

    @Test
    void claims_without_a_subject_are_rejected() {
      ClewClaims claims = ClewClaims.of(Map.of("email", "u@x"));

      assertThatThrownBy(() -> new ClewIdentity(null, null, claims))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("subject");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "\t\n"})
    void a_blank_subject_is_rejected(String subject) {
      assertThatThrownBy(() -> new ClewIdentity(null, subject, ClewClaims.NONE))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("subject");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "\t\n"})
    void a_blank_issuer_is_rejected(String issuer) {
      assertThatThrownBy(() -> new ClewIdentity(issuer, "alice", ClewClaims.NONE))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("issuer");
    }

    @Test
    void an_issuer_without_a_subject_is_rejected() {
      assertThatThrownBy(() -> new ClewIdentity("https://kc/realms/a", null, ClewClaims.NONE))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("subject");
    }
  }

  @Nested
  class Keys {

    @Test
    void an_issuer_and_subject_key_is_a_json_array() {
      ClewIdentity identity = new ClewIdentity("https://kc/realms/a", "u1", ClewClaims.NONE);

      assertThat(identity.key()).isEqualTo("[\"https://kc/realms/a\",\"u1\"]");
    }

    @Test
    void a_subject_without_issuer_keys_on_null_and_the_subject() {
      assertThat(new ClewIdentity(null, "bob", ClewClaims.NONE).key()).isEqualTo("[null,\"bob\"]");
    }

    @Test
    void keys_are_unambiguous() {
      ClewIdentity first = new ClewIdentity("a\",\"b", "c", ClewClaims.NONE);
      ClewIdentity second = new ClewIdentity("a", "b\",\"c", ClewClaims.NONE);

      assertThat(first.key()).isNotEqualTo(second.key());
    }

    @Test
    void keys_differ_when_a_quote_moves_between_issuer_and_subject() {
      ClewIdentity first = new ClewIdentity("a\"", "b", ClewClaims.NONE);
      ClewIdentity second = new ClewIdentity("a", "\"b", ClewClaims.NONE);

      assertThat(first.key()).isEqualTo("[\"a\\\"\",\"b\"]");
      assertThat(second.key()).isEqualTo("[\"a\",\"\\\"b\"]");
    }

    @Test
    void a_null_issuer_and_the_issuer_null_have_different_keys() {
      ClewIdentity none = new ClewIdentity(null, "bob", ClewClaims.NONE);
      ClewIdentity named = new ClewIdentity("null", "bob", ClewClaims.NONE);

      assertThat(none.key()).isEqualTo("[null,\"bob\"]");
      assertThat(named.key()).isEqualTo("[\"null\",\"bob\"]");
    }

    @Test
    void control_characters_are_escaped_as_json() {
      ClewIdentity identity =
          new ClewIdentity("\b\f\n\r\t", "\u0000\u001f\\/\u007f", ClewClaims.NONE);

      assertThat(identity.key()).isEqualTo("[\"\\b\\f\\n\\r\\t\",\"\\u0000\\u001F\\\\/\u007f\"]");
    }

    @Test
    void an_issuerless_subject_that_looks_like_a_key_does_not_share_it() {
      ClewIdentity spoof = new ClewIdentity(null, "[\"iss\",\"sub\"]", ClewClaims.NONE);
      ClewIdentity real = new ClewIdentity("iss", "sub", ClewClaims.NONE);

      assertThat(spoof.key()).isNotEqualTo(real.key());
    }

    @Test
    void every_key_is_a_two_element_array() {
      assertThat(new ClewIdentity(null, "bob", ClewClaims.NONE).key())
          .startsWith("[")
          .endsWith("]");
      assertThat(new ClewIdentity("iss", "bob", ClewClaims.NONE).key())
          .startsWith("[")
          .endsWith("]");
    }

    @Test
    void claims_do_not_change_the_key() {
      ClewIdentity bare = new ClewIdentity("https://kc/realms/a", "u1", ClewClaims.NONE);
      ClewIdentity rich =
          new ClewIdentity("https://kc/realms/a", "u1", ClewClaims.of(Map.of("email", "u@x")));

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
      ClewIdentity identity = new ClewIdentity(text, text + "-sub", ClewClaims.NONE);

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

      assertThat(new ClewIdentity(null, text, ClewClaims.NONE).key())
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

      assertThat(new ClewIdentity(text, text, ClewClaims.NONE).key())
          .isEqualTo(WIRE.writeValueAsString(array));
    }
  }

  @Nested
  class Claims {

    @Test
    void the_claims_are_held_as_given() {
      ClewClaims claims = ClewClaims.of(Map.of("email", "u@x"));

      assertThat(new ClewIdentity("https://kc/realms/a", "u1", claims).claims()).isSameAs(claims);
    }

    @Test
    void null_claims_become_none() {
      assertThat(new ClewIdentity(null, "bob", null).claims()).isSameAs(ClewClaims.NONE);
    }
  }

  @Nested
  class Text {

    @Test
    void to_string_shows_the_issuer_and_subject() {
      ClewIdentity identity = new ClewIdentity("https://kc/realms/a", "u1", ClewClaims.NONE);

      assertThat(identity).hasToString("ClewIdentity[issuer=https://kc/realms/a, subject=u1]");
    }

    @Test
    void to_string_never_shows_the_claims() {
      ClewIdentity identity =
          new ClewIdentity(
              "https://kc/realms/a", "u1", ClewClaims.of(Map.of("email", "secret@example.com")));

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
