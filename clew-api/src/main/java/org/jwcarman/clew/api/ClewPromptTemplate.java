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
 * A compiled prompt template, obtained from {@link ClewPromptTemplates}. It is immutable and safe
 * to render from many threads at once, so compile it once and keep it.
 *
 * <p>The syntax is Spring's placeholder syntax:
 *
 * <ul>
 *   <li>{@code ${name}} is replaced by the value of {@code name};
 *   <li>{@code ${name:default}} uses {@code default} when the value is missing, and the default may
 *       itself be a placeholder, as in {@code ${name:${fallback}}};
 *   <li>{@code \${name}} is the literal text {@code ${name}};
 *   <li>{@code ${${key}}} looks a value up by another value's text: the value of {@code key} is the
 *       name whose value is inserted. Lookups are confined to the map passed to {@link
 *       #render(Map)}, and the caller decides what that map holds.
 * </ul>
 *
 * <p>Text that is not a well-formed placeholder, such as an unclosed <code>${</code>, is literal.
 *
 * <p>A template sees only the values passed to {@link #render(Map)}: never the Spring {@code
 * Environment}, system properties, environment variables or anything else. Each value is inserted
 * literally. A value that itself contains {@code ${...}} or a backslash is never expanded or
 * unescaped. Prompt arguments come from the client, so expanding them would let a client read
 * whatever the template engine could see.
 *
 * <p>A value renders as {@link String#valueOf(Object)}: no formatting and no escaping, since a
 * prompt is plain text.
 */
public interface ClewPromptTemplate {

  /**
   * Renders this template with {@code values}.
   *
   * @param values the values of the template's placeholders, by name; a {@code null} value counts
   *     as missing
   * @return the rendered text
   * @throws IllegalArgumentException if a placeholder without a default has no value, with the
   *     message {@code Prompt template value 'name' is missing}
   */
  String render(Map<String, ?> values);
}
