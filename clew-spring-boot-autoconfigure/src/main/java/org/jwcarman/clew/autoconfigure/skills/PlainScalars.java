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

package org.jwcarman.clew.autoconfigure.skills;

import java.math.BigInteger;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * How YAML 1.1, the YAML 1.2 core schema and the YAML 1.2 JSON schema read a plain scalar, for
 * {@link SkillFrontmatter}'s refusals.
 *
 * <p>Each pattern is small and anchored by {@link Matcher#matches()}; quantifiers that could give
 * back what a neighbour needs are possessive, so no pattern backtracks more than linearly.
 */
final class PlainScalars {

  /** The YAML 1.1 date. */
  private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");

  /** The YAML 1.1 timestamp up to its time zone, matched from the start of a scalar. */
  private static final Pattern DATE_TIME =
      Pattern.compile(
          "\\d{4}-\\d{1,2}-\\d{1,2}(?:[Tt]|[ \t]++)\\d{1,2}:\\d{2}:\\d{2}(?:\\.\\d*+)?+");

  /** The time zone that may end a YAML 1.1 timestamp. */
  private static final Pattern TIME_ZONE =
      Pattern.compile("[ \t]*+(?:Z|[-+]\\d{1,2}(?::\\d{2})?+)");

  /** The YAML 1.1 booleans, and {@code =}, its value type. */
  private static final Set<String> YAML_11_WORDS =
      Set.of(
          "y", "Y", "yes", "Yes", "YES", "n", "N", "no", "No", "NO", "on", "On", "ON", "off", "Off",
          "OFF", "=");

  /** A leading zero: an octal (or, with '_' or 8 or 9, a decimal) in YAML 1.1. */
  private static final Pattern LEADING_ZERO = Pattern.compile("[-+]?+0[\\d_]++");

  /** The YAML 1.2 core octal. */
  private static final Pattern OCTAL = Pattern.compile("0o[0-7]++");

  /** The YAML 1.1 binary. */
  private static final Pattern BINARY = Pattern.compile("[-+]?+0b[01_]++");

  /** A signed hexadecimal, an integer only in YAML 1.1. */
  private static final Pattern SIGNED_HEX = Pattern.compile("[-+]0x[\\da-fA-F_]++");

  /** A hexadecimal with a '_', an integer only in YAML 1.1. */
  private static final Pattern HEX_WITH_UNDERSCORE =
      Pattern.compile("0x[\\da-fA-F]*+_[\\da-fA-F_]*+");

  /** A number with a '_' before any '.', a number only in YAML 1.1. */
  private static final Pattern WHOLE_WITH_UNDERSCORE =
      Pattern.compile("[-+]?+\\d\\d*+_[\\d_]*+(?:\\.[\\d_]*+(?:[eE][-+]\\d++)?+)?+");

  /** A number with a '_' after its '.', a number only in YAML 1.1. */
  private static final Pattern FRACTION_WITH_UNDERSCORE =
      Pattern.compile("[-+]?+\\d[\\d_]*+\\.\\d*+_[\\d_]*+(?:[eE][-+]\\d++)?+");

  /** A number starting with '.' and holding a '_', a number only in YAML 1.1. */
  private static final Pattern POINT_WITH_UNDERSCORE =
      Pattern.compile("\\.\\d\\d*+_[\\d_]*+(?:[eE][-+]\\d++)?+");

  /** A signed number starting with '.', which YAML 1.1 reads as a string. */
  private static final Pattern SIGNED_POINT = Pattern.compile("[-+]\\.\\d++(?:[eE][-+]?+\\d++)?+");

  /** The YAML 1.1 base 60 number. */
  private static final Pattern SEXAGESIMAL =
      Pattern.compile("[-+]?+\\d[\\d_]*+(?::[0-5]?\\d)++(?:\\.[\\d_]*+)?+");

  /** Plain scalars, other than words, that YAML 1.1 and the core schema read differently. */
  private static final List<Pattern> YAML_11_NUMBERS =
      List.of(
          LEADING_ZERO,
          OCTAL,
          BINARY,
          SIGNED_HEX,
          HEX_WITH_UNDERSCORE,
          WHOLE_WITH_UNDERSCORE,
          FRACTION_WITH_UNDERSCORE,
          POINT_WITH_UNDERSCORE,
          SIGNED_POINT,
          SEXAGESIMAL);

  /**
   * Classic SnakeYAML's float (its {@code Resolver.FLOAT}) that starts with a digit and has a '.',
   * with '_' anywhere before it and an optional exponent after it.
   */
  private static final Pattern SNAKEYAML_DIGIT_POINT_FLOAT =
      Pattern.compile("[-+]?+\\d[\\d_]*+\\.[\\d_]*+(?:[eE][-+]?+\\d++)?+");

  /**
   * Classic SnakeYAML's float (its {@code Resolver.FLOAT}) that starts with a digit and has an
   * exponent but no '.', with '_' anywhere before the exponent.
   */
  private static final Pattern SNAKEYAML_DIGIT_EXPONENT_FLOAT =
      Pattern.compile("[-+]?+\\d[\\d_]*+[eE][-+]?+\\d++");

  /** Classic SnakeYAML's float (its {@code Resolver.FLOAT}) that starts with '.'. */
  private static final Pattern SNAKEYAML_POINT_FLOAT =
      Pattern.compile("[-+]?+\\.[\\d_]++(?:[eE][-+]?+\\d++)?+");

  private static final Pattern NOT_FINITE =
      Pattern.compile("[-+]?+\\.(?:inf|Inf|INF)|\\.(?:nan|NaN|NAN)");

  /**
   * The non-string words that the YAML 1.2 core schema, the YAML 1.2 JSON schema and YAML 1.1 all
   * read alike: empty and lowercase null and booleans.
   */
  private static final Set<String> AGREED_WORDS = Set.of("", "null", "true", "false");

  /** The JSON integer, which every host reads alike. */
  private static final Pattern JSON_INT = Pattern.compile("-?+(?:0|[1-9]\\d*+)");

  /** The JSON float with a fraction and, if any, a signed exponent: every host reads it alike. */
  private static final Pattern JSON_FLOAT =
      Pattern.compile("-?+(?:0|[1-9]\\d*+)\\.\\d++(?:[eE][-+]\\d++)?+");

  private static final Set<String> NULL = Set.of("null", "Null", "NULL", "");
  private static final Set<String> TRUE = Set.of("true", "True", "TRUE");
  private static final Set<String> FALSE = Set.of("false", "False", "FALSE");
  private static final Pattern INT = Pattern.compile("[-+]?+\\d++");
  private static final Pattern HEX = Pattern.compile("0x[\\da-fA-F]++");

  /** The YAML 1.2 core float that starts with '.'. */
  private static final Pattern POINT_FLOAT = Pattern.compile("[-+]?+\\.\\d++(?:[eE][-+]?+\\d++)?+");

  /** The YAML 1.2 core float that starts with a digit. */
  private static final Pattern DIGIT_FLOAT =
      Pattern.compile("[-+]?+\\d++(?:\\.\\d*+)?+(?:[eE][-+]?+\\d++)?+");

  private PlainScalars() {}

  /** Whether YAML 1.1 reads {@code plain} as a date or a timestamp. */
  static boolean isTimestamp(String plain) {
    if (DATE.matcher(plain).matches()) {
      return true;
    }
    Matcher dateTime = DATE_TIME.matcher(plain);
    if (!dateTime.lookingAt()) {
      return false;
    }
    return dateTime.end() == plain.length()
        || TIME_ZONE.matcher(plain.substring(dateTime.end())).matches();
  }

  /** Whether YAML 1.1 and the YAML 1.2 core schema read {@code plain} differently. */
  static boolean isAmbiguous(String plain) {
    return YAML_11_WORDS.contains(plain)
        || YAML_11_NUMBERS.stream().anyMatch(pattern -> pattern.matcher(plain).matches())
        || isAmbiguousExponent(plain)
        || isSnakeYamlOnlyFloat(plain);
  }

  /**
   * Whether classic SnakeYAML, which reads YAML 1.1, reads {@code plain} as a float where the core
   * schema reads a string: {@code 1_0e3} or {@code ._5}, say.
   */
  private static boolean isSnakeYamlOnlyFloat(String plain) {
    return (SNAKEYAML_DIGIT_POINT_FLOAT.matcher(plain).matches()
            || SNAKEYAML_DIGIT_EXPONENT_FLOAT.matcher(plain).matches()
            || SNAKEYAML_POINT_FLOAT.matcher(plain).matches())
        && resolve(plain) instanceof String;
  }

  /**
   * Whether {@code plain} is a core schema float with an exponent that YAML 1.1 reads as a string:
   * one with no '.' or an unsigned exponent.
   */
  private static boolean isAmbiguousExponent(String plain) {
    int exponent = indexOfExponent(plain);
    return exponent >= 0
        && isFloat(plain)
        && (plain.indexOf('.') < 0 || !isSign(plain.charAt(exponent + 1)));
  }

  /** Whether some host reads {@code plain} as an infinity or not a number. */
  static boolean isNotFinite(String plain) {
    return NOT_FINITE.matcher(plain).matches()
        || (isFloat(plain)
            && !INT.matcher(plain).matches()
            && Double.isInfinite(Double.parseDouble(plain)));
  }

  /**
   * Whether the core schema reads a plain scalar as a non-string that some host reads otherwise.
   */
  static boolean isDisputed(String plain) {
    return !isAgreed(plain) && !(resolve(plain) instanceof String);
  }

  private static boolean isAgreed(String plain) {
    return AGREED_WORDS.contains(plain)
        || JSON_INT.matcher(plain).matches()
        || JSON_FLOAT.matcher(plain).matches();
  }

  /** Resolves a plain scalar that passed the refusals by the YAML 1.2 core schema. */
  static Object resolve(String plain) {
    if (NULL.contains(plain)) {
      return null;
    }
    if (TRUE.contains(plain)) {
      return Boolean.TRUE;
    }
    if (FALSE.contains(plain)) {
      return Boolean.FALSE;
    }
    if (INT.matcher(plain).matches()) {
      return integer(new BigInteger(plain));
    }
    if (HEX.matcher(plain).matches()) {
      return integer(new BigInteger(plain.substring(2), 16));
    }
    if (isFloat(plain)) {
      return Double.parseDouble(plain);
    }
    return plain;
  }

  private static boolean isFloat(String plain) {
    return POINT_FLOAT.matcher(plain).matches() || DIGIT_FLOAT.matcher(plain).matches();
  }

  private static int indexOfExponent(String plain) {
    int lower = plain.indexOf('e');
    return lower >= 0 ? lower : plain.indexOf('E');
  }

  private static boolean isSign(char c) {
    return c == '-' || c == '+';
  }

  private static Object integer(BigInteger value) {
    if (value.bitLength() < Long.SIZE) {
      return value.longValueExact();
    }
    return value;
  }
}
