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
package org.jwcarman.clew.engine.encryption;

import java.io.Serial;
import java.util.HexFormat;
import java.util.OptionalLong;

/**
 * A sealed token that could not be opened. The message is always {@code Invalid token}, whatever
 * went wrong, so a client learns nothing from it; {@link #reason()} says what went wrong for the
 * server's log, and never quotes the token. It carries no stack trace, since clients can trigger it
 * at will.
 *
 * <p>A token whose header names a key this node does not hold is told apart by {@link
 * #unknownKeyId()}, so the server can say that its nodes may hold different keys. The key ID is in
 * the token's cleartext header, so it is no secret.
 */
public final class InvalidToken extends RuntimeException {

  @Serial private static final long serialVersionUID = 1L;

  private final String reason;
  private final Long unknownKeyId;

  /**
   * Creates one.
   *
   * @param reason what went wrong, for the server's log; never the token's text
   */
  public InvalidToken(String reason) {
    this(reason, null);
  }

  private InvalidToken(String reason, Long unknownKeyId) {
    super("Invalid token", null, false, false);
    this.reason = reason;
    this.unknownKeyId = unknownKeyId;
  }

  /** A well-formed token sealed under a key this node does not hold. */
  static InvalidToken unknownKey(long keyId) {
    return new InvalidToken("unknown key ID " + hex(keyId), keyId);
  }

  /** A key ID as 16 lower-case hex digits. */
  public static String hex(long keyId) {
    return HexFormat.of().toHexDigits(keyId);
  }

  /** Why the token was rejected, for the server's log only. */
  public String reason() {
    return reason;
  }

  /** The key ID the token names, if this node does not hold that key. */
  public OptionalLong unknownKeyId() {
    return unknownKeyId == null ? OptionalLong.empty() : OptionalLong.of(unknownKeyId);
  }
}
