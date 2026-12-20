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

package org.jwcarman.clew.autoconfigure.prompt;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jwcarman.clew.api.ClewPromptTemplate;
import org.jwcarman.clew.api.ClewPromptTemplates;
import org.jwcarman.clew.engine.internal.NativeImage;
import org.springframework.core.io.ClassPathResource;
import org.springframework.util.PlaceholderResolutionException;
import org.springframework.util.PropertyPlaceholderHelper;

/**
 * The default {@link ClewPromptTemplates}: Spring's placeholder syntax, rendered by one {@link
 * PropertyPlaceholderHelper} with prefix <code>${</code>, suffix <code>}</code>, separator {@code
 * :}, escape {@code \} and unresolvable placeholders failing.
 *
 * <ul>
 *   <li>A template sees only the values passed to {@code render}: the resolver looks only in that
 *       map, so neither the {@code Environment} nor system properties nor environment variables are
 *       ever consulted.
 *   <li>The syntax is {@code ${name}}, {@code ${name:default}} (the default may be a placeholder)
 *       and {@code \${name}} for a literal. A missing value without a default fails with {@code
 *       Prompt template value 'name' is missing}. An unclosed placeholder is literal.
 *   <li>A value renders as {@link String#valueOf(Object)}, unformatted and unescaped.
 * </ul>
 *
 * <p><strong>Values are never expanded.</strong> The helper re-parses whatever the resolver
 * returns, so returning a value itself would expand any {@code ${...}} in it and drop the backslash
 * of any {@code \${...}}. Instead, the resolver returns a marker, {@code M<index>M}, where {@code
 * M} is a private-use character that the template text does not contain, and records the value at
 * that index. A marker holds no <code>${</code>, so the helper passes it through untouched. One
 * linear scan of the helper's output then swaps each marker for its value. Values never pass
 * through the helper's parser, and since every other character of the output comes from the
 * template, which holds no {@code M}, a marker cannot be forged or confused with text. A key built
 * from a value, as in {@code ${${key}}}, holds a marker; it counts as missing, so a value never
 * chooses what is looked up, and its error names no key, so client text is never echoed.
 *
 * <p>A missing value is reported without Spring's exception as the cause: that exception's message
 * holds the marked text, private-use markers included, and the key it names is already in the
 * message, unmarked (or, for a key built from a value, not named at all).
 *
 * <p>{@link #load} reads through the class loader it is given, which is the application's (Boot's
 * {@code ResourceLoader}'s), and decodes strictly: a resource that is not valid UTF-8 fails rather
 * than rendering replacement characters.
 */
public final class PlaceholderPromptTemplates implements ClewPromptTemplates {

  private static final char FIRST_PRIVATE_USE = '\uE000';
  private static final char LAST_PRIVATE_USE = '\uF8FF';

  private final PropertyPlaceholderHelper helper =
      new PropertyPlaceholderHelper("${", "}", ":", '\\', false);

  private final ClassLoader classLoader;

  /**
   * Creates the engine.
   *
   * @param classLoader the class loader {@link #load} reads templates through; {@code null} means
   *     Spring's default class loader
   */
  public PlaceholderPromptTemplates(ClassLoader classLoader) {
    this.classLoader = classLoader;
  }

  @Override
  public ClewPromptTemplate compile(String text) {
    Objects.requireNonNull(text, "text");
    return new PlaceholderTemplate(helper, text, markerFor(text));
  }

  @Override
  public ClewPromptTemplate load(String path) {
    Objects.requireNonNull(path, "path");
    ClassPathResource resource = new ClassPathResource(path, classLoader);
    String text;
    try {
      text =
          StandardCharsets.UTF_8
              .newDecoder()
              .onMalformedInput(CodingErrorAction.REPORT)
              .onUnmappableCharacter(CodingErrorAction.REPORT)
              .decode(ByteBuffer.wrap(resource.getContentAsByteArray()))
              .toString();
    } catch (CharacterCodingException e) {
      throw new IllegalArgumentException("Prompt template '" + path + "' is not valid UTF-8", e);
    } catch (IOException e) {
      throw new IllegalArgumentException(
          "Prompt template '" + path + "' cannot be read from the classpath" + nativeAdvice(), e);
    }
    return compile(text);
  }

  /**
   * In a native image only the resources registered at build time exist: clew registers {@code
   * prompts/**}, and any other path needs the application's own hint.
   */
  private static String nativeAdvice() {
    return NativeImage.inImage()
        ? "; a native image holds only the resources registered at build time, and clew registers"
            + " prompts/** only, so register this path with a RuntimeHintsRegistrar"
            + " (hints.resources().registerPattern) and rebuild the image"
        : "";
  }

  /** The first private-use character that {@code text} does not contain. */
  private static char markerFor(String text) {
    for (char candidate = FIRST_PRIVATE_USE; candidate <= LAST_PRIVATE_USE; candidate++) {
      if (text.indexOf(candidate) < 0) {
        return candidate;
      }
    }
    throw new IllegalArgumentException(
        "Prompt template contains every private-use character (U+E000 to U+F8FF), so none is"
            + " free to mark its values");
  }

  /** One compiled template; immutable, and each render keeps its own state. */
  private record PlaceholderTemplate(PropertyPlaceholderHelper helper, String text, char marker)
      implements ClewPromptTemplate {

    @Override
    public String render(Map<String, ?> values) {
      Objects.requireNonNull(values, "values");
      List<String> inserted = new ArrayList<>();
      try {
        String marked = helper.replacePlaceholders(text, key -> lookup(key, values, inserted));
        return unmark(marked, inserted);
      } catch (PlaceholderResolutionException e) {
        // Not chained: Spring's message holds the marked text, and the key is reported below.
        throw new IllegalArgumentException(missing(e.getPlaceholder()));
      }
    }

    /**
     * Looks {@code key} up in {@code values}. A key built from a value holds a marker, and counts
     * as missing: values never choose what is looked up.
     */
    private String lookup(String key, Map<String, ?> values, List<String> inserted) {
      if (key.indexOf(marker) >= 0) {
        return null;
      }
      return mark(values.get(key), inserted);
    }

    /** The missing-value message; a key built from a value is not named, so it is never echoed. */
    private String missing(String key) {
      if (key.indexOf(marker) >= 0) {
        return "Prompt template value named by another value is missing";
      }
      return "Prompt template value '" + key + "' is missing";
    }

    /** Records {@code value} and returns its marker, or {@code null} when it is missing. */
    private String mark(Object value, List<String> inserted) {
      if (value == null) {
        return null;
      }
      inserted.add(String.valueOf(value));
      return marker + Integer.toString(inserted.size() - 1) + marker;
    }

    /** Swaps every marker in {@code marked} for the value it stands for. */
    private String unmark(String marked, List<String> inserted) {
      int start = marked.indexOf(marker);
      if (start < 0) {
        return marked;
      }
      StringBuilder result = new StringBuilder(marked.length());
      int position = 0;
      while (start >= 0) {
        int end = marked.indexOf(marker, start + 1);
        result.append(marked, position, start);
        result.append(inserted.get(Integer.parseInt(marked, start + 1, end, 10)));
        position = end + 1;
        start = marked.indexOf(marker, position);
      }
      return result.append(marked, position, marked.length()).toString();
    }
  }
}
