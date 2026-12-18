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

/**
 * Compiles prompt templates. Clew's auto-configuration supplies one as a bean, so inject it into a
 * {@code @ClewPrompt} handler's bean, compile or load each template once, and render it per call.
 * An application may supply its own bean of this type to use another template engine.
 *
 * <p>The default engine uses Spring's placeholder syntax ({@code ${name}}, {@code ${name:default}},
 * and {@code \${name}} for a literal), and a template sees only the values passed to {@link
 * ClewPromptTemplate#render}, each inserted literally: see {@link ClewPromptTemplate} for the full
 * rules.
 */
public interface ClewPromptTemplates {

  /**
   * Compiles {@code text} into a template.
   *
   * @param text the template text
   * @return the compiled template
   */
  ClewPromptTemplate compile(String text);

  /**
   * Loads a template from the classpath and compiles it. The path is taken from the root of the
   * classpath (a leading {@code /} is optional), and the resource is read as UTF-8.
   *
   * @param path the resource path, such as {@code prompts/review.txt}
   * @return the compiled template
   * @throws IllegalArgumentException if the resource is missing or cannot be read; the message
   *     names the path
   */
  ClewPromptTemplate load(String path);
}
