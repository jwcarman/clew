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

import java.lang.reflect.Method;

/**
 * Requires the descriptions a model reads: a model picks a handler and fills in its arguments from
 * nothing but the names and descriptions it is sent, so a tool, prompt, resource or resource
 * template, and each argument the model supplies, must say what it is. A blank one fails startup
 * with the exact fix. (The components of a record a tool takes are checked as its input schema is
 * generated, so only the properties the model is sent need one.)
 *
 * <p>Exempt: a context parameter (such as a {@code ClewToolContext}), which clew supplies itself,
 * and a record that is only elicited, whose form is for a person, not a model.
 */
public final class Descriptions {

  private Descriptions() {}

  /**
   * Returns {@code description}, the handler's resolved description.
   *
   * @param annotation the handler annotation's simple name, such as {@code ClewTool}
   * @throws IllegalStateException if it is null or blank
   */
  public static String requireHandler(
      String annotation, Method method, Class<?> beanClass, String description) {
    if (description == null || description.isBlank()) {
      throw new IllegalStateException(
          "add description = \"…\" to @%s on %s".formatted(annotation, where(method, beanClass)));
    }
    return description;
  }

  /**
   * Requires every parameter but a context to have a {@code @Schema} description.
   *
   * @throws IllegalStateException naming the first parameter without one
   */
  public static void requireParameters(HandlerMethod handler) {
    for (int i = 0; i < handler.parameters().size(); i++) {
      HandlerParameter parameter = handler.parameters().get(i);
      if (!parameter.isContext()
          && (parameter.description() == null || parameter.description().isBlank())) {
        throw new IllegalStateException(
            "add @Schema(description = \"…\") to parameter %s of %s"
                .formatted(
                    handler.method().getParameters()[i].getName(),
                    where(handler.method(), handler.beanClass())));
      }
    }
  }

  /** Names a handler method as {@code TrailTools.findTrails}. */
  private static String where(Method method, Class<?> beanClass) {
    return beanClass.getSimpleName() + "." + method.getName();
  }
}
