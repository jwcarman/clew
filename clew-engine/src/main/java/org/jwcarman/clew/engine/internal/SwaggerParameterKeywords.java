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

import static org.jwcarman.clew.engine.internal.SchemaKeywords.BOOLEAN;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.DEFAULT;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.DESCRIPTION;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.ENUM;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.EXAMPLES;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.EXCLUSIVE_MAXIMUM;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.EXCLUSIVE_MINIMUM;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.FORMAT;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.INTEGER;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.MAXIMUM;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.MAX_ITEMS;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.MAX_LENGTH;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.MINIMUM;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.MIN_ITEMS;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.MIN_LENGTH;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.MULTIPLE_OF;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.NUMBER;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.PATTERN;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.TITLE;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.UNIQUE_ITEMS;

import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import java.lang.reflect.AnnotatedElement;
import java.math.BigDecimal;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Writes the keywords of a {@code @Schema} (or, without one, an {@code @ArraySchema(arraySchema)})
 * and an {@code @ArraySchema} on a tool method parameter into the parameter's schema, as the
 * victools Swagger module and {@link SwaggerExamples} do for a record component or getter: title,
 * description, examples, inclusive and exclusive bounds, {@code multipleOf}, {@code minLength},
 * {@code maxLength}, {@code format}, pattern, allowable values, default, and {@code minItems},
 * {@code maxItems} and {@code uniqueItems}. A bound keyword a Jakarta constraint already wrote is
 * kept, as victools takes the Jakarta module's value first. Loaded only when the Swagger
 * annotations jar is on the class path.
 */
final class SwaggerParameterKeywords {

  private SwaggerParameterKeywords() {}

  static void apply(AnnotatedElement parameter, ObjectNode schema, ObjectMapper mapper) {
    Schema annotation = schemaOf(parameter);
    if (annotation != null) {
      applySchema(annotation, schema, mapper);
    }
    ArraySchema array = parameter.getAnnotation(ArraySchema.class);
    if (array != null) {
      if (array.minItems() != Integer.MAX_VALUE) {
        putIfAbsent(schema, MIN_ITEMS, array.minItems());
      }
      if (array.maxItems() != Integer.MIN_VALUE) {
        putIfAbsent(schema, MAX_ITEMS, array.maxItems());
      }
      if (array.uniqueItems()) {
        schema.put(UNIQUE_ITEMS, true);
      }
    }
  }

  /**
   * Whether the parameter's {@code @Schema(requiredMode = REQUIRED)} makes it required. The
   * deprecated {@code required = true}, which victools also reads on a component, is not read here.
   */
  static boolean required(AnnotatedElement parameter) {
    Schema annotation = schemaOf(parameter);
    return annotation != null && annotation.requiredMode() == Schema.RequiredMode.REQUIRED;
  }

  /** Whether the parameter's {@code @Schema} says it may be null. */
  static boolean nullable(AnnotatedElement parameter) {
    Schema annotation = schemaOf(parameter);
    return annotation != null && annotation.nullable();
  }

  /** The parameter's {@code @Schema}, else its {@code @ArraySchema(arraySchema)}, as victools. */
  private static Schema schemaOf(AnnotatedElement parameter) {
    Schema annotation = parameter.getAnnotation(Schema.class);
    if (annotation != null) {
      return annotation;
    }
    ArraySchema array = parameter.getAnnotation(ArraySchema.class);
    return array == null ? null : array.arraySchema();
  }

  private static void applySchema(Schema annotation, ObjectNode schema, ObjectMapper mapper) {
    String type = AnnotationModules.typeOf(schema);
    boolean scalar = INTEGER.equals(type) || NUMBER.equals(type) || BOOLEAN.equals(type);
    putText(schema, TITLE, annotation.title());
    putText(schema, DESCRIPTION, annotation.description());
    if (!annotation.example().isEmpty()) {
      schema.putArray(EXAMPLES).add(SwaggerExamples.typed(scalar, annotation.example(), mapper));
    }
    putNumber(
        schema, annotation.exclusiveMinimum() ? EXCLUSIVE_MINIMUM : MINIMUM, annotation.minimum());
    putNumber(
        schema, annotation.exclusiveMaximum() ? EXCLUSIVE_MAXIMUM : MAXIMUM, annotation.maximum());
    if (annotation.multipleOf() != 0) {
      putIfAbsent(schema, MULTIPLE_OF, BigDecimal.valueOf(annotation.multipleOf()));
    }
    applyStringKeywords(annotation, schema);
    if (annotation.allowableValues().length > 0) {
      ArrayNode values = schema.putArray(ENUM);
      for (String value : annotation.allowableValues()) {
        values.add(SwaggerExamples.typed(scalar, value, mapper));
      }
    }
    if (!annotation.defaultValue().isEmpty()) {
      schema.set(DEFAULT, SwaggerExamples.typed(scalar, annotation.defaultValue(), mapper));
    }
  }

  private static void applyStringKeywords(Schema annotation, ObjectNode schema) {
    if (annotation.minLength() > 0) {
      putIfAbsent(schema, MIN_LENGTH, annotation.minLength());
    }
    if (annotation.maxLength() >= 0 && annotation.maxLength() < Integer.MAX_VALUE) {
      putIfAbsent(schema, MAX_LENGTH, annotation.maxLength());
    }
    if (!annotation.format().isEmpty() && !schema.has(FORMAT)) {
      schema.put(FORMAT, annotation.format());
    }
    if (!annotation.pattern().isEmpty() && !schema.has(PATTERN)) {
      schema.put(PATTERN, annotation.pattern());
    }
  }

  private static void putText(ObjectNode schema, String keyword, String value) {
    if (!value.isEmpty()) {
      schema.put(keyword, value);
    }
  }

  private static void putIfAbsent(ObjectNode schema, String keyword, int value) {
    if (!schema.has(keyword)) {
      schema.put(keyword, value);
    }
  }

  private static void putIfAbsent(ObjectNode schema, String keyword, BigDecimal value) {
    if (!schema.has(keyword)) {
      schema.put(keyword, value);
    }
  }

  private static void putNumber(ObjectNode schema, String keyword, String value) {
    if (value.isEmpty() || schema.has(keyword)) {
      return;
    }
    try {
      schema.put(keyword, new BigDecimal(value));
    } catch (NumberFormatException _) {
      // Not a number, so it is no bound.
    }
  }
}
