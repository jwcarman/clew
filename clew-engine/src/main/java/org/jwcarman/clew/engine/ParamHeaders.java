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
package org.jwcarman.clew.engine;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;

/**
 * Decodes the value of an {@code Mcp-Param-*} or {@code Mcp-Name} header, as SEP-2243's value
 * encoding defines it: a value written {@code =?base64?<Base64>?=} carries the UTF-8 bytes of the
 * real value; any other value is the value itself.
 */
public final class ParamHeaders {

  /** The name prefix of a header that mirrors a tool argument; the rest is its suffix. */
  public static final String PREFIX = "Mcp-Param-";

  private static final String BASE64_PREFIX = "=?base64?";
  private static final String BASE64_SUFFIX = "?=";

  private ParamHeaders() {}

  /**
   * Returns the value a header carries, or empty if it is malformed.
   *
   * <p>A value that starts with {@code =?base64?} and ends with {@code ?=} (both case-sensitive) is
   * decoded strictly: standard Base64 with its padding, no other characters, no stray bits, and the
   * bytes valid UTF-8. Any other value is taken literally, and must consist of printable ASCII,
   * spaces and tabs, as an HTTP header value must.
   */
  public static Optional<String> decode(String raw) {
    if (raw.length() >= BASE64_PREFIX.length() + BASE64_SUFFIX.length()
        && raw.startsWith(BASE64_PREFIX)
        && raw.endsWith(BASE64_SUFFIX)) {
      return base64(raw.substring(BASE64_PREFIX.length(), raw.length() - BASE64_SUFFIX.length()));
    }
    return isHeaderText(raw) ? Optional.of(raw) : Optional.empty();
  }

  private static Optional<String> base64(String encoded) {
    byte[] bytes;
    try {
      bytes = Base64.getDecoder().decode(encoded);
    } catch (IllegalArgumentException _) {
      return Optional.empty();
    }
    // Java's decoder accepts missing padding and stray low bits; only the canonical form is valid.
    if (!Base64.getEncoder().encodeToString(bytes).equals(encoded)) {
      return Optional.empty();
    }
    try {
      return Optional.of(
          StandardCharsets.UTF_8
              .newDecoder()
              .onMalformedInput(CodingErrorAction.REPORT)
              .onUnmappableCharacter(CodingErrorAction.REPORT)
              .decode(ByteBuffer.wrap(bytes))
              .toString());
    } catch (CharacterCodingException _) {
      return Optional.empty();
    }
  }

  /** Whether {@code value} holds only visible ASCII, spaces and tabs (RFC 9110 field values). */
  private static boolean isHeaderText(String value) {
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      if (c != '\t' && (c < 0x20 || c > 0x7E)) {
        return false;
      }
    }
    return true;
  }
}
