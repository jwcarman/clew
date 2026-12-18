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
package org.jwcarman.clew.engine.resource.internal;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A resource URI template of RFC 6570 simple and reserved expressions, parsed once at startup and
 * matched against requested URIs.
 *
 * <p>{@code {name}} matches one or more characters other than {@code /}, {@code ?} and {@code #}:
 * one path segment. {@code {+name}} also matches {@code /}, so it can capture a multi-segment path,
 * but never {@code ?} or {@code #}. Every other character of the template is a literal that matches
 * only itself. A matched value is percent-decoded ({@code %XX} as UTF-8; {@code +} stays a plus); a
 * malformed escape or invalid UTF-8 means the URI does not match. Any other RFC 6570 operator, a
 * modifier ({@code *}, {@code :n}) or a list ({@code {a,b}}) is rejected.
 *
 * <p>Two expressions must be separated by literal text, and a template has at most one {@code
 * {+name}}. A {@code {name}} value also cannot contain the first character of the literal that
 * follows it (in {@code {key}-end}, {@code key} cannot contain {@code -}); a client percent-encodes
 * that character, as it does {@code /}. So that a {@code {name}} value can always hold a
 * percent-escape, the literal after it may not start with {@code %}. These rules keep matching free
 * of catastrophic backtracking: every {@code {name}} group is possessive, and only the one {@code
 * {+name}} group backtracks.
 */
public final class UriTemplate {

  private static final String OPERATORS = "#./;?&=,!@|";

  /** Dot-separated runs of word characters; possessive, so a long name never recurses deeply. */
  private static final Pattern VARIABLE_NAME = Pattern.compile("\\w++(?:\\.\\w++)*+");

  private static final String SEGMENT_EXCLUDES = "/?#";
  private static final String RESERVED = "([^?#]+)";

  private final String template;
  private final List<String> variables;
  private final int literalLength;
  private final int reservedCount;
  private final String skeleton;
  private final Pattern pattern;

  private UriTemplate(
      String template,
      List<String> variables,
      int literalLength,
      int reservedCount,
      String skeleton,
      Pattern pattern) {
    this.template = template;
    this.variables = List.copyOf(variables);
    this.literalLength = literalLength;
    this.reservedCount = reservedCount;
    this.skeleton = skeleton;
    this.pattern = pattern;
  }

  /**
   * Parses {@code template}.
   *
   * @throws IllegalArgumentException naming the template if an expression is empty, unbalanced or
   *     nested, uses an operator other than {@code +}, a modifier or a list, has an invalid
   *     variable name, or repeats a variable; if two expressions are adjacent, with no literal
   *     between them; if it has more than one {@code {+name}} expression; or if a literal starting
   *     with {@code %} follows a {@code {name}} expression
   */
  public static UriTemplate parse(String template) {
    Objects.requireNonNull(template, "template");
    Parser parser = new Parser(template);
    int i = 0;
    while (i < template.length()) {
      char c = template.charAt(i);
      i =
          switch (c) {
            case '{' -> parser.expression(i);
            case '}' -> throw invalid(template, "has a '}' with no '{' before it");
            default -> {
              parser.literal.append(c);
              yield i + 1;
            }
          };
    }
    return parser.build();
  }

  /** Returns the template as written. */
  public String template() {
    return template;
  }

  /** Returns the variable names, in the order they appear. */
  public List<String> variables() {
    return variables;
  }

  /** Returns how many literal characters the template has, outside its expressions. */
  public int literalLength() {
    return literalLength;
  }

  /** Returns how many {@code {+name}} variables the template has. */
  public int reservedCount() {
    return reservedCount;
  }

  /**
   * Returns the template with its variable names removed ({@code {name}} becomes {@code {}}, {@code
   * {+name}} becomes {@code {+}}): two templates with the same skeleton match the same URIs.
   */
  public String skeleton() {
    return skeleton;
  }

  /**
   * Returns the decoded value of every variable if {@code uri} matches the whole template, or empty
   * if it does not, or if a value has a malformed percent-escape or is not valid UTF-8.
   */
  public Optional<Map<String, String>> match(String uri) {
    Matcher matcher = pattern.matcher(uri);
    if (!matcher.matches()) {
      return Optional.empty();
    }
    Map<String, String> values = new LinkedHashMap<>();
    for (int group = 1; group <= variables.size(); group++) {
      Optional<String> value = decode(matcher.group(group));
      if (value.isEmpty()) {
        return Optional.empty();
      }
      values.put(variables.get(group - 1), value.get());
    }
    return Optional.of(Collections.unmodifiableMap(values));
  }

  @Override
  public String toString() {
    return template;
  }

  /** The state of one {@link #parse}. */
  private static final class Parser {
    private final String template;
    private final List<String> variables = new ArrayList<>();
    private final StringBuilder regex = new StringBuilder();
    private final StringBuilder skeleton = new StringBuilder();
    private final StringBuilder literal = new StringBuilder();
    private int literalLength;
    private int reservedCount;
    private boolean lastWasExpression;
    private boolean simplePending;

    Parser(String template) {
      this.template = template;
    }

    /** Reads the expression whose '{' is at {@code open}; returns the index after its '}'. */
    int expression(int open) {
      int close = template.indexOf('}', open + 1);
      if (close < 0) {
        throw invalid(template, "has a '{' with no '}' after it");
      }
      String expression = template.substring(open + 1, close);
      if (expression.indexOf('{') >= 0) {
        throw invalid(template, "has a '{' inside an expression");
      }
      if (lastWasExpression && literal.isEmpty()) {
        throw invalid(
            template,
            "has two adjacent expressions; separate them with literal text, such as '/' or '-'");
      }
      flushLiteral();
      boolean reserved = expression.startsWith("+");
      String name = variableName(template, reserved ? expression.substring(1) : expression);
      if (variables.contains(name)) {
        throw invalid(template, "uses the variable '%s' more than once".formatted(name));
      }
      if (reserved && reservedCount > 0) {
        throw invalid(
            template, "has more than one {+name} expression; it may have only one {+name}");
      }
      variables.add(name);
      if (reserved) {
        reservedCount++;
        regex.append(RESERVED);
      } else {
        // Its group is written once the next literal is known: see simpleGroup.
        simplePending = true;
      }
      skeleton.append(reserved ? "{+}" : "{}");
      lastWasExpression = true;
      return close + 1;
    }

    UriTemplate build() {
      flushLiteral();
      if (simplePending) {
        regex.append(simpleGroup(""));
      }
      return new UriTemplate(
          template,
          variables,
          literalLength,
          reservedCount,
          skeleton.toString(),
          Pattern.compile(regex.toString()));
    }

    private void flushLiteral() {
      if (!literal.isEmpty()) {
        if (simplePending) {
          if (literal.charAt(0) == '%') {
            throw invalid(
                template,
                "has a '%' right after a {name} expression, so that variable could never hold a"
                    + " percent-escape; start the literal with another character");
          }
          regex.append(simpleGroup(literal.substring(0, 1)));
          simplePending = false;
        }
        lastWasExpression = false;
        literalLength += literal.length();
        regex.append(Pattern.quote(literal.toString()));
        skeleton.append(literal);
        literal.setLength(0);
      }
    }

    /**
     * The group of a {@code {name}} variable followed by {@code next} (empty at the end of the
     * template): one or more characters other than {@code / ? #} and the first character of the
     * literal that follows, matched possessively. Excluding that character is what makes the
     * possessive match correct (the variable can never need to give it back), and possessive groups
     * keep matching linear: only the single {@code {+name}} group ever backtracks.
     */
    private static String simpleGroup(String next) {
      StringBuilder excluded = new StringBuilder(SEGMENT_EXCLUDES);
      if (!next.isEmpty() && SEGMENT_EXCLUDES.indexOf(next.charAt(0)) < 0) {
        char c = next.charAt(0);
        if (!Character.isLetterOrDigit(c)) {
          excluded.append('\\');
        }
        excluded.append(c);
      }
      return "([^" + excluded + "]++)";
    }

    /** The variable named by an expression, with its {@code +} already removed. */
    private static String variableName(String template, String expression) {
      if (expression.isEmpty()) {
        throw invalid(template, "has an empty expression");
      }
      char first = expression.charAt(0);
      if (OPERATORS.indexOf(first) >= 0 || first == '+') {
        throw invalid(
            template,
            "uses the operator '%c'; only {name} and {+name} expressions are supported"
                .formatted(first));
      }
      if (expression.indexOf(',') >= 0) {
        throw invalid(template, "has a list expression; name one variable per expression");
      }
      if (expression.endsWith("*") || expression.indexOf(':') >= 0) {
        throw invalid(template, "uses a modifier (* or :n), which is not supported");
      }
      if (!VARIABLE_NAME.matcher(expression).matches()) {
        throw invalid(
            template,
            "has the invalid variable name '%s'; use letters, digits and underscores"
                .formatted(expression));
      }
      return expression;
    }
  }

  private static IllegalArgumentException invalid(String template, String problem) {
    return new IllegalArgumentException("URI template '%s' %s".formatted(template, problem));
  }

  /** Percent-decodes {@code raw}, or returns empty if an escape is malformed or not UTF-8. */
  private static Optional<String> decode(String raw) {
    if (raw.indexOf('%') < 0) {
      return Optional.of(raw);
    }
    StringBuilder decoded = new StringBuilder(raw.length());
    ByteBuffer bytes = ByteBuffer.allocate(raw.length() / 3);
    int i = 0;
    while (i < raw.length()) {
      if (raw.charAt(i) != '%') {
        decoded.append(raw.charAt(i));
        i++;
        continue;
      }
      i = readEscapes(raw, i, bytes);
      if (i < 0 || !appendUtf8(bytes, decoded)) {
        return Optional.empty();
      }
    }
    return Optional.of(decoded.toString());
  }

  /**
   * Reads the run of {@code %XX} escapes starting at {@code start} into {@code bytes}, ready to be
   * read; returns the index after the run, or -1 if an escape in it is malformed.
   */
  private static int readEscapes(String raw, int start, ByteBuffer bytes) {
    bytes.clear();
    int i = start;
    while (i < raw.length() && raw.charAt(i) == '%') {
      if (i + 2 >= raw.length()) {
        return -1;
      }
      int high = hexValue(raw.charAt(i + 1));
      int low = hexValue(raw.charAt(i + 2));
      if (high < 0 || low < 0) {
        return -1;
      }
      bytes.put((byte) (high << 4 | low));
      i += 3;
    }
    bytes.flip();
    return i;
  }

  /** Appends {@code bytes} decoded as UTF-8; returns false if they are not valid UTF-8. */
  private static boolean appendUtf8(ByteBuffer bytes, StringBuilder decoded) {
    try {
      decoded.append(
          StandardCharsets.UTF_8
              .newDecoder()
              .onMalformedInput(CodingErrorAction.REPORT)
              .onUnmappableCharacter(CodingErrorAction.REPORT)
              .decode(bytes));
      return true;
    } catch (CharacterCodingException _) {
      return false;
    }
  }

  /** The value of an ASCII hex digit, or -1 for any other character. */
  private static int hexValue(char c) {
    if (c >= '0' && c <= '9') {
      return c - '0';
    }
    if (c >= 'a' && c <= 'f') {
      return c - 'a' + 10;
    }
    if (c >= 'A' && c <= 'F') {
      return c - 'A' + 10;
    }
    return -1;
  }
}
