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

import io.swagger.v3.oas.annotations.media.Schema;
import java.lang.reflect.AnnotatedElement;
import java.math.BigDecimal;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Writes the keywords of a {@code @Schema} on a tool method parameter into the parameter's schema,
 * as the victools Swagger module and {@link SwaggerExamples} do for a record component or getter:
 * title, description, examples, minimum, maximum, pattern, allowable values and default. Loaded
 * only when the Swagger annotations jar is on the class path.
 */
final class SwaggerParameterKeywords {

  private SwaggerParameterKeywords() {}

  static void apply(AnnotatedElement parameter, ObjectNode schema, ObjectMapper mapper) {
    Schema annotation = parameter.getAnnotation(Schema.class);
    if (annotation == null) {
      return;
    }
    String type = AnnotationModules.typeOf(schema);
    boolean scalar = "integer".equals(type) || "number".equals(type) || "boolean".equals(type);
    putText(schema, "title", annotation.title());
    putText(schema, "description", annotation.description());
    if (!annotation.example().isEmpty()) {
      schema.putArray("examples").add(SwaggerExamples.typed(scalar, annotation.example(), mapper));
    }
    putNumber(schema, "minimum", annotation.minimum());
    putNumber(schema, "maximum", annotation.maximum());
    putText(schema, "pattern", annotation.pattern());
    if (annotation.allowableValues().length > 0) {
      var values = schema.putArray("enum");
      for (String value : annotation.allowableValues()) {
        values.add(SwaggerExamples.typed(scalar, value, mapper));
      }
    }
    putText(schema, "default", annotation.defaultValue(), scalar, mapper);
  }

  private static void putText(ObjectNode schema, String keyword, String value) {
    if (!value.isEmpty()) {
      schema.put(keyword, value);
    }
  }

  private static void putText(
      ObjectNode schema, String keyword, String value, boolean scalar, ObjectMapper mapper) {
    if (!value.isEmpty()) {
      schema.set(keyword, SwaggerExamples.typed(scalar, value, mapper));
    }
  }

  private static void putNumber(ObjectNode schema, String keyword, String value) {
    if (value.isEmpty()) {
      return;
    }
    try {
      schema.put(keyword, new BigDecimal(value));
    } catch (NumberFormatException _) {
      // Not a number, so it is no bound.
    }
  }
}
