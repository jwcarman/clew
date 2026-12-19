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

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Negative;
import jakarta.validation.constraints.NegativeOrZero;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.math.BigDecimal;
import tools.jackson.databind.node.ObjectNode;

/**
 * Writes the keywords of the Jakarta Validation constraints on a tool method parameter into the
 * parameter's schema, the way the victools module does for a record component or getter, so both
 * give one schema. {@code @NotNull} adds nothing: whether a parameter is required is clew's rule.
 * Loaded only when the Jakarta Validation jar is on the class path.
 */
final class JakartaParameterKeywords {

  private JakartaParameterKeywords() {}

  static void apply(AnnotatedElement parameter, ObjectNode schema) {
    String type = AnnotationModules.typeOf(schema);
    int minimumSize = 0;
    int maximumSize = Integer.MAX_VALUE;
    boolean notEmpty = false;
    for (Annotation annotation : parameter.getAnnotations()) {
      switch (annotation) {
        case NotBlank _ -> notEmpty = "string".equals(type);
        case NotEmpty _ -> notEmpty = true;
        case Size size -> {
          minimumSize = size.min();
          maximumSize = size.max();
        }
        case Min min -> schema.put("minimum", BigDecimal.valueOf(min.value()));
        case Max max -> schema.put("maximum", BigDecimal.valueOf(max.value()));
        case DecimalMin min ->
            schema.put(
                min.inclusive() ? "minimum" : "exclusiveMinimum", new BigDecimal(min.value()));
        case DecimalMax max ->
            schema.put(
                max.inclusive() ? "maximum" : "exclusiveMaximum", new BigDecimal(max.value()));
        case Positive _ -> schema.put("exclusiveMinimum", BigDecimal.ZERO);
        case PositiveOrZero _ -> schema.put("minimum", BigDecimal.ZERO);
        case Negative _ -> schema.put("exclusiveMaximum", BigDecimal.ZERO);
        case NegativeOrZero _ -> schema.put("maximum", BigDecimal.ZERO);
        case Pattern pattern -> schema.put("pattern", pattern.regexp());
        case Email _ -> schema.put("format", "email");
        default -> {
          // Not a constraint that has a keyword.
        }
      }
    }
    // As the victools module: a positive @Size minimum, else the one @NotEmpty or @NotBlank imply.
    int minimum = minimumSize > 0 ? minimumSize : notEmpty ? 1 : 0;
    if (type != null) {
      if (minimum > 0) {
        schema.put(lengthKeyword(type, "min"), minimum);
      }
      if (maximumSize != Integer.MAX_VALUE) {
        schema.put(lengthKeyword(type, "max"), maximumSize);
      }
    }
  }

  /** The length keyword of the schema's type: characters, items or properties. */
  private static String lengthKeyword(String type, String bound) {
    String unit =
        switch (type) {
          case "array" -> "Items";
          case "object" -> "Properties";
          default -> "Length";
        };
    return bound + unit;
  }
}
