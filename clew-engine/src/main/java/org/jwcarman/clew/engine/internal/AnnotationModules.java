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

import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.AnnotatedParameterizedType;
import java.lang.reflect.AnnotatedType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.lang.reflect.ParameterizedType;
import java.util.List;
import java.util.Optional;
import org.jwcarman.methodical.schema.JakartaValidationAnnotations;
import org.jwcarman.methodical.schema.JsonSchemas;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The annotations that add keywords to clew's schemas and forms: Swagger's {@code @Schema} and
 * {@code @ArraySchema}, which are always there, and Jakarta Validation's constraints, read only
 * when their jar is on the class path (see {@link JakartaValidationAnnotations} for the keyword
 * each becomes).
 *
 * <p>The schema is what enforces a constraint: no Bean Validation provider runs, and none is
 * needed. So a constraint that no keyword can enforce, such as {@code @Past}, is refused at
 * startup.
 *
 * <p>A {@code @Schema}'s {@code requiredMode}, {@code nullable} and {@code required} never reach a
 * schema: clew refuses them at startup (see {@link SchemaAnnotations}).
 */
public final class AnnotationModules {

  private static final String JAKARTA_MARKER = "jakarta.validation.constraints.NotNull";

  /**
   * The class names whose presence switches a module on; clew's AOT hints register each one, so a
   * native image finds them too.
   */
  public static final List<String> MARKERS = List.of(JAKARTA_MARKER);

  private static final boolean JAKARTA = present(JAKARTA_MARKER);

  private AnnotationModules() {}

  /** Adds the libraries of the annotations clew reads, Jakarta's when its jar is there. */
  public static void libraries(JsonSchemas.Builder schemas, ObjectMapper mapper) {
    if (JAKARTA) {
      schemas.annotations(new JakartaValidationAnnotations());
    }
    schemas.annotations(new SwaggerLibrary(mapper));
  }

  /** Whether the Jakarta Validation jar is on the class path. */
  public static boolean hasJakarta() {
    return JAKARTA;
  }

  /**
   * Writes into {@code schema}, the schema of an elicited record component or of an enum constant,
   * the keywords of the element's Swagger annotations, and of its Jakarta Validation constraints
   * when that jar is on the class path, as they are written into a tool's schema. A constraint on
   * the type argument of an {@code Optional} counts as the element's own. One that no keyword can
   * carry is left out: the full schema an answer must satisfy too is what enforces it, or refuses
   * it.
   *
   * @param element the field, accessor or constructor parameter that carries the annotations
   * @param schema the schema to add keywords to; its {@code type}, if set, tells which apply
   * @param mapper the application's binding mapper, which reads example and default text
   */
  public static void applyTo(AnnotatedElement element, ObjectNode schema, ObjectMapper mapper) {
    if (JAKARTA) {
      JakartaValidationAnnotations constraints = JakartaValidationAnnotations.enforcedElsewhere();
      constraints.apply(element, schema, mapper);
      optionalValue(element).ifPresent(value -> constraints.apply(value, schema, mapper));
    }
    new SwaggerLibrary(mapper).apply(element, schema, mapper);
  }

  /** The {@code T} of an element declared as an {@code Optional<T>}. */
  private static Optional<AnnotatedType> optionalValue(AnnotatedElement element) {
    AnnotatedType type =
        switch (element) {
          case Field field -> field.getAnnotatedType();
          case Method method -> method.getAnnotatedReturnType();
          case Parameter parameter -> parameter.getAnnotatedType();
          default -> null;
        };
    return type instanceof AnnotatedParameterizedType parameterized
            && parameterized.getType() instanceof ParameterizedType generic
            && generic.getRawType() == Optional.class
        ? Optional.of(parameterized.getAnnotatedActualTypeArguments()[0])
        : Optional.empty();
  }

  private static boolean present(String className) {
    try {
      Class.forName(className, false, AnnotationModules.class.getClassLoader());
      return true;
    } catch (ClassNotFoundException _) {
      return false;
    }
  }
}
