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

import java.util.Optional;
import java.util.Set;
import org.jwcarman.specular.TypeRef;

/**
 * The parameter types of string-sourced handlers (prompts, resource templates and completions),
 * whose arguments arrive as strings: {@code String}, the primitives and their wrappers, enums, and
 * an {@code Optional} of one of those.
 */
public final class ScalarTypes {

  private static final Set<Class<?>> WRAPPERS =
      Set.of(
          Boolean.class,
          Byte.class,
          Short.class,
          Integer.class,
          Long.class,
          Float.class,
          Double.class,
          Character.class);

  private ScalarTypes() {}

  /** Returns whether a value of {@code type} can be read from a string argument. */
  public static boolean isStringSourced(TypeRef<?> type) {
    if (type.erasure() == Optional.class) {
      return type.typeArgument(Optional.class, 0).filter(ScalarTypes::isScalar).isPresent();
    }
    return isScalar(type);
  }

  /**
   * The one parameter check of a string-sourced handler: every parameter but the context must be
   * string-sourced.
   *
   * @param label starts the startup error, such as {@code "Prompt method"}
   * @throws IllegalStateException naming the method and the first parameter that is not
   */
  public static void requireStringSourced(HandlerMethod handler, String label) {
    for (HandlerParameter parameter : handler.parameters()) {
      if (!parameter.isContext() && !isStringSourced(parameter.type())) {
        throw new IllegalStateException(
            ("%s: parameter '%s' has type %s, which cannot be read from a string argument; use"
                    + " String, a primitive or its wrapper, an enum, or an Optional of one")
                .formatted(
                    HandlerMethod.describe(label, handler.method(), handler.beanClass()),
                    parameter.name(),
                    parameter.type().type().getTypeName()));
      }
    }
  }

  private static boolean isScalar(TypeRef<?> type) {
    Class<?> erasure = type.erasure();
    return erasure == String.class
        || erasure.isPrimitive()
        || WRAPPERS.contains(erasure)
        || erasure.isEnum();
  }
}
