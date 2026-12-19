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
package org.jwcarman.clew.engine.internal;

import jakarta.validation.constraints.Pattern;
import java.util.EnumMap;
import java.util.Map;

/**
 * Turns a Jakarta {@code @Pattern} (or {@code @Email(regexp)}) into a JSON Schema {@code pattern}
 * with the same meaning. Jakarta matches the whole value; a JSON Schema pattern is found anywhere
 * in it, so the expression is anchored: {@code ^(?:<regexp>)$(?![\s\S])}. The trailing lookahead
 * ends the input under both the JDK, whose {@code $} also matches before a final line terminator,
 * and ECMA-262, which has no {@code \z}; so {@code "ABC\n"} fails {@code [A-Z]{3}} on the server
 * and in a client alike.
 *
 * <p>Flags become a modifier group, {@code ^(?i:<regexp>)$(?![\s\S])}, which both the JDK and
 * ECMA-262 (2025) read: {@code CASE_INSENSITIVE} is {@code i}, {@code MULTILINE} is {@code m} and
 * {@code DOTALL} is {@code s}. {@code UNICODE_CASE} is dropped, which can only make the check
 * stricter (case folding stays ASCII on the server). {@code UNIX_LINES}, {@code COMMENTS} and
 * {@code CANON_EQ} have no JSON Schema form: the schema is refused with an {@link
 * UnsupportedAnnotationException}.
 */
final class JakartaPatterns {

  private static final Map<Pattern.Flag, String> MODIFIERS = new EnumMap<>(Pattern.Flag.class);

  static {
    MODIFIERS.put(Pattern.Flag.CASE_INSENSITIVE, "i");
    MODIFIERS.put(Pattern.Flag.MULTILINE, "m");
    MODIFIERS.put(Pattern.Flag.DOTALL, "s");
    MODIFIERS.put(Pattern.Flag.UNICODE_CASE, "");
  }

  /** The end of the input, under JDK and ECMA-262 semantics alike. */
  static final String END = "$(?![\\s\\S])";

  private JakartaPatterns() {}

  /**
   * The anchored pattern of {@code regexp} under {@code flags}.
   *
   * @param where names the annotated element, for the message of a refused flag
   * @throws UnsupportedAnnotationException if a flag has no JSON Schema form
   */
  static String anchored(String regexp, Pattern.Flag[] flags, String where) {
    StringBuilder modifiers = new StringBuilder();
    for (Pattern.Flag flag : flags) {
      String modifier = MODIFIERS.get(flag);
      if (modifier == null) {
        throw new UnsupportedAnnotationException(
            "the regular expression of "
                + where
                + " uses the flag "
                + flag
                + ", which a JSON Schema pattern cannot express");
      }
      if (modifiers.indexOf(modifier) < 0) {
        modifiers.append(modifier);
      }
    }
    return "^(?" + modifiers + ":" + regexp + ")" + END;
  }
}
