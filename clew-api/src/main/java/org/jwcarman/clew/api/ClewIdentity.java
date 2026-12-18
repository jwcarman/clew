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
package org.jwcarman.clew.api;

import java.util.Map;

/**
 * Who is calling: the issuer that vouched for the caller, the caller's subject at that issuer, and
 * a snapshot of selected claims. A handler reads it from {@link ClewContext#identity()}. It never
 * holds a credential: no token, password or key reaches a handler through it.
 *
 * <p>{@link #ANONYMOUS} stands for an unauthenticated caller. An identity with a subject and no
 * issuer is what a plain servlet {@code Principal} gives: its name is the subject.
 *
 * <p>{@link #key()} is what clew compares to decide whether two requests come from the same caller,
 * for example whether a caller owns a task. Claims never take part in it.
 *
 * <p>{@link #toString()} shows the issuer and subject only, never the claims, so that logging an
 * identity cannot leak what the claims hold.
 *
 * @param issuer the issuer that vouched for the caller, such as a token's {@code iss}; null when
 *     the identity comes from a plain principal, or is anonymous
 * @param subject the caller's subject at the issuer, such as a token's {@code sub}, or the
 *     principal's name; null only when anonymous
 * @param claims a snapshot of selected claims; null is treated as empty, and the map is copied
 *     defensively (so it must not contain null keys or values)
 */
public record ClewIdentity(String issuer, String subject, Map<String, Object> claims) {

  private static final char[] HEX = "0123456789ABCDEF".toCharArray();

  /** The unauthenticated caller: no issuer, no subject and no claims. */
  public static final ClewIdentity ANONYMOUS = new ClewIdentity(null, null, Map.of());

  /**
   * Copies the claims.
   *
   * @throws IllegalArgumentException if there is an issuer but no subject
   */
  public ClewIdentity {
    if (issuer != null && subject == null) {
      throw new IllegalArgumentException("An identity with an issuer must have a subject");
    }
    claims = claims == null ? Map.of() : Map.copyOf(claims);
  }

  /** Returns whether this is an unauthenticated caller, which has no subject. */
  public boolean isAnonymous() {
    return subject == null;
  }

  /**
   * Returns the key that tells callers apart: always the two-element JSON array text {@code
   * ["<issuer>","<subject>"]}, with {@code null} in place of a missing issuer (as in {@code
   * [null,"bob"]}), so that no two issuer and subject pairs share a key whatever their strings
   * hold; null when anonymous.
   */
  public String key() {
    if (subject == null) {
      return null;
    }
    StringBuilder json =
        new StringBuilder((issuer == null ? 4 : issuer.length() + 2) + subject.length() + 5);
    json.append('[');
    if (issuer == null) {
      json.append("null");
    } else {
      appendJsonString(json, issuer);
    }
    json.append(',');
    appendJsonString(json, subject);
    return json.append(']').toString();
  }

  /** Returns the issuer and subject; the claims are left out, so that logs never show them. */
  @Override
  public String toString() {
    return "ClewIdentity[issuer=" + issuer + ", subject=" + subject + "]";
  }

  /**
   * Appends {@code text} as a JSON string literal, escaped exactly as clew's wire mapper (a default
   * Jackson {@code JsonMapper}) writes it: {@code "} and {@code \} are backslash-escaped, the
   * control characters below U+0020 use their short escape where JSON has one, and otherwise a
   * backslash, {@code u00} and two upper-case hex digits; every other character is written as it
   * is.
   */
  private static void appendJsonString(StringBuilder json, String text) {
    json.append('"');
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      switch (c) {
        case '"' -> json.append("\\\"");
        case '\\' -> json.append("\\\\");
        case '\b' -> json.append("\\b");
        case '\f' -> json.append("\\f");
        case '\n' -> json.append("\\n");
        case '\r' -> json.append("\\r");
        case '\t' -> json.append("\\t");
        default -> {
          if (c < 0x20) {
            json.append("\\u00").append(HEX[c >> 4]).append(HEX[c & 0xF]);
          } else {
            json.append(c);
          }
        }
      }
    }
    json.append('"');
  }
}
