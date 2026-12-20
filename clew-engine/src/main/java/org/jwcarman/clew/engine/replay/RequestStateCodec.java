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

import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Objects;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.jwcarman.clew.engine.internal.RandomIds;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Seals and opens {@code requestState} tokens with AES-256-GCM.
 *
 * <p>A version 1 token is {@code base64url-nopad(0x01 ‖ keyId[8] ‖ nonce[12] ‖ ciphertext ‖
 * tag[16])}. The nonce is fresh from a {@link SecureRandom} for every token, and the header ({@code
 * 0x01 ‖ keyId}) is bound as additional authenticated data. The plaintext is UTF-8 JSON written by
 * clew's wire mapper: {@code {"m":method, "t":target, "a":arguments, "p":principal, "i":issuedAt
 * epoch millis, "x":executionId, "j":journal}}, with {@code "p"} omitted when anonymous. It is read
 * back exactly, every number with a fraction or an exponent as a {@code BigDecimal}, so the
 * arguments and the journal's values open as the trees that were sealed. It is not compressed,
 * because compressing attacker-influenced data before encryption leaks its length.
 *
 * <p>Every failure to open a token is the same {@link InvalidRequestState}, so there is no oracle.
 * A token is checked before it is decoded: it must be no longer than any valid token for the
 * request ({@link #maxLength}), and canonical base64url (no padding, no stray trailing bits). A
 * token whose well-formed header names a key this node does not hold is reported as {@linkplain
 * InvalidRequestState#unknownKeyId() an unknown key} before any decryption. A {@link Cipher} is
 * made per call, because it is not thread-safe.
 */
public final class RequestStateCodec {

  private static final byte VERSION = 1;
  private static final int HEADER_BYTES = 1 + ReplayKeys.KEY_ID_BYTES;
  private static final int NONCE_BYTES = 12;
  private static final int TAG_BITS = 128;
  private static final int MIN_TOKEN_BYTES = HEADER_BYTES + NONCE_BYTES + TAG_BITS / Byte.SIZE;
  private static final int EMPTY_JOURNAL_BYTES = "[]".length();
  private static final int EMPTY_OBJECT_BYTES = "{}".length();
  private static final String LONGEST_EXECUTION_ID = "x".repeat(RandomIds.LENGTH);
  private static final String TRANSFORMATION = "AES/GCM/NoPadding";
  private static final SecureRandom RANDOM = new SecureRandom();
  private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
  private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

  private static final String METHOD = "m";
  private static final String TARGET = "t";
  private static final String ARGUMENTS = "a";
  private static final String PRINCIPAL = "p";
  private static final String ISSUED_AT = "i";
  private static final String EXECUTION_ID = "x";
  private static final String JOURNAL = "j";

  private final ReplayKeys keys;
  private final ObjectMapper wire;
  private final ExactJson exact;

  /**
   * Creates a codec.
   *
   * @param keys the keys that seal and open tokens
   * @param wire clew's wire mapper, which writes the token's JSON
   */
  public RequestStateCodec(ReplayKeys keys, ObjectMapper wire) {
    this.keys = Objects.requireNonNull(keys, "keys");
    this.wire = Objects.requireNonNull(wire, "wire");
    this.exact = new ExactJson(wire);
  }

  /** Seals a payload with the active key. */
  String encode(TokenPayload payload) {
    Objects.requireNonNull(payload, "payload");
    SecretKey key = keys.active();
    byte[] header = ByteBuffer.allocate(HEADER_BYTES).put(VERSION).putLong(keys.activeId()).array();
    byte[] nonce = new byte[NONCE_BYTES];
    RANDOM.nextBytes(nonce);
    byte[] sealed;
    try {
      sealed = cipher(Cipher.ENCRYPT_MODE, key, header, nonce).doFinal(plaintext(payload));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("AES-GCM could not seal a requestState token", e);
    }
    return ENCODER.encodeToString(
        ByteBuffer.allocate(header.length + nonce.length + sealed.length)
            .put(header)
            .put(nonce)
            .put(sealed)
            .array());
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
        (long) MIN_TOKEN_BYTES
            + plaintext(longest).length
            - EMPTY_OBJECT_BYTES
            + argumentsBytes
            - EMPTY_JOURNAL_BYTES
            + maxJournalBytes;
    // Unpadded base64 spends 4 characters on every 3 bytes, and 2 or 3 on a final 1 or 2.
    return (int) Math.min(Integer.MAX_VALUE, (bytes * 4 + 2) / 3);
  }

  /**
   * Opens a token.
   *
   * @param token the token
   * @param maxLength the longest token to decode, from {@link #maxLength}; a longer one is rejected
   *     before it is decoded
   * @throws InvalidRequestState if the token is too long, is not canonical base64url, is too short,
   *     has an unknown version or key ID, fails authentication, or does not hold a valid payload
   */
  TokenPayload decode(String token, int maxLength) {
    if (token == null) {
      throw new InvalidRequestState("token is missing");
    }
    if (token.length() > maxLength) {
      throw new InvalidRequestState("token is too long (" + token.length() + " characters)");
    }
    byte[] bytes = bytes(token);
    if (bytes.length < MIN_TOKEN_BYTES) {
      throw new InvalidRequestState("token is too short (" + bytes.length + " bytes)");
    }
    ByteBuffer buffer = ByteBuffer.wrap(bytes);
    if (buffer.get() != VERSION) {
      throw new InvalidRequestState("unknown token version");
    }
    long keyId = buffer.getLong();
    SecretKey key = keys.find(keyId).orElseThrow(() -> InvalidRequestState.unknownKey(keyId));
    byte[] header = new byte[HEADER_BYTES];
    System.arraycopy(bytes, 0, header, 0, HEADER_BYTES);
    byte[] nonce = new byte[NONCE_BYTES];
    buffer.get(nonce);
    Cipher cipher = cipher(Cipher.DECRYPT_MODE, key, header, nonce);
    byte[] plaintext;
    try {
      plaintext = cipher.doFinal(bytes, buffer.position(), buffer.remaining());
    } catch (GeneralSecurityException _) {
      throw new InvalidRequestState("authentication failed");
    }
    return payload(plaintext);
  }

  private static byte[] bytes(String token) {
    byte[] bytes;
    try {
      bytes = DECODER.decode(token);
    } catch (IllegalArgumentException _) {
      // The decoder's own message quotes the offending character, so it is not carried over.
      throw new InvalidRequestState("token is not base64url (" + token.length() + " characters)");
    }
    // The decoder accepts padding and ignores trailing bits; one byte string has one token.
    if (!ENCODER.encodeToString(bytes).equals(token)) {
      throw new InvalidRequestState(
          "token is not canonical base64url (" + token.length() + " characters)");
    }
    return bytes;
  }

  private static Cipher cipher(int mode, SecretKey key, byte[] header, byte[] nonce) {
    try {
      Cipher cipher = Cipher.getInstance(TRANSFORMATION);
      cipher.init(mode, key, new GCMParameterSpec(TAG_BITS, nonce));
      cipher.updateAAD(header);
      return cipher;
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("AES-GCM is not available", e);
    }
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
    node.set(JOURNAL, payload.journal().toJson(wire));
    return wire.writeValueAsBytes(node);
  }

  private TokenPayload payload(byte[] plaintext) {
    try {
      JsonNode node = exact.read(plaintext);
      if (node == null || !node.isObject()) {
        throw new InvalidRequestState("payload is not a JSON object");
      }
      JsonNode arguments = node.get(ARGUMENTS);
      if (arguments == null || !arguments.isObject()) {
        throw new InvalidRequestState("payload has no arguments object");
      }
      JsonNode principal = node.get(PRINCIPAL);
      if (principal != null && !principal.isString()) {
        throw new InvalidRequestState("payload principal is not a string");
      }
      JsonNode issuedAt = node.get(ISSUED_AT);
      if (issuedAt == null || !issuedAt.isIntegralNumber() || !issuedAt.canConvertToLong()) {
        throw new InvalidRequestState("payload has no issued-at time");
      }
      return new TokenPayload(
          string(node, METHOD),
          string(node, TARGET),
          arguments,
          principal == null ? null : principal.stringValue(),
          Instant.ofEpochMilli(issuedAt.longValue()),
          string(node, EXECUTION_ID),
          Journal.fromJson(node.get(JOURNAL)));
    } catch (JacksonException | IllegalArgumentException _) {
      throw new InvalidRequestState("payload is not valid");
    }
  }

  private static String string(JsonNode node, String field) {
    JsonNode value = node.get(field);
    if (value == null || !value.isString()) {
      throw new InvalidRequestState("payload has no string \"" + field + "\"");
    }
    return value.stringValue();
  }
}
