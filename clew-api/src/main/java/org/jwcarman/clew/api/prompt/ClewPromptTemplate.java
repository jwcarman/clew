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

package org.jwcarman.clew.api.prompt;

import java.util.Map;

/**
 * A compiled prompt template, obtained from {@link ClewPromptTemplates}. Every engine guarantees
 * the following:
 *
 * <ul>
 *   <li>A template is immutable and safe to render from many threads at once, so compile it once
 *       and keep it.
 *   <li>A template sees only the values passed to {@link #render(Map)}: never the Spring {@code
 *       Environment}, system properties, environment variables or anything else.
 *   <li>Each value is inserted literally and is never expanded as template syntax. Prompt arguments
 *       come from the client, so expanding them would let a client read whatever the template
 *       engine could see.
 *   <li>A value the template needs that is missing makes {@link #render(Map)} throw {@link
 *       IllegalArgumentException}.
 * </ul>
 *
 * <p>The syntax, and how values are turned into text, belong to the engine: see {@link
 * ClewPromptTemplates} for the default one.
 */
public interface ClewPromptTemplate {

  /**
   * Renders this template with {@code values}.
   *
   * @param values the values of the template's placeholders, by name; a {@code null} value counts
   *     as missing
   * @return the rendered text
   * @throws IllegalArgumentException if a value the template needs is missing
   */
  String render(Map<String, ?> values);
}
