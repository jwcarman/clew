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
package org.jwcarman.clew.engine.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.ClewClaims;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.engine.encryption.EncryptionKeys;
import org.jwcarman.clew.engine.encryption.Sealer;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EventCursorsTest {

  private static final String EVENT = "order.created";
  private static final ClewIdentity ALICE = identity("https://issuer.example", "alice");

  private final JsonMapper wire = JsonRpcCodec.wireMapper();
  private final String key = key();
  private final Sealer sealer = new Sealer(EncryptionKeys.of(key, List.of()));
  private final EventCursors cursors = new EventCursors(sealer, wire);
  private final JsonNode position =
      wire.createObjectNode().put("offset", 42).put("score", new BigDecimal("12.50"));
  private final CursorBinding binding =
      CursorBinding.of(EVENT, object("{\"region\":\"eu\"}"), ALICE);

  private static ClewIdentity identity(String issuer, String subject) {
    return new ClewIdentity(issuer, subject, ClewClaims.NONE);
  }

  private static String key() {
    byte[] bytes = new byte[32];
    new SecureRandom().nextBytes(bytes);
    return Base64.getEncoder().encodeToString(bytes);
  }

  private ObjectNode object(String json) {
    return (ObjectNode) wire.readTree(json);
  }

  @Nested
  class Binding {

    private void assertOpensOnlyForItsOwn(CursorBinding own, CursorBinding other) {
      String cursor = cursors.seal(own, position);

      assertThat(cursors.open(own, cursor)).isPresent();
      assertThat(cursors.open(other, cursor)).isEmpty();
    }

    @Test
    void a_cursor_opens_for_its_own_binding() {
      String cursor = cursors.seal(binding, position);

      // Every digit of the position comes back: 12.50, not 12.5.
      assertThat(cursors.open(binding, cursor))
          .hasValueSatisfying(
              opened -> assertThat(opened).hasToString("{\"offset\":42,\"score\":12.50}"));
    }

    @Test
    void a_cursor_does_not_open_for_other_arguments() {
      assertOpensOnlyForItsOwn(
          binding, CursorBinding.of(EVENT, object("{\"region\":\"us\"}"), ALICE));
    }

    @Test
    void a_cursor_does_not_open_for_another_event() {
      assertOpensOnlyForItsOwn(
          binding, CursorBinding.of("order.deleted", object("{\"region\":\"eu\"}"), ALICE));
    }

    @Test
    void a_cursor_does_not_open_for_another_subject() {
      assertOpensOnlyForItsOwn(
          CursorBinding.of(EVENT, null, ALICE),
          CursorBinding.of(EVENT, null, identity(ALICE.issuer(), "bob")));
    }

    @Test
    void a_cursor_does_not_open_for_the_same_subject_of_another_issuer() {
      assertOpensOnlyForItsOwn(
          CursorBinding.of(EVENT, null, ALICE),
          CursorBinding.of(EVENT, null, identity("https://other.example", ALICE.subject())));
    }

    @Test
    void an_anonymous_cursor_does_not_open_for_a_named_caller() {
      CursorBinding anonymous = CursorBinding.of(EVENT, null, ClewIdentity.ANONYMOUS);

      assertOpensOnlyForItsOwn(anonymous, CursorBinding.of(EVENT, null, ALICE));
      assertOpensOnlyForItsOwn(CursorBinding.of(EVENT, null, ALICE), anonymous);
    }

    @Test
    void a_caller_named_null_is_not_anonymous() {
      assertOpensOnlyForItsOwn(
          CursorBinding.of(EVENT, null, ClewIdentity.ANONYMOUS),
          CursorBinding.of(EVENT, null, identity(null, "null")));
    }

    @Test
    void claims_take_no_part() {
      ClewIdentity claimed =
          new ClewIdentity(ALICE.issuer(), ALICE.subject(), ClewClaims.of(Map.of("tier", "gold")));

      assertThat(CursorBinding.of(EVENT, null, claimed))
          .isEqualTo(CursorBinding.of(EVENT, null, ALICE));
    }

    // An identity cannot hold an issuer without a subject, so ("a", null) is checked as digests.
    @Test
    void the_digest_is_over_the_canonical_array_of_all_four_values()
        throws GeneralSecurityException {
      ObjectNode arguments = object("{\"b\":1,\"a\":\"é\"}");

      assertThat(CursorBinding.of(EVENT, arguments, ALICE).digest())
          .isEqualTo(
              sha256(
                  "[\"order.created\",{\"a\":\"é\",\"b\":1},\"https://issuer.example\",\"alice\"]"));
      assertThat(CursorBinding.of(EVENT, null, identity(null, "a")).digest())
          .isEqualTo(sha256("[\"order.created\",{},null,\"a\"]"))
          .isNotEqualTo(sha256("[\"order.created\",{},\"a\",null]"));
    }

    @Test
    void an_issuer_and_subject_pair_is_not_confused_with_another_pair() {
      assertOpensOnlyForItsOwn(
          CursorBinding.of(EVENT, null, identity("a", "b\",\"c")),
          CursorBinding.of(EVENT, null, identity("a\",\"b", "c")));
      assertOpensOnlyForItsOwn(
          CursorBinding.of(EVENT, null, identity(null, "a")),
          CursorBinding.of(EVENT, null, identity("null", "a")));
      assertOpensOnlyForItsOwn(
          CursorBinding.of(EVENT, null, identity("a", "b")),
          CursorBinding.of(EVENT, null, identity("b", "a")));
    }

    @Test
    void argument_key_order_does_not_matter() {
      CursorBinding one =
          CursorBinding.of(EVENT, object("{\"a\":{\"x\":1,\"y\":2},\"b\":3}"), ALICE);
      CursorBinding two =
          CursorBinding.of(EVENT, object("{\"b\":3,\"a\":{\"y\":2,\"x\":1}}"), ALICE);

      assertThat(cursors.open(two, cursors.seal(one, position))).isPresent();
    }

    @Test
    void absent_arguments_are_an_empty_object() {
      assertThat(CursorBinding.of(EVENT, null, ALICE))
          .isEqualTo(CursorBinding.of(EVENT, object("{}"), ALICE));
    }

    @Test
    void an_integer_and_the_same_number_with_a_fraction_are_other_arguments() {
      assertOpensOnlyForItsOwn(
          CursorBinding.of(EVENT, object("{\"n\":1}"), ALICE),
          CursorBinding.of(EVENT, object("{\"n\":1.0}"), ALICE));
    }

    @Test
    void large_arguments_still_give_a_cursor_that_opens() {
      ObjectNode arguments = wire.createObjectNode().put("filter", "x".repeat(10_000));
      CursorBinding large = CursorBinding.of(EVENT, arguments, ALICE);

      assertThat(cursors.open(large, cursors.seal(large, position))).isPresent();
    }

    private static String sha256(String text) throws GeneralSecurityException {
      return Base64.getUrlEncoder()
          .withoutPadding()
          .encodeToString(
              MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    }
  }

  @Nested
  class Tokens {

    @Test
    void a_cursor_sealed_under_a_previous_key_opens() {
      String cursor = cursors.seal(binding, position);
      EventCursors rotated =
          new EventCursors(new Sealer(EncryptionKeys.of(key(), List.of(key))), wire);

      assertThat(rotated.open(binding, cursor)).isPresent();
    }

    @Test
    void a_cursor_sealed_under_a_removed_key_is_empty() {
      String cursor = cursors.seal(binding, position);
      EventCursors other = new EventCursors(new Sealer(EncryptionKeys.of(key(), List.of())), wire);

      assertThat(other.open(binding, cursor)).isEmpty();
    }

    @Test
    void a_tampered_cursor_is_empty() {
      byte[] bytes = Base64.getUrlDecoder().decode(cursors.seal(binding, position));

      for (int i = 0; i < bytes.length; i++) {
        byte[] copy = bytes.clone();
        copy[i] ^= 0x01;
        String tampered = Base64.getUrlEncoder().withoutPadding().encodeToString(copy);
        assertThat(cursors.open(binding, tampered)).as("byte %d flipped", i).isEmpty();
      }
    }

    @Test
    void a_truncated_cursor_is_empty() {
      String cursor = cursors.seal(binding, position);

      for (int length = 0; length < cursor.length(); length++) {
        assertThat(cursors.open(binding, cursor.substring(0, length)))
            .as("first %d characters", length)
            .isEmpty();
      }
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", " ", "not base64!", "====", "é", "Ag", "\u0000"})
    void text_that_is_not_a_cursor_is_empty(String cursor) {
      assertThat(cursors.open(binding, cursor)).isEmpty();
    }
  }

  @Nested
  class Length_limit {

    /** A string position of {@code length} characters. */
    private JsonNode text(int length) {
      return wire.getNodeFactory().stringNode("s".repeat(length));
    }

    /** The longest string position that still fits: 3072 bytes are 4096 characters. */
    private int longest() {
      int empty = Base64.getUrlDecoder().decode(cursors.seal(binding, text(0))).length;
      return 3072 - empty;
    }

    @Test
    void a_cursor_of_exactly_the_limit_opens() {
      JsonNode largest = text(longest());
      String cursor = cursors.seal(binding, largest);

      assertThat(cursor).hasSize(EventCursors.MAX_LENGTH);
      assertThat(cursors.open(binding, cursor)).contains(largest);
    }

    @Test
    void a_position_too_large_for_the_limit_is_refused_and_never_shown() {
      JsonNode oversized = text(longest() + 1);

      assertThatThrownBy(() -> cursors.seal(binding, oversized))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage(
              "The cursor for event 'order.created' would be 4098 characters, over the limit of"
                  + " 4096; make the position its event source returns smaller")
          .hasNoCause();
    }

    @Test
    void a_sealed_token_over_the_limit_is_empty() {
      byte[] plaintext =
          ("{\"b\":\"" + binding.digest() + "\",\"p\":\"" + "s".repeat(4096) + "\"}")
              .getBytes(StandardCharsets.UTF_8);
      byte[] purpose = EventCursors.PURPOSE.getBytes(StandardCharsets.UTF_8);

      assertThat(cursors.open(binding, sealer.seal(EventCursors.VERSION, purpose, plaintext)))
          .isEmpty();
    }
  }

  /** Positions the wire mapper writes but does not read: a cursor with one would never open. */
  @Nested
  class Unreadable_positions {

    private void assertRefusedWithoutShowing(JsonNode unreadable) {
      assertThatThrownBy(() -> cursors.seal(binding, unreadable))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage(
              "The cursor for event 'order.created' would not read back; the position its event"
                  + " source returns has a number that is too long or a broken property name")
          .hasNoCause();
    }

    @Test
    void an_integer_of_1000_digits_opens_and_one_of_1001_is_refused() {
      JsonNode longest = wire.getNodeFactory().numberNode(new BigInteger("7".repeat(1000)));

      assertThat(cursors.open(binding, cursors.seal(binding, longest))).contains(longest);
      assertRefusedWithoutShowing(
          wire.getNodeFactory().numberNode(new BigInteger("7".repeat(1001))));
    }

    @Test
    void a_lone_surrogate_in_a_property_name_is_refused() {
      assertRefusedWithoutShowing(wire.createObjectNode().put("s3cret\uD800", 1));
    }
  }
}
