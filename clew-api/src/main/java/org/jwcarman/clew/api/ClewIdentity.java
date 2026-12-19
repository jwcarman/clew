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

import java.math.BigInteger;
import java.util.HashMap;
import java.util.List;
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
 *     the identity comes from a plain principal, or is anonymous; never blank
 * @param subject the caller's subject at the issuer, such as a token's {@code sub}, or the
 *     principal's name; never blank, and null only when anonymous, which has no issuer and no
 *     claims
 * @param claims a snapshot of selected claims, copied into an immutable map; null is empty. Each
 *     value is held in one kind: a {@code String} or {@code Boolean} as it is; a {@code Long},
 *     {@code Integer}, {@code Short} or {@code Byte} as a {@code Long}, and a {@code BigInteger}
 *     too when it fits one; a finite {@code Double} or {@code Float} as a {@code Double}; a {@code
 *     List} of non-null strings as an immutable {@code List<String>}. Any other value, null or a
 *     non-finite number among them, is rejected, so that a handler sees the same claims whether it
 *     runs on the request or as a task on another node
 */
public record ClewIdentity(String issuer, String subject, Map<String, Object> claims) {

  private static final char[] HEX = "0123456789ABCDEF".toCharArray();

  /** The unauthenticated caller: no issuer, no subject and no claims. */
  public static final ClewIdentity ANONYMOUS = new ClewIdentity(null, null, Map.of());

  /**
   * Checks the subject and copies the claims, each in the kind the {@code claims} component names,
   * into an immutable map.
   *
   * @throws IllegalArgumentException if the subject or the issuer is blank; if there is an issuer
   *     or a claim but no subject; or if a claim has a null name, or a value no claim may hold (the
   *     message names the claim and the value's type, never the value)
   */
  public ClewIdentity {
    if (subject == null) {
      if (issuer != null) {
        throw new IllegalArgumentException("An identity with an issuer must have a subject");
      }
      if (claims != null && !claims.isEmpty()) {
        throw new IllegalArgumentException("An identity with claims must have a subject");
      }
    } else if (subject.isBlank()) {
      throw new IllegalArgumentException("An identity's subject must not be blank");
    }
    if (issuer != null && issuer.isBlank()) {
      throw new IllegalArgumentException(
          "An identity's issuer must not be blank; use null for none");
    }
    claims = claims == null ? Map.of() : normalize(claims);
  }

  /** The claims, each in its kind, in an immutable map. */
  private static Map<String, Object> normalize(Map<String, Object> claims) {
    Map<String, Object> normalized = HashMap.newHashMap(claims.size());
    claims.forEach((name, value) -> {
      if (name == null) {
        throw new IllegalArgumentException("A claim's name must not be null");
      }
      Object kind = kindOf(value);
      if (kind == null) {
        throw new IllegalArgumentException(
            ("The claim '%s' holds %s, which no claim may hold: claims are strings, booleans,"
                    + " integers, finite numbers and lists of strings")
                .formatted(name, value == null ? "null" : "a " + value.getClass().getName()));
      }
      normalized.put(name, kind);
    });
    return Map.copyOf(normalized);
  }

  /**
   * Returns {@code value} in the kind a claim holds, or null when no claim may hold it. This is the
   * one rule for claim values; clew's JWT resolver and its task stores build identities through the
   * constructor, so they go by it too.
   *
   * <ul>
   *   <li>a {@code String} or a {@code Boolean} stays as it is;
   *   <li>a {@code Long}, {@code Integer}, {@code Short} or {@code Byte} becomes a {@code Long},
   *       and a {@code BigInteger} too when it fits one, staying a {@code BigInteger} otherwise;
   *   <li>a finite {@code Double} or {@code Float} becomes a {@code Double};
   *   <li>a {@code List} of non-null strings becomes an immutable copy, a {@code List<String>}.
   * </ul>
   *
   * Anything else, null, a non-finite number, a {@code BigDecimal}, a set, a map or a list holding
   * anything but strings among them, gives null.
   *
   * @param value a candidate claim value
   * @return the value in its claim kind; null when it is none
   */
  private static Object kindOf(Object value) {
    return switch (value) {
      case String text -> text;
      case Boolean flag -> flag;
      case Long number -> number;
      case Integer number -> number.longValue();
      case Short number -> number.longValue();
      case Byte number -> number.longValue();
      case BigInteger big -> big.bitLength() < Long.SIZE ? (Object) big.longValue() : big;
      case Double number when Double.isFinite(number) -> number;
      case Float number when Float.isFinite(number) -> number.doubleValue();
      case List<?> list when list.stream().allMatch(String.class::isInstance) -> List.copyOf(list);
      case null, default -> null;
    };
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
