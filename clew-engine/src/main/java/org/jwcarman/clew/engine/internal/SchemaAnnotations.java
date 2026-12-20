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

import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.InvocationTargetException;
import java.util.Optional;

/**
 * Reads Swagger's {@code @Schema}, the one annotation that gives a value its title, description and
 * default, and refuses the attributes that would make a value optional or required: the Java type
 * alone decides that.
 */
public final class SchemaAnnotations {

  /** The fix every refused attribute names. */
  public static final String FIX = "declare it Optional or @Nullable instead";

  private SchemaAnnotations() {}

  /** The element's {@code @Schema}, else its {@code @ArraySchema(arraySchema)}, as victools. */
  public static Schema schemaOf(AnnotatedElement element) {
    Schema annotation = element.getAnnotation(Schema.class);
    if (annotation != null) {
      return annotation;
    }
    ArraySchema array = element.getAnnotation(ArraySchema.class);
    return array == null ? null : array.arraySchema();
  }

  /** The element's {@code @Schema} description, or empty when it has none. */
  public static String description(AnnotatedElement element) {
    Schema annotation = schemaOf(element);
    return annotation == null ? "" : annotation.description();
  }

  /**
   * The {@code @Schema} attribute on the element that tries to decide whether the value is optional
   * ({@code requiredMode} other than {@code AUTO}, {@code nullable = true} or the deprecated {@code
   * required = true}), written as the user wrote it, or empty when there is none.
   */
  public static Optional<String> optionality(AnnotatedElement element) {
    Schema annotation = schemaOf(element);
    if (annotation == null) {
      return Optional.empty();
    }
    if (annotation.requiredMode() != Schema.RequiredMode.AUTO) {
      return Optional.of("@Schema(requiredMode = " + annotation.requiredMode() + ")");
    }
    if (annotation.nullable()) {
      return Optional.of("@Schema(nullable = true)");
    }
    if (deprecatedRequired(annotation)) {
      return Optional.of("@Schema(required = true)");
    }
    return Optional.empty();
  }

  /**
   * The startup error for {@code what} (such as {@code "parameter 'city'"}) carrying {@code
   * attribute}, which names the fix.
   */
  public static String refusal(String what, String attribute) {
    return "%s carries %s, but clew reads only the Java type to decide what is optional; remove it,"
            .formatted(what, attribute)
        + " and to make the value optional, "
        + FIX;
  }

  /**
   * Swagger's deprecated {@code required} attribute. It is read by name because it is deprecated,
   * yet victools still reads it on a record component, so clew must see it to refuse it; clew's
   * native hints register {@code Schema}'s methods for this call. It fails closed: an attribute
   * clew cannot read is one it cannot refuse, so startup stops.
   *
   * @throws IllegalStateException if the attribute cannot be read
   */
  private static boolean deprecatedRequired(Schema annotation) {
    try {
      return Boolean.TRUE.equals(Schema.class.getMethod("required").invoke(annotation));
    } catch (NoSuchMethodException | IllegalAccessException | InvocationTargetException e) {
      throw new IllegalStateException(
          "clew could not read @Schema(required), so it cannot check that the attribute is unset;"
              + " startup stops rather than let it decide what is optional",
          e);
    }
  }
}
