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
package org.jwcarman.clew.engine.replay;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import org.jwcarman.clew.engine.handler.AnnotationText;
import org.jwcarman.clew.engine.tool.ToolSchemaGenerator;
import tools.jackson.databind.ObjectMapper;

/**
 * The {@link ElicitationShape} of each record type {@code ctx.elicit} is called with, computed once
 * per class and cached.
 *
 * <p>Types are not visible at startup, so a type outside the flat-schema rule fails the call that
 * elicits it, every time; a failed shape is not cached.
 */
public final class ElicitationShapes {

  private final ObjectMapper binding;
  private final AnnotationText text;
  private final ToolSchemaGenerator generator;
  private final Map<Class<?>, ElicitationShape> shapes = new ConcurrentHashMap<>();

  /** Creates the cache, reading enum values and accepted content with the binding mapper. */
  public ElicitationShapes(ObjectMapper binding) {
    this(binding, AnnotationText.VERBATIM);
  }

  /**
   * Creates the cache; {@code text} resolves placeholders in {@code @ClewParam} titles and
   * descriptions, as it does for tool descriptions. A placeholder that cannot be resolved fails the
   * elicit call that first needs the shape.
   */
  public ElicitationShapes(ObjectMapper binding, AnnotationText text) {
    this.binding = Objects.requireNonNull(binding, "binding");
    this.text = Objects.requireNonNull(text, "text");
    this.generator = new ToolSchemaGenerator(binding);
  }

  /**
   * The shape of {@code type}.
   *
   * @throws IllegalArgumentException naming the type and component, if it cannot be elicited
   */
  ElicitationShape shape(Class<?> type) {
    return shapes.computeIfAbsent(type, t -> ElicitationShape.of(t, binding, text, generator));
  }
}
