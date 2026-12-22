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
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

/**
 * The AES-256 keys that seal {@code requestState} tokens and event cursors: one active key, which
 * seals new tokens, plus optional previous keys, which still open tokens sealed before a rotation.
 *
 * <p>Each key is standard base64 that decodes to exactly 32 bytes; generate one with {@code openssl
 * rand -base64 32}. A key is identified by its key ID, the first 8 bytes of its SHA-256 digest.
 * Validation fails fast with an {@link IllegalArgumentException} whose message starts with the
 * property path ({@code clew.replay.active-key} or {@code clew.replay.previous-keys[i]}) and never
 * contains a key's value.
 *
 * <p>There is always an active key. With none configured, {@link #ephemeral()} makes a random one
 * that lives only as long as the process.
 */
public final class ReplayKeys {

  static final int KEY_ID_BYTES = 8;

  private static final String ACTIVE_KEY = "clew.replay.active-key";
  private static final String PREVIOUS_KEYS = "clew.replay.previous-keys";
  private static final int KEY_BYTES = 32;
  private static final SecureRandom RANDOM = new SecureRandom();

  private final long activeId;
  private final Map<Long, SecretKey> keysById;
  private final boolean ephemeral;

  private ReplayKeys(long activeId, Map<Long, SecretKey> keysById, boolean ephemeral) {
    this.activeId = activeId;
    this.keysById = keysById;
    this.ephemeral = ephemeral;
  }

  /**
   * Validates and holds the configured keys.
   *
   * @param activeBase64 the active key ({@code clew.replay.active-key})
   * @param previousBase64 the previous keys ({@code clew.replay.previous-keys}), possibly empty
   * @throws IllegalArgumentException if the active key is unset (null) while previous keys are set,
   *     if a key is blank, is not valid base64, does not decode to 32 bytes or duplicates an
   *     earlier key
   */
  public static ReplayKeys of(String activeBase64, List<String> previousBase64) {
    Objects.requireNonNull(previousBase64, "previousBase64");
    if (activeBase64 == null && !previousBase64.isEmpty()) {
      throw new IllegalArgumentException(
          ACTIVE_KEY + ": is required when " + PREVIOUS_KEYS + " is set");
    }
    Map<Long, SecretKey> keysById = new LinkedHashMap<>();
    long activeId = add(keysById, ACTIVE_KEY, decode(ACTIVE_KEY, activeBase64));
    for (int i = 0; i < previousBase64.size(); i++) {
      String property = PREVIOUS_KEYS + "[" + i + "]";
      add(keysById, property, decode(property, previousBase64.get(i)));
    }
    return new ReplayKeys(activeId, Map.copyOf(keysById), false);
  }

  /**
   * A random active key from a {@link SecureRandom}, for when none is configured. Tokens sealed
   * with it open only in this process, and only until it ends.
   */
  public static ReplayKeys ephemeral() {
    byte[] bytes = new byte[KEY_BYTES];
    RANDOM.nextBytes(bytes);
    Map<Long, SecretKey> keysById = new LinkedHashMap<>();
    long activeId = add(keysById, ACTIVE_KEY, bytes);
    return new ReplayKeys(activeId, Map.copyOf(keysById), true);
  }

  /** Whether the active key is {@linkplain #ephemeral() ephemeral} rather than configured. */
  public boolean isEphemeral() {
    return ephemeral;
  }

  /**
   * How many keys there are: the active key and the previous keys. Only the count is exposed, never
   * a key or its ID.
   */
  public int count() {
    return keysById.size();
  }

  /** The active key's ID. */
  long activeId() {
    return activeId;
  }

  /** The active key. */
  SecretKey active() {
    return keysById.get(activeId);
  }

  /** The key with the given ID, if it is the active key or a previous key. */
  Optional<SecretKey> find(long keyId) {
    return Optional.ofNullable(keysById.get(keyId));
  }

  /** The key ID of raw key bytes: the first 8 bytes of their SHA-256 digest. */
  static long keyId(byte[] key) {
    return ByteBuffer.wrap(sha256().digest(key), 0, KEY_ID_BYTES).getLong();
  }

  /** Adds the key in {@code bytes}, then zeroes them. */
  private static long add(Map<Long, SecretKey> keysById, String property, byte[] bytes) {
    try {
      long id = keyId(bytes);
      if (keysById.containsKey(id)) {
        throw new IllegalArgumentException(property + ": duplicates an earlier key");
      }
      keysById.put(id, new SecretKeySpec(bytes, "AES"));
      return id;
    } finally {
      Arrays.fill(bytes, (byte) 0);
    }
  }

  private static byte[] decode(String property, String base64) {
    if (base64 == null || base64.isBlank()) {
      throw new IllegalArgumentException(property + ": must not be blank");
    }
    byte[] bytes;
    try {
      bytes = Base64.getDecoder().decode(base64);
    } catch (IllegalArgumentException _) {
      // The decoder's own message quotes the offending character, so it is not carried over.
      throw new IllegalArgumentException(property + ": is not valid base64");
    }
    if (bytes.length != KEY_BYTES) {
      int length = bytes.length;
      Arrays.fill(bytes, (byte) 0);
      throw new IllegalArgumentException(
          property
              + ": must decode to exactly "
              + KEY_BYTES
              + " bytes, but decodes to "
              + length
              + "; generate one with openssl rand -base64 32");
    }
    return bytes;
  }

  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is required of every Java platform", e);
    }
  }

  @Override
  public String toString() {
    return "ReplayKeys[keys=" + count() + "]";
  }
}
