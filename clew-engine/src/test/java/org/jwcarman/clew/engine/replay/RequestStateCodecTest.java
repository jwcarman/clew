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
  private final String activeKey = ReplayKeysTest.key();
  private final RequestStateCodec codec =
      new RequestStateCodec(ReplayKeys.of(activeKey, List.of()), wire);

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

  /** A token built independently of the codec, from the Decision 15 layout. */
  private static String forge(String base64Key, byte[] plaintext) throws GeneralSecurityException {
    byte[] header = ByteBuffer.allocate(HEADER).put((byte) 1).put(keyId(base64Key)).array();
    byte[] nonce = new byte[NONCE];
    Arrays.fill(nonce, (byte) 7);
    byte[] body = cipher(Cipher.ENCRYPT_MODE, base64Key, header, nonce).doFinal(plaintext);
    return URL.encodeToString(
        ByteBuffer.allocate(HEADER + NONCE + body.length).put(header).put(nonce).put(body).array());
  }

  /** Decrypts a token independently of the codec, from the Decision 15 layout. */
  private static byte[] open(String base64Key, String token) throws GeneralSecurityException {
    byte[] bytes = URL_DECODER.decode(token);
    byte[] header = Arrays.copyOfRange(bytes, 0, HEADER);
    byte[] nonce = Arrays.copyOfRange(bytes, HEADER, HEADER + NONCE);
    return cipher(Cipher.DECRYPT_MODE, base64Key, header, nonce)
        .doFinal(bytes, HEADER + NONCE, bytes.length - HEADER - NONCE);
  }

  private void assertReason(String token, String reason) {
    assertThatThrownBy(() -> codec.decode(token))
        .isInstanceOfSatisfying(
            InvalidRequestState.class, e -> assertThat(e.reason()).isEqualTo(reason))
        .hasMessage("Invalid requestState");
  }

  private void assertInvalid(String token) {
    assertThatThrownBy(() -> codec.decode(token))
        .isInstanceOf(InvalidRequestState.class)
        .hasMessage("Invalid requestState");
  }

  @Nested
  class Encoding {

    @Test
    void round_trips_a_payload() {
      TokenPayload payload = payload(null);

      assertThat(codec.decode(codec.encode(payload))).isEqualTo(payload);
    }

    @Test
    void round_trips_a_principal() {
      TokenPayload payload = payload("alice");

      assertThat(codec.decode(codec.encode(payload))).isEqualTo(payload);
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
      assertThat(json.get("j")).isEqualTo(payload(null).journal().toJson(wire));
      assertThat(bytes).hasSize(HEADER + NONCE + open(activeKey, token).length + 16);
    }

    @Test
    void principal_is_written_as_p() throws GeneralSecurityException {
      String token = codec.encode(payload("alice"));

      assertThat(wire.readTree(open(activeKey, token)).get("p").stringValue()).isEqualTo("alice");
    }

    @Test
    void encode_without_keys_throws() {
      RequestStateCodec keyless = new RequestStateCodec(ReplayKeys.none(), wire);
      TokenPayload payload = payload(null);

      assertThat(keyless.canIssue()).isFalse();
      assertThatThrownBy(() -> keyless.encode(payload)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void can_issue_with_a_key() {
      assertThat(codec.canIssue()).isTrue();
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
    void swapping_the_key_id_is_rejected() throws GeneralSecurityException {
      String other = ReplayKeysTest.key();
      RequestStateCodec both =
          new RequestStateCodec(ReplayKeys.of(activeKey, List.of(other)), wire);
      byte[] bytes = URL_DECODER.decode(codec.encode(payload(null)));
      System.arraycopy(keyId(other), 0, bytes, 1, 8);
      String token = URL.encodeToString(bytes);

      assertThatThrownBy(() -> both.decode(token)).isInstanceOf(InvalidRequestState.class);
    }

    @Test
    void token_from_a_previous_key_decodes() {
      TokenPayload payload = payload("alice");
      String token = codec.encode(payload);
      RequestStateCodec rotated =
          new RequestStateCodec(ReplayKeys.of(ReplayKeysTest.key(), List.of(activeKey)), wire);

      assertThat(rotated.decode(token)).isEqualTo(payload);
    }

    @Test
    void token_from_a_removed_key_is_rejected() {
      String token = codec.encode(payload(null));
      RequestStateCodec rotated =
          new RequestStateCodec(ReplayKeys.of(ReplayKeysTest.key(), List.of()), wire);

      assertThatThrownBy(() -> rotated.decode(token))
          .isInstanceOf(InvalidRequestState.class)
          .hasMessage("Invalid requestState");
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

    @Test
    void decode_without_keys_is_rejected() {
      String token = codec.encode(payload(null));
      RequestStateCodec keyless = new RequestStateCodec(ReplayKeys.none(), wire);

      assertThatThrownBy(() -> keyless.decode(token))
          .isInstanceOf(InvalidRequestState.class)
          .hasMessage("Invalid requestState");
    }

    // Each rejection's reason is for the server's DEBUG log; the client sees the same message.
    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        quoteCharacter = '`',
        value = {
          "``|payload is not a JSON object",
          "not json|payload is not valid",
          "[]|payload is not a JSON object",
          "{}|payload has no arguments object",
          "{\"m\":1,\"t\":\"x\",\"a\":{},\"i\":1,\"x\":\"e\",\"j\":[]}|payload has no string \"m\"",
          "{\"t\":\"x\",\"a\":{},\"i\":1,\"x\":\"e\",\"j\":[]}|payload has no string \"m\"",
          "{\"m\":\"tools/call\",\"t\":\"x\",\"a\":[],\"i\":1,\"x\":\"e\",\"j\":[]}|payload has no arguments object",
          "{\"m\":\"tools/call\",\"t\":\"x\",\"a\":{},\"p\":7,\"i\":1,\"x\":\"e\",\"j\":[]}|payload principal is not a string",
          "{\"m\":\"tools/call\",\"t\":\"x\",\"a\":{},\"i\":\"1\",\"x\":\"e\",\"j\":[]}|payload has no issued-at time",
          "{\"m\":\"tools/call\",\"t\":\"x\",\"a\":{},\"i\":1.0,\"x\":\"e\",\"j\":[]}|payload has no issued-at time",
          "{\"m\":\"tools/call\",\"t\":\"x\",\"a\":{},\"i\":1.5,\"x\":\"e\",\"j\":[]}|payload has no issued-at time",
          "{\"m\":\"tools/call\",\"t\":\"x\",\"a\":{},\"x\":\"e\",\"j\":[]}|payload has no issued-at time",
          "{\"m\":\"tools/call\",\"t\":\"x\",\"a\":{},\"i\":99999999999999999999,\"x\":\"e\",\"j\":[]}|payload has no issued-at time",
          "{\"m\":\"tools/call\",\"t\":\"x\",\"a\":{},\"i\":1,\"j\":[]}|payload has no string \"x\"",
          "{\"m\":\"tools/call\",\"t\":\"x\",\"a\":{},\"i\":1,\"x\":\"e\",\"j\":{}}|payload is not valid",
          "{\"m\":\"tools/call\",\"t\":\"x\",\"a\":{},\"i\":1,\"x\":\"e\",\"j\":[{\"k\":\"?\"}]}|payload is not valid"
        })
    void authenticated_garbage_json_gives_its_reason(String plaintext, String reason)
        throws GeneralSecurityException {
      String token = forge(activeKey, plaintext.getBytes(StandardCharsets.UTF_8));

      assertReason(token, reason);
    }

    @Test
    void a_token_of_exactly_the_minimum_length_is_opened() throws GeneralSecurityException {
      // An empty plaintext seals to the tag alone: the shortest token that can authenticate.
      String token = forge(activeKey, new byte[0]);

      assertThat(URL_DECODER.decode(token)).hasSize(1 + 8 + 12 + 16);
      assertReason(token, "payload is not a JSON object");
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

      assertThat(codec.decode(token))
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

      assertThatThrownBy(() -> codec.decode(token))
          .isInstanceOfSatisfying(
              InvalidRequestState.class,
              e -> {
                assertThat(e.reason()).isNotBlank().doesNotContain(token);
                assertThat(e.getMessage()).doesNotContain(token);
                assertThat(e.getCause()).isNull();
              });
    }
  }
}
