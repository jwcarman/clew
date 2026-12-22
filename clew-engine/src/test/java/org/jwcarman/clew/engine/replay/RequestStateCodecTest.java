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
package org.jwcarman.clew.engine.replay;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.engine.TestReplays;
import org.jwcarman.clew.engine.encryption.EncryptionKeys;
import org.jwcarman.clew.engine.encryption.InvalidToken;
import org.jwcarman.clew.engine.encryption.Sealer;
import org.jwcarman.clew.engine.event.CursorBinding;
import org.jwcarman.clew.engine.event.EventCursors;
import org.jwcarman.clew.engine.internal.RandomIds;
import org.jwcarman.clew.engine.replay.JournalEntry.Kind;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class RequestStateCodecTest {

  private static final Base64.Encoder URL = Base64.getUrlEncoder().withoutPadding();
  private static final Base64.Decoder URL_DECODER = Base64.getUrlDecoder();
  private static final int HEADER = 9;
  private static final int NONCE = 12;
  private static final int TAG_BITS = 128;

  private final JsonMapper wire = JsonMapper.builder().build();
  private final String activeKey = TestReplays.key();
  private final RequestStateCodec codec =
      new RequestStateCodec(EncryptionKeys.of(activeKey, List.of()), wire);

  private JsonNode tree(String text) {
    return wire.readTree(text);
  }

  private TokenPayload payload(String principal) {
    Journal journal =
        Journal.empty()
            .append(
                new JournalEntry(0, Kind.STEP, "lookup", "fp-1", tree("{\"id\":7,\"ok\":true}")))
            .append(
                new JournalEntry(1, Kind.STEP, "none", "fp-2", JsonNodeFactory.instance.nullNode()))
            .append(new JournalEntry(2, Kind.ELICIT, "user_name", "fp-3", null));
    return new TokenPayload(
        "tools/call",
        "greet",
        tree("{\"name\":\"Ada\",\"n\":[1,2]}"),
        principal,
        Instant.ofEpochMilli(1_766_000_000_123L),
        "exec-123",
        journal);
  }

  private static byte[] keyId(String base64Key) throws GeneralSecurityException {
    byte[] digest =
        MessageDigest.getInstance("SHA-256").digest(Base64.getDecoder().decode(base64Key));
    return Arrays.copyOf(digest, 8);
  }

  private static Cipher cipher(int mode, String base64Key, byte[] header, byte[] nonce)
      throws GeneralSecurityException {
    Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
    cipher.init(
        mode,
        new SecretKeySpec(Base64.getDecoder().decode(base64Key), "AES"),
        new GCMParameterSpec(TAG_BITS, nonce));
    cipher.updateAAD(header);
    return cipher;
  }

  /** A token built independently of the codec, from the documented token layout. */
  private static String forge(String base64Key, byte[] plaintext) throws GeneralSecurityException {
    byte[] header = ByteBuffer.allocate(HEADER).put((byte) 1).put(keyId(base64Key)).array();
    byte[] nonce = new byte[NONCE];
    Arrays.fill(nonce, (byte) 7);
    byte[] body = cipher(Cipher.ENCRYPT_MODE, base64Key, header, nonce).doFinal(plaintext);
    return URL.encodeToString(
        ByteBuffer.allocate(HEADER + NONCE + body.length).put(header).put(nonce).put(body).array());
  }

  /** Decrypts a token independently of the codec, from the documented token layout. */
  private static byte[] open(String base64Key, String token) throws GeneralSecurityException {
    byte[] bytes = URL_DECODER.decode(token);
    byte[] header = Arrays.copyOfRange(bytes, 0, HEADER);
    byte[] nonce = Arrays.copyOfRange(bytes, HEADER, HEADER + NONCE);
    return cipher(Cipher.DECRYPT_MODE, base64Key, header, nonce)
        .doFinal(bytes, HEADER + NONCE, bytes.length - HEADER - NONCE);
  }

  /** Opens a token with no length limit. */
  private TokenPayload decode(String token) {
    return codec.decode(token, Integer.MAX_VALUE);
  }

  private void assertReason(String token, String reason) {
    assertReason(codec, token, reason);
  }

  private static void assertReason(RequestStateCodec codec, String token, String reason) {
    assertThatThrownBy(() -> codec.decode(token, Integer.MAX_VALUE))
        .isInstanceOfSatisfying(
            InvalidToken.class,
            e -> {
              assertThat(e.reason()).isEqualTo(reason);
              assertThat(e.unknownKeyId()).isEmpty();
            })
        .hasMessage("Invalid token");
  }

  private void assertInvalid(String token) {
    assertInvalid(codec, token);
  }

  private static void assertInvalid(RequestStateCodec codec, String token) {
    assertThatThrownBy(() -> codec.decode(token, Integer.MAX_VALUE))
        .isInstanceOf(InvalidToken.class)
        .hasMessage("Invalid token");
  }

  /** A base64url character whose lowest bit differs from {@code c}'s. */
  private static char flipLowBit(char c) {
    String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
    return alphabet.charAt(alphabet.indexOf(c) ^ 1);
  }

  @Nested
  class Encoding {

    @Test
    void round_trips_a_payload() {
      TokenPayload payload = payload(null);

      assertThat(decode(codec.encode(payload))).isEqualTo(payload);
    }

    @Test
    void round_trips_a_principal() {
      TokenPayload payload = payload("alice");

      assertThat(decode(codec.encode(payload))).isEqualTo(payload);
    }

    @Test
    void two_encodings_differ() {
      TokenPayload payload = payload(null);

      assertThat(codec.encode(payload)).isNotEqualTo(codec.encode(payload));
    }

    @Test
    void token_is_base64url_without_padding() {
      String token = codec.encode(payload("alice"));

      assertThat(token).matches("[A-Za-z0-9_-]+");
    }

    @Test
    void layout_is_version_key_id_nonce_and_sealed_wire_json() throws GeneralSecurityException {
      String token = codec.encode(payload(null));
      byte[] bytes = URL_DECODER.decode(token);

      assertThat(bytes[0]).isEqualTo((byte) 1);
      assertThat(Arrays.copyOfRange(bytes, 1, HEADER)).isEqualTo(keyId(activeKey));
      JsonNode json = wire.readTree(open(activeKey, token));
      assertThat(json.propertyNames()).containsExactly("m", "t", "a", "i", "x", "j");
      assertThat(json.get("m").stringValue()).isEqualTo("tools/call");
      assertThat(json.get("t").stringValue()).isEqualTo("greet");
      assertThat(json.get("i").longValue()).isEqualTo(1_766_000_000_123L);
      assertThat(json.get("x").stringValue()).isEqualTo("exec-123");
      assertThat(json.get("j")).isEqualTo(payload(null).journal().toJson());
      assertThat(bytes).hasSize(HEADER + NONCE + open(activeKey, token).length + 16);
    }

    @Test
    void principal_is_written_as_p() throws GeneralSecurityException {
      String token = codec.encode(payload("alice"));

      assertThat(wire.readTree(open(activeKey, token)).get("p").stringValue()).isEqualTo("alice");
    }

    @Test
    void an_ephemeral_key_round_trips_a_payload() {
      RequestStateCodec ephemeral = new RequestStateCodec(EncryptionKeys.ephemeral(), wire);
      TokenPayload payload = payload("alice");

      assertThat(ephemeral.decode(ephemeral.encode(payload), Integer.MAX_VALUE)).isEqualTo(payload);
    }
  }

  @Nested
  class Rejection {

    @Test
    void appending_text_is_rejected() {
      String token = codec.encode(payload(null));

      assertInvalid(token + "-TAMPERED");
    }

    @Test
    void flipping_any_byte_is_rejected() {
      byte[] bytes = URL_DECODER.decode(codec.encode(payload(null)));

      for (int i = 0; i < bytes.length; i++) {
        byte[] copy = bytes.clone();
        copy[i] ^= 0x01;
        assertInvalid(URL.encodeToString(copy));
      }
    }

    @Test
    void unknown_version_is_rejected() {
      byte[] bytes = URL_DECODER.decode(codec.encode(payload(null)));
      bytes[0] = 2;

      assertReason(URL.encodeToString(bytes), "unknown token version");
    }

    @Test
    void a_key_id_swapped_for_another_held_key_fails_authentication()
        throws GeneralSecurityException {
      String other = TestReplays.key();
      RequestStateCodec both =
          new RequestStateCodec(EncryptionKeys.of(activeKey, List.of(other)), wire);
      byte[] bytes = URL_DECODER.decode(codec.encode(payload(null)));
      System.arraycopy(keyId(other), 0, bytes, 1, 8);
      String token = URL.encodeToString(bytes);

      assertInvalid(both, token);
      assertReason(both, token, "authentication failed");
    }

    @Test
    void token_from_a_previous_key_decodes() {
      TokenPayload payload = payload("alice");
      String token = codec.encode(payload);
      RequestStateCodec rotated =
          new RequestStateCodec(EncryptionKeys.of(TestReplays.key(), List.of(activeKey)), wire);

      assertThat(rotated.decode(token, Integer.MAX_VALUE)).isEqualTo(payload);
    }

    @Test
    void token_from_a_removed_key_is_an_unknown_key_id() throws GeneralSecurityException {
      String token = codec.encode(payload(null));
      RequestStateCodec rotated =
          new RequestStateCodec(EncryptionKeys.of(TestReplays.key(), List.of()), wire);
      long keyId = ByteBuffer.wrap(keyId(activeKey)).getLong();

      assertThatThrownBy(() -> rotated.decode(token, Integer.MAX_VALUE))
          .isInstanceOfSatisfying(
              InvalidToken.class,
              e -> {
                assertThat(e.unknownKeyId()).hasValue(keyId);
                assertThat(e.reason())
                    .isEqualTo("unknown key ID " + HexFormat.of().toHexDigits(keyId));
              })
          .hasMessage("Invalid token");
    }

    @Test
    void an_unknown_key_id_is_reported_before_any_decryption() {
      // Garbage after a well-formed header: only the header is read.
      byte[] bytes = new byte[1 + 8 + 12 + 16 + 5];
      bytes[0] = 1;
      bytes[1] = 42;
      String token = URL.encodeToString(bytes);

      assertThatThrownBy(() -> codec.decode(token, Integer.MAX_VALUE))
          .isInstanceOfSatisfying(
              InvalidToken.class, e -> assertThat(e.reason()).startsWith("unknown key ID 2a00"))
          .hasMessage("Invalid token");
    }

    @Test
    void padded_base64url_is_rejected() throws GeneralSecurityException {
      // 37 bytes of overhead plus 63 of plaintext: 100 bytes, which pads with two '='.
      String json = "{\"m\":\"tools/call\",\"t\":\"x\",\"a\":{},\"i\":5,\"x\":\"e\",\"j\":[]}";
      String plaintext = json + " ".repeat(63 - json.length());
      byte[] bytes =
          URL_DECODER.decode(forge(activeKey, plaintext.getBytes(StandardCharsets.UTF_8)));
      String padded = Base64.getUrlEncoder().encodeToString(bytes);

      assertThat(padded).endsWith("==");
      assertThat(decode(URL.encodeToString(bytes)).target()).isEqualTo("x");
      assertReason(padded, "token is not canonical base64url (136 characters)");
    }

    @Test
    void non_zero_trailing_bits_are_rejected() throws GeneralSecurityException {
      String json = "{\"m\":\"tools/call\",\"t\":\"x\",\"a\":{},\"i\":5,\"x\":\"e\",\"j\":[]}";
      String plaintext = json + " ".repeat(63 - json.length());
      String token = forge(activeKey, plaintext.getBytes(StandardCharsets.UTF_8));
      String altered =
          token.substring(0, token.length() - 1) + flipLowBit(token.charAt(token.length() - 1));

      assertThat(URL_DECODER.decode(altered)).isEqualTo(URL_DECODER.decode(token));
      assertReason(altered, "token is not canonical base64url (134 characters)");
    }

    @ParameterizedTest
    @ValueSource(
        strings = {"", "AQ", "not base64!", "====", "AQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"})
    void empty_and_short_tokens_are_rejected(String token) {
      assertInvalid(token);
    }

    @Test
    void null_token_is_rejected() {
      assertInvalid(null);
    }

    // An authenticated plaintext was written by clew, so whatever is wrong with it is one reason.
    @ParameterizedTest
    @ValueSource(
        strings = {
          "",
          "not json",
          "[]",
          "{}",
          "{\"m\":\"tools/call\",\"t\":\"x\",\"a\":{},\"i\":1,\"x\":\"e\",\"j\":[{\"k\":\"?\"}]}"
        })
    void authenticated_garbage_is_not_a_valid_payload(String plaintext)
        throws GeneralSecurityException {
      String token = forge(activeKey, plaintext.getBytes(StandardCharsets.UTF_8));

      assertReason(token, "payload is not valid");
    }

    @Test
    void a_token_of_exactly_the_minimum_length_is_opened() throws GeneralSecurityException {
      // An empty plaintext seals to the tag alone: the shortest token that can authenticate.
      String token = forge(activeKey, new byte[0]);

      assertThat(URL_DECODER.decode(token)).hasSize(1 + 8 + 12 + 16);
      assertReason(token, "payload is not valid");
    }

    @Test
    void a_token_one_byte_short_is_too_short() {
      byte[] bytes = new byte[1 + 8 + 12 + 15];
      bytes[0] = 1;

      assertReason(URL.encodeToString(bytes), "token is too short (36 bytes)");
    }

    @Test
    void a_forged_token_with_a_valid_payload_decodes() throws GeneralSecurityException {
      String json = "{\"m\":\"tools/call\",\"t\":\"x\",\"a\":{},\"i\":5,\"x\":\"e\",\"j\":[]}";
      String token = forge(activeKey, json.getBytes(StandardCharsets.UTF_8));

      assertThat(decode(token))
          .isEqualTo(
              new TokenPayload(
                  "tools/call",
                  "x",
                  tree("{}"),
                  null,
                  Instant.ofEpochMilli(5),
                  "e",
                  Journal.empty()));
    }

    @Test
    void every_rejection_carries_a_reason_and_no_token_text() {
      String token = codec.encode(payload(null)) + "-TAMPERED";

      assertThatThrownBy(() -> codec.decode(token, Integer.MAX_VALUE))
          .isInstanceOfSatisfying(
              InvalidToken.class,
              e -> {
                assertThat(e.reason()).isNotBlank().doesNotContain(token);
                assertThat(e.getMessage()).doesNotContain(token);
                assertThat(e.getCause()).isNull();
              });
    }
  }

  @Nested
  class Length_limit {

    private final JsonNode arguments = tree("{\"name\":\"Ada\",\"tags\":[\"a\",\"b\"]}");

    /** A payload with the longest issued-at time and a journal of exactly {@code journalBytes}. */
    private TokenPayload fullest(String principal, int journalBytes) {
      Journal empty = Journal.empty();
      int base = empty.append(stepOf("")).encodedSize();
      Journal journal = empty.append(stepOf("v".repeat(journalBytes - base)));
      assertThat(journal.encodedSize()).isEqualTo(journalBytes);
      return new TokenPayload(
          "tools/call",
          "greet",
          arguments,
          principal,
          Instant.ofEpochMilli(Long.MIN_VALUE),
          RandomIds.newId(),
          journal);
    }

    private JournalEntry stepOf(String value) {
      return new JournalEntry(0, Kind.STEP, "s", "fp", JsonNodeFactory.instance.stringNode(value));
    }

    // An empty principal column is null: an anonymous token, with no "p".
    @ParameterizedTest
    @CsvSource({
      "200,",
      "201,",
      "202,",
      "1000,",
      "200,alice",
      "201,alice",
      "202,alice",
      "1000,alice"
    })
    void a_token_with_a_full_journal_is_exactly_the_limit(int journalBytes, String principal) {
      TokenPayload payload = fullest(principal, journalBytes);
      String token = codec.encode(payload);
      int argumentsBytes = wire.writeValueAsBytes(arguments).length;
      int limit = codec.maxLength("tools/call", "greet", argumentsBytes, principal, journalBytes);

      assertThat(token).hasSize(limit);
      assertThat(codec.decode(token, limit)).isEqualTo(payload);
    }

    @Test
    void a_token_one_character_over_the_limit_is_too_long() {
      String token = codec.encode(fullest("alice", 300));
      int limit = token.length() - 1;

      assertThatThrownBy(() -> codec.decode(token, limit))
          .isInstanceOfSatisfying(
              InvalidToken.class,
              e ->
                  assertThat(e.reason())
                      .isEqualTo("token is too long (" + token.length() + " characters)"))
          .hasMessage("Invalid token");
    }

    @Test
    void the_limit_is_checked_before_decoding() {
      // Not base64url at all: the length is checked first.
      assertThatThrownBy(() -> codec.decode("!!!!!", 4))
          .isInstanceOfSatisfying(
              InvalidToken.class,
              e -> assertThat(e.reason()).isEqualTo("token is too long (5 characters)"));
    }

    @Test
    void a_null_token_is_missing_whatever_the_limit() {
      assertThatThrownBy(() -> codec.decode(null, 0))
          .isInstanceOfSatisfying(
              InvalidToken.class, e -> assertThat(e.reason()).isEqualTo("token is missing"));
    }
  }

  /** Tokens sealed by clew before {@code clew.encryption}, under a key of 32 bytes of 7. */
  @Nested
  class Tokens_from_before_the_rename {

    private static final String REQUEST_STATE =
        "AUuwb45OOncV_XKxIhGpe424Adhl6VxIxpdvm69AxNKLXFdzZvtN-UZQ3li_0q13RFuoA-veDV1Eu7cFcmwp7R2z"
            + "ZZ5qb_oAJrdlLOoaLvHLom-NPoZd9kUHRrVzAZsXgMIpYTQe51KheKJjXfuvTQ";
    private static final String CURSOR =
        "Akuwb45OOncVminaQIfE_k0lyWBSiDSzTiEZWRr44J-m7VA9jprad01cE3mc8hOS54_k-9ECm5X7MIQGF2PNISOq"
            + "O9bIfTy7PjxyqHICRP6skZs7oteiqdd_mu0_-A";

    private final EncryptionKeys keys = EncryptionKeys.of(oldKey(), List.of());

    private static String oldKey() {
      byte[] bytes = new byte[32];
      Arrays.fill(bytes, (byte) 7);
      return Base64.getEncoder().encodeToString(bytes);
    }

    private TokenPayload greeting() {
      return new TokenPayload(
          "tools/call",
          "greet",
          tree("{\"n\":1}"),
          "alice",
          Instant.ofEpochMilli(5),
          "e",
          Journal.empty());
    }

    @Test
    void a_request_state_token_opens() {
      assertThat(new RequestStateCodec(keys, wire).decode(REQUEST_STATE, REQUEST_STATE.length()))
          .isEqualTo(greeting());
    }

    @Test
    void a_token_laid_out_as_in_0_3_0_opens() throws GeneralSecurityException {
      String json =
          "{\"m\":\"tools/call\",\"t\":\"greet\",\"a\":{\"n\":1},\"p\":\"alice\",\"i\":5,\"x\":\"e\",\"j\":[]}";

      assertThat(decode(forge(activeKey, json.getBytes(StandardCharsets.UTF_8))))
          .isEqualTo(greeting());
    }

    @Test
    void a_cursor_opens() {
      CursorBinding binding = CursorBinding.of("order.created", null, ClewIdentity.ANONYMOUS);

      assertThat(new EventCursors(new Sealer(keys), wire).open(binding, CURSOR))
          .contains(tree("7"));
    }
  }

  @Nested
  class Cursors_and_request_state {

    private final EncryptionKeys keys = EncryptionKeys.of(activeKey, List.of());
    private final EventCursors cursors = new EventCursors(new Sealer(keys), wire);
    private final CursorBinding binding =
        CursorBinding.of("order.created", null, ClewIdentity.ANONYMOUS);

    private String withVersion(String token, byte version) {
      byte[] bytes = Base64.getUrlDecoder().decode(token);
      bytes[0] = version;
      return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    @Test
    void a_request_state_token_never_opens_as_a_cursor() {
      JsonNode arguments = wire.createObjectNode();
      String token =
          codec.encode(
              new TokenPayload(
                  "tools/call", "greet", arguments, null, Instant.EPOCH, "e", Journal.empty()));

      assertThat(cursors.open(binding, token)).isEmpty();
      assertThat(cursors.open(binding, withVersion(token, EventCursors.VERSION))).isEmpty();
    }

    @Test
    void a_cursor_never_opens_as_request_state() {
      String cursor = cursors.seal(binding, wire.readTree("7"));
      String relabelled = withVersion(cursor, (byte) 0x01);

      assertThatThrownBy(() -> codec.decode(cursor, EventCursors.MAX_LENGTH))
          .isInstanceOfSatisfying(
              InvalidToken.class, e -> assertThat(e.reason()).isEqualTo("unknown token version"));
      assertThatThrownBy(() -> codec.decode(relabelled, EventCursors.MAX_LENGTH))
          .isInstanceOfSatisfying(
              InvalidToken.class, e -> assertThat(e.reason()).isEqualTo("authentication failed"));
    }
  }
}
