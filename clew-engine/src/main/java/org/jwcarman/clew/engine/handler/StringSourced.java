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
package org.jwcarman.clew.engine.handler;

/**
 * The one startup check of a string-sourced handler (a prompt, a resource template or a completer),
 * whose arguments arrive as strings and are converted by the {@link StringConverter} in use.
 */
public final class StringSourced {

  private StringSourced() {}

  /**
   * Requires that {@code converter} can produce the type of every parameter but the context, and
   * that no parameter sets {@code @ClewParam(header)}, which only tools have. Any other rule on a
   * string-sourced parameter belongs here too, so every primitive applies it.
   *
   * @param label starts the startup error, such as {@code "Prompt method"}
   * @throws IllegalStateException naming the method and the first parameter that sets a header, or
   *     else the first parameter it cannot convert, its type and the converter
   */
  public static void requireConvertible(
      HandlerMethod handler, String label, StringConverter converter) {
    for (HandlerParameter parameter : handler.parameters()) {
      if (parameter.header() != null) {
        throw new IllegalStateException(
            ("%s: parameter '%s' has @ClewParam(header = \"%s\"), which applies to tool parameters"
                    + " only; remove it")
                .formatted(
                    HandlerMethod.describe(label, handler.method(), handler.beanClass()),
                    parameter.name(),
                    parameter.header()));
      }
    }
    for (HandlerParameter parameter : handler.parameters()) {
      if (!parameter.isContext() && !converter.canConvert(parameter.type().type())) {
        throw new IllegalStateException(
            ("%s: parameter '%s' has type %s, which %s cannot convert from a string; use a type"
                    + " it converts, such as String, a primitive or its wrapper, an enum, UUID,"
                    + " URI, BigInteger, BigDecimal, a java.time type or an Optional of one, or"
                    + " supply a converter for it")
                .formatted(
                    HandlerMethod.describe(label, handler.method(), handler.beanClass()),
                    parameter.name(),
                    parameter.type().type().getTypeName(),
                    converter.getClass().getName()));
      }
    }
  }
}
