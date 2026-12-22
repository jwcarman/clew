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
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.engine.event.CursorBinding;
import org.jwcarman.clew.engine.event.EventCursors;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class SealerTest {

  private static final byte VERSION = 7;
  private static final byte[] PURPOSE = "test/purpose".getBytes(StandardCharsets.UTF_8);
  private static final byte[] PLAINTEXT = "plain".getBytes(StandardCharsets.UTF_8);

  private final JsonMapper wire = JsonRpcCodec.wireMapper();
  private final String key = ReplayKeysTest.key();
  private final ReplayKeys keys = ReplayKeys.of(key, List.of());
  private final Sealer sealer = new Sealer(keys);

  @Nested
  class Opening {

    @Test
    void a_token_opens_for_its_version_and_purpose() {
      String token = sealer.seal(VERSION, PURPOSE, PLAINTEXT);

      assertThat(sealer.open(VERSION, PURPOSE, token, token.length()))
          .hasValueSatisfying(opened -> assertThat(opened).isEqualTo(PLAINTEXT));
    }

    @Test
    void a_token_does_not_open_for_another_purpose_of_the_same_version() {
      String token = sealer.seal(VERSION, PURPOSE, PLAINTEXT);

      assertThat(sealer.open(VERSION, new byte[0], token, token.length())).isEmpty();
    }

    @Test
    void a_token_does_not_open_for_another_version() {
      String token = sealer.seal(VERSION, PURPOSE, PLAINTEXT);

      assertThat(sealer.open((byte) 8, PURPOSE, token, token.length())).isEmpty();
    }

    @Test
    void a_token_over_the_limit_is_empty() {
      String token = sealer.seal(VERSION, PURPOSE, PLAINTEXT);

      assertThat(sealer.open(VERSION, PURPOSE, token, token.length() - 1)).isEmpty();
    }

    @Test
    void a_token_under_a_key_not_held_is_empty() {
      String token = new Sealer(ReplayKeys.ephemeral()).seal(VERSION, PURPOSE, PLAINTEXT);

      assertThat(sealer.open(VERSION, PURPOSE, token, token.length())).isEmpty();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "Bw", "not base64!", "===="})
    void text_that_is_not_a_token_is_empty(String token) {
      assertThat(sealer.open(VERSION, PURPOSE, token, 100)).isEmpty();
    }
  }

  @Nested
  class Request_state_tokens {

    private final RequestStateCodec codec = new RequestStateCodec(keys, wire);

    /** A version 1 token as 0.3.0 lays it out: only the header is authenticated beside it. */
    private String versionOneToken(byte[] plaintext) throws GeneralSecurityException {
      byte[] rawKey = Base64.getDecoder().decode(key);
      byte[] keyId = Arrays.copyOf(MessageDigest.getInstance("SHA-256").digest(rawKey), Long.BYTES);
      byte[] header = ByteBuffer.allocate(9).put((byte) 0x01).put(keyId).array();
      byte[] nonce = new byte[12];
      Arrays.fill(nonce, (byte) 3);
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(
          Cipher.ENCRYPT_MODE, new SecretKeySpec(rawKey, "AES"), new GCMParameterSpec(128, nonce));
      cipher.updateAAD(header);
      byte[] sealed = cipher.doFinal(plaintext);
      return Base64.getUrlEncoder()
          .withoutPadding()
          .encodeToString(
              ByteBuffer.allocate(header.length + nonce.length + sealed.length)
                  .put(header)
                  .put(nonce)
                  .put(sealed)
                  .array());
    }

    @Test
    void a_token_laid_out_as_in_0_3_0_opens() throws GeneralSecurityException {
      String json =
          "{\"m\":\"tools/call\",\"t\":\"greet\",\"a\":{\"n\":1},\"p\":\"alice\",\"i\":5,\"x\":\"e\",\"j\":[]}";
      String token = versionOneToken(json.getBytes(StandardCharsets.UTF_8));

      assertThat(codec.decode(token, token.length()))
          .isEqualTo(
              new TokenPayload(
                  "tools/call",
                  "greet",
                  wire.readTree("{\"n\":1}"),
                  "alice",
                  Instant.ofEpochMilli(5),
                  "e",
                  Journal.empty()));
    }
  }

  @Nested
  class Cursors_and_request_state {

    private final RequestStateCodec codec = new RequestStateCodec(keys, wire);
    private final EventCursors cursors = new EventCursors(sealer, wire);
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
              InvalidRequestState.class,
              e -> assertThat(e.reason()).isEqualTo("unknown token version"));
      assertThatThrownBy(() -> codec.decode(relabelled, EventCursors.MAX_LENGTH))
          .isInstanceOfSatisfying(
              InvalidRequestState.class,
              e -> assertThat(e.reason()).isEqualTo("authentication failed"));
    }
  }
}
