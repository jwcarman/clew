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
import java.util.Base64;
import java.util.Objects;
import java.util.Optional;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Seals bytes into opaque tokens with AES-256-GCM, and opens them.
 *
 * <p>A token is {@code base64url-nopad(version ‖ keyId[8] ‖ nonce[12] ‖ ciphertext ‖ tag[16])}. The
 * nonce is fresh from a {@link SecureRandom} for every token. The header ({@code version ‖ keyId})
 * followed by the purpose is bound as additional authenticated data, so a token sealed for one use
 * never opens for another, even if its version byte is rewritten. The purpose itself is not in the
 * token.
 *
 * <p>A token is checked before it is decoded: it must be no longer than its caller's limit, and
 * canonical base64url (no padding, no stray trailing bits). A {@link Cipher} is made per call,
 * because it is not thread-safe.
 */
public final class Sealer {

  private static final int HEADER_BYTES = 1 + ReplayKeys.KEY_ID_BYTES;
  private static final int NONCE_BYTES = 12;
  private static final int TAG_BITS = 128;
  private static final int MIN_TOKEN_BYTES = HEADER_BYTES + NONCE_BYTES + TAG_BITS / Byte.SIZE;
  private static final String TRANSFORMATION = "AES/GCM/NoPadding";
  private static final SecureRandom RANDOM = new SecureRandom();
  private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
  private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

  private final ReplayKeys keys;

  /**
   * Creates a sealer.
   *
   * @param keys the keys that seal and open tokens
   */
  public Sealer(ReplayKeys keys) {
    this.keys = Objects.requireNonNull(keys, "keys");
  }

  /**
   * Seals {@code plaintext} with the active key.
   *
   * @param version the token's first byte, which says what kind of token it is
   * @param purpose what the token is for, authenticated but not written; possibly empty
   * @param plaintext the bytes to seal
   */
  public String seal(byte version, byte[] purpose, byte[] plaintext) {
    byte[] header = ByteBuffer.allocate(HEADER_BYTES).put(version).putLong(keys.activeId()).array();
    byte[] nonce = new byte[NONCE_BYTES];
    RANDOM.nextBytes(nonce);
    byte[] sealed;
    try {
      sealed =
          cipher(Cipher.ENCRYPT_MODE, keys.active(), header, purpose, nonce).doFinal(plaintext);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("AES-GCM could not seal a token", e);
    }
    return ENCODER.encodeToString(
        ByteBuffer.allocate(header.length + nonce.length + sealed.length)
            .put(header)
            .put(nonce)
            .put(sealed)
            .array());
  }

  /**
   * Opens a token, or gives empty, whatever is wrong with it.
   *
   * @param version the version it must have
   * @param purpose the purpose it must have been sealed for
   * @param token the token, as a client sent it; possibly null
   * @param maxLength the longest token to decode, in characters
   */
  public Optional<byte[]> open(byte version, byte[] purpose, String token, int maxLength) {
    try {
      return Optional.of(unseal(version, purpose, token, maxLength));
    } catch (InvalidRequestState _) {
      return Optional.empty();
    }
  }

  /**
   * Opens a token as {@link #open} does, but says why one does not open, for the server's log.
   *
   * @throws InvalidRequestState if the token is missing, is too long, is not canonical base64url,
   *     is too short, has another version or an unknown key ID, or fails authentication
   */
  byte[] unseal(byte version, byte[] purpose, String token, int maxLength) {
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
    if (buffer.get() != version) {
      throw new InvalidRequestState("unknown token version");
    }
    long keyId = buffer.getLong();
    SecretKey key = keys.find(keyId).orElseThrow(() -> InvalidRequestState.unknownKey(keyId));
    byte[] header = new byte[HEADER_BYTES];
    System.arraycopy(bytes, 0, header, 0, HEADER_BYTES);
    byte[] nonce = new byte[NONCE_BYTES];
    buffer.get(nonce);
    Cipher cipher = cipher(Cipher.DECRYPT_MODE, key, header, purpose, nonce);
    try {
      return cipher.doFinal(bytes, buffer.position(), buffer.remaining());
    } catch (GeneralSecurityException _) {
      throw new InvalidRequestState("authentication failed");
    }
  }

  /** The length, in characters, of a token whose plaintext has {@code plaintextBytes}. */
  static long tokenLength(long plaintextBytes) {
    // Unpadded base64 spends 4 characters on every 3 bytes, and 2 or 3 on a final 1 or 2.
    return ((MIN_TOKEN_BYTES + plaintextBytes) * 4 + 2) / 3;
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

  private static Cipher cipher(
      int mode, SecretKey key, byte[] header, byte[] purpose, byte[] nonce) {
    try {
      Cipher cipher = Cipher.getInstance(TRANSFORMATION);
      cipher.init(mode, key, new GCMParameterSpec(TAG_BITS, nonce));
      cipher.updateAAD(header);
      cipher.updateAAD(purpose);
      return cipher;
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("AES-GCM is not available", e);
    }
  }
}
