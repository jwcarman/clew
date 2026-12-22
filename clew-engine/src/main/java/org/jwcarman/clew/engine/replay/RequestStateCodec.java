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

import java.time.Instant;
import java.util.Objects;
import org.jwcarman.clew.engine.encryption.EncryptionKeys;
import org.jwcarman.clew.engine.encryption.InvalidToken;
import org.jwcarman.clew.engine.encryption.Sealer;
import org.jwcarman.clew.engine.internal.RandomIds;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Seals and opens {@code requestState} tokens.
 *
 * <p>A token is a {@link Sealer} token of version 1 with no purpose, so its header ({@code 0x01 ‖
 * keyId}) is all that is bound as additional authenticated data. The plaintext is UTF-8 JSON
 * written by clew's wire mapper: {@code {"m":method, "t":target, "a":arguments, "p":principal,
 * "i":issuedAt epoch millis, "x":executionId, "j":journal}}, with {@code "p"} omitted when
 * anonymous. It is read back exactly, every number with a fraction or an exponent as a {@code
 * BigDecimal}, so the arguments and the journal's values open as the trees that were sealed. It is
 * not compressed, because compressing attacker-influenced data before encryption leaks its length.
 *
 * <p>Every failure to open a token is the same {@link InvalidToken}, so there is no oracle. A token
 * is checked before it is decoded: it must be no longer than any valid token for the request
 * ({@link #maxLength}). A token whose well-formed header names a key this node does not hold is
 * reported as {@linkplain InvalidToken#unknownKeyId() an unknown key} before any decryption.
 */
public final class RequestStateCodec {

  private static final byte VERSION = 1;
  private static final byte[] NO_PURPOSE = {};
  private static final int EMPTY_JOURNAL_BYTES = "[]".length();
  private static final int EMPTY_OBJECT_BYTES = "{}".length();
  private static final String LONGEST_EXECUTION_ID = "x".repeat(RandomIds.LENGTH);

  private static final String METHOD = "m";
  private static final String TARGET = "t";
  private static final String ARGUMENTS = "a";
  private static final String PRINCIPAL = "p";
  private static final String ISSUED_AT = "i";
  private static final String EXECUTION_ID = "x";
  private static final String JOURNAL = "j";

  private final Sealer sealer;
  private final ObjectMapper wire;
  private final ExactJson exact;

  /**
   * Creates a codec.
   *
   * @param keys the keys that seal and open tokens
   * @param wire clew's wire mapper, which writes the token's JSON
   */
  public RequestStateCodec(EncryptionKeys keys, ObjectMapper wire) {
    this.sealer = new Sealer(keys);
    this.wire = Objects.requireNonNull(wire, "wire");
    this.exact = new ExactJson(wire);
  }

  /** Seals a payload with the active key. */
  String encode(TokenPayload payload) {
    Objects.requireNonNull(payload, "payload");
    return sealer.seal(VERSION, NO_PURPOSE, plaintext(payload));
  }

  /**
   * The length, in characters, of the longest token that can be valid for a request with these
   * values: its payload holds them, a journal of {@code maxJournalBytes}, the longest issued-at
   * time and an execution ID.
   *
   * @param method the request's method
   * @param target the request's tool or prompt name, or resource URI
   * @param argumentsBytes the length of the request's arguments object as clew's wire mapper writes
   *     it
   * @param principal the caller's principal name, or {@code null} when anonymous
   * @param maxJournalBytes the largest journal a round may build
   */
  int maxLength(
      String method, String target, int argumentsBytes, String principal, int maxJournalBytes) {
    TokenPayload longest =
        new TokenPayload(
            method,
            target,
            wire.createObjectNode(),
            principal,
            Instant.ofEpochMilli(Long.MIN_VALUE),
            LONGEST_EXECUTION_ID,
            Journal.empty());
    long bytes =
        (long) plaintext(longest).length
            - EMPTY_OBJECT_BYTES
            + argumentsBytes
            - EMPTY_JOURNAL_BYTES
            + maxJournalBytes;
    return (int) Math.min(Integer.MAX_VALUE, Sealer.tokenLength(bytes));
  }

  /**
   * Opens a token.
   *
   * @param token the token
   * @param maxLength the longest token to decode, from {@link #maxLength}; a longer one is rejected
   *     before it is decoded
   * @throws InvalidToken if the token is too long, is not canonical base64url, is too short, has an
   *     unknown version or key ID, fails authentication, or does not hold a valid payload
   */
  TokenPayload decode(String token, int maxLength) {
    return payload(sealer.unseal(VERSION, NO_PURPOSE, token, maxLength));
  }

  private byte[] plaintext(TokenPayload payload) {
    ObjectNode node = wire.createObjectNode();
    node.put(METHOD, payload.method());
    node.put(TARGET, payload.target());
    node.set(ARGUMENTS, payload.arguments());
    if (payload.principal() != null) {
      node.put(PRINCIPAL, payload.principal());
    }
    node.put(ISSUED_AT, payload.issuedAt().toEpochMilli());
    node.put(EXECUTION_ID, payload.executionId());
    node.set(JOURNAL, payload.journal().toJson());
    return wire.writeValueAsBytes(node);
  }

  /**
   * The payload of an authenticated plaintext. Only {@link #plaintext} writes one, under a key this
   * node holds, so it is read plainly: anything amiss is one {@code payload is not valid}.
   */
  private TokenPayload payload(byte[] plaintext) {
    try {
      JsonNode node = exact.read(plaintext);
      JsonNode principal = node.get(PRINCIPAL);
      return new TokenPayload(
          node.required(METHOD).stringValue(),
          node.required(TARGET).stringValue(),
          node.required(ARGUMENTS),
          principal == null ? null : principal.stringValue(),
          Instant.ofEpochMilli(node.required(ISSUED_AT).longValue()),
          node.required(EXECUTION_ID).stringValue(),
          Journal.fromJson(node.required(JOURNAL)));
    } catch (JacksonException | IllegalArgumentException _) {
      throw new InvalidToken("payload is not valid");
    }
  }
}
