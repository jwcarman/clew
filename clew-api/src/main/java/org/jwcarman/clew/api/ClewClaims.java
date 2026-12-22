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

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import java.math.BigInteger;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * An immutable snapshot of a caller's claims, read by kind: {@link #getString}, {@link
 * #getBoolean}, {@link #getLong}, {@link #getDouble} and {@link #getStrings}. A handler reads it
 * from {@link ClewIdentity#claims()}.
 *
 * <p>A claim holds one of five kinds: a string, a boolean, a {@code Long}, a finite {@code Double}
 * or a list of strings. {@link #of} puts each value in its kind and refuses any other, so that a
 * handler sees the same claims whether it runs on the request or as a task on another node.
 *
 * <p>A getter never fails on a mismatch: a claim that is absent, or of another kind, reads as
 * empty; {@link #names()} tells the two apart. An access check must refuse the caller when a claim
 * it needs is empty.
 *
 * <p>Two instances are equal when they hold the same claims. {@link #toString()} shows the claims'
 * names only, never their values, so that logging claims cannot leak what they hold.
 *
 * <p>In JSON the claims are one object, a member per claim.
 */
public final class ClewClaims {

  /** No claims. */
  public static final ClewClaims NONE = new ClewClaims(Map.of());

  /** Each claim in its kind; immutable. */
  private final Map<String, Object> values;

  private ClewClaims(Map<String, Object> values) {
    this.values = values;
  }

  /**
   * Copies {@code claims}, each value in the kind a claim holds:
   *
   * <ul>
   *   <li>a {@code String} or a {@code Boolean} stays as it is;
   *   <li>a {@code Long}, {@code Integer}, {@code Short} or {@code Byte} becomes a {@code Long},
   *       and a {@code BigInteger} too when it fits one;
   *   <li>a finite {@code Double} or {@code Float} becomes a {@code Double};
   *   <li>a {@code List} of non-null strings becomes an immutable copy.
   * </ul>
   *
   * Any other value is refused: null, a non-finite number, a {@code BigInteger} beyond {@code
   * Long}, a {@code BigDecimal}, a set, a map or a list holding anything but strings among them.
   *
   * @param claims the claims by name; null is none
   * @return the claims
   * @throws IllegalArgumentException if a claim has a null name, or a value no claim may hold (the
   *     message names the claim and the value's type, never the value)
   */
  @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
  public static ClewClaims of(Map<String, ?> claims) {
    return claims == null ? NONE : new ClewClaims(normalize(claims));
  }

  /** The claims, each in its kind, in an immutable map. */
  private static Map<String, Object> normalize(Map<String, ?> claims) {
    Map<String, Object> normalized = HashMap.newHashMap(claims.size());
    claims.forEach((name, value) -> {
      if (name == null) {
        throw new IllegalArgumentException("A claim's name must not be null");
      }
      Object kind = kindOf(value);
      if (kind == null) {
        throw new IllegalArgumentException(
            ("The claim '%s' holds %s, which no claim may hold: claims are strings, booleans,"
                    + " integers within a long, finite numbers and lists of strings")
                .formatted(name, value == null ? "null" : "a " + value.getClass().getName()));
      }
      normalized.put(name, kind);
    });
    return Map.copyOf(normalized);
  }

  /**
   * Returns {@code value} in the kind a claim holds, or null when no claim may hold it. This is the
   * one rule for claim values, which {@link #of} states; clew's JWT resolver and its task stores
   * build claims through {@link #of}, so they go by it too.
   */
  private static Object kindOf(Object value) {
    return switch (value) {
      case String text -> text;
      case Boolean flag -> flag;
      case Long number -> number;
      case Integer number -> number.longValue();
      case Short number -> number.longValue();
      case Byte number -> number.longValue();
      case BigInteger big when big.bitLength() < Long.SIZE -> big.longValue();
      case Double number when Double.isFinite(number) -> number;
      case Float number when Float.isFinite(number) -> number.doubleValue();
      case List<?> list when list.stream().allMatch(String.class::isInstance) -> List.copyOf(list);
      case null, default -> null;
    };
  }

  /**
   * Returns a claim that is a string.
   *
   * @param name the claim's name
   * @return the string; empty when the claim is absent or of another kind
   */
  public Optional<String> getString(String name) {
    return get(name, String.class);
  }

  /**
   * Returns a claim that is a boolean.
   *
   * @param name the claim's name
   * @return the boolean; empty when the claim is absent or of another kind
   */
  public Optional<Boolean> getBoolean(String name) {
    return get(name, Boolean.class);
  }

  /**
   * Returns a claim that is an integral number. A fractional claim is of another kind, even one
   * with a whole value such as {@code 2.0}.
   *
   * @param name the claim's name
   * @return the number; empty when the claim is absent or of another kind
   */
  public Optional<Long> getLong(String name) {
    return get(name, Long.class);
  }

  /**
   * Returns a claim that is a fractional number. An integral claim is of another kind, so read a
   * claim that may be either with {@link #getLong} too.
   *
   * @param name the claim's name
   * @return the number; empty when the claim is absent or of another kind
   */
  public Optional<Double> getDouble(String name) {
    return get(name, Double.class);
  }

  /**
   * Returns a claim that is a list of strings. A single string reads as a list of one, since a
   * token's {@code aud}, for one, may be either; it is never split, so a space-separated {@code
   * scope} is one string.
   *
   * <p>An empty list passes {@code containsAll} and {@code allMatch}, so an access check looks for
   * the value it requires with {@code contains}, or refuses an empty list first.
   *
   * @param name the claim's name
   * @return the strings, immutable; empty when the claim is absent or of another kind
   */
  public List<String> getStrings(String name) {
    return switch (values.get(name)) {
      case String text -> List.of(text);
      case List<?> list -> list.stream().map(String.class::cast).toList();
      case null, default -> List.of();
    };
  }

  private <T> Optional<T> get(String name, Class<T> kind) {
    return Optional.ofNullable(values.get(name)).filter(kind::isInstance).map(kind::cast);
  }

  /** Returns the names of the claims held, in no particular order, as an immutable set. */
  public Set<String> names() {
    return values.keySet();
  }

  /** Returns whether there are no claims. */
  public boolean isEmpty() {
    return values.isEmpty();
  }

  /**
   * Returns the claims as an immutable map, to hand them to another library, such as Spring
   * Security's {@code Jwt}. Each value is a {@code String}, {@code Boolean}, {@code Long}, {@code
   * Double} or {@code List<String>}. To read a claim, prefer the typed getters, which need no cast.
   */
  @JsonValue
  public Map<String, Object> asMap() {
    return values;
  }

  /** Returns whether {@code other} holds the same claims. */
  @Override
  public boolean equals(Object other) {
    return other instanceof ClewClaims claims && values.equals(claims.values);
  }

  @Override
  public int hashCode() {
    return values.hashCode();
  }

  /** Returns the claims' names, sorted; the values are left out, so that logs never show them. */
  @Override
  public String toString() {
    return "ClewClaims" + new TreeSet<>(names());
  }
}
