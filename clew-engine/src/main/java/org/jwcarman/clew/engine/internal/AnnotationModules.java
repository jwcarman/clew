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

import com.fasterxml.classmate.ResolvedType;
import com.fasterxml.classmate.TypeResolver;
import com.github.victools.jsonschema.generator.SchemaGeneratorConfigBuilder;
import com.github.victools.jsonschema.module.swagger2.Swagger2Module;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Parameter;
import java.lang.reflect.Type;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Registers the victools modules that turn Jakarta Validation constraints and Swagger
 * {@code @Schema} annotations into schema keywords. Swagger's annotations are a dependency of clew,
 * so they are always there; the Jakarta module is registered only when its jar is on the class
 * path, so an application without it gets exactly the schema it got before.
 *
 * <p>The annotations are metadata only: no Bean Validation provider runs, and none is needed.
 *
 * <p>Jakarta: {@code @Size}, {@code @Min}, {@code @Max}, {@code @DecimalMin}, {@code @DecimalMax},
 * {@code @Positive}, {@code @Negative}, {@code @NotBlank}, {@code @NotEmpty}, {@code @Email} and
 * the rest the module knows become keywords, and {@code @Pattern} (or {@code @Email(regexp)})
 * becomes a {@code pattern} anchored as {@code ^(?:<regexp>)$(?![\s\S])}, since Jakarta matches the
 * whole value and a JSON Schema pattern is found anywhere in it (see {@link
 * AnchoredJakartaModule}). {@code NOT_NULLABLE_FIELD_IS_REQUIRED} and {@code
 * NOT_NULLABLE_METHOD_IS_REQUIRED} are left off on purpose: victools combines required checks with
 * "any", so a {@code @NotNull} would override {@code RequiredFields}, which already makes every
 * field required except an {@code Optional} or a {@code @Nullable}, and on a result also leaves out
 * what the mapper may omit. A {@code @NotNull} field is required anyway; one that was opted out
 * stays opted out.
 *
 * <p>Swagger: the module's defaults, so {@code @Schema} gives title, description, example, bounds,
 * lengths, format, {@code multipleOf}, pattern (left unanchored, as OpenAPI means it), allowable
 * values and default, {@code @ArraySchema} gives item counts, and {@link SwaggerExamples} adds
 * {@code example}. Its {@code requiredMode}, {@code nullable} and {@code required} never reach a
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

  /** Whether the Jakarta Validation jar is on the class path. */
  public static boolean hasJakarta() {
    return JAKARTA;
  }

  /** Adds the Swagger module, and the Jakarta module when its jar is on the class path. */
  public static void register(SchemaGeneratorConfigBuilder config, ObjectMapper mapper) {
    if (JAKARTA) {
      config.with(new AnchoredJakartaModule());
    }
    config.with(new Swagger2Module());
    SwaggerExamples.register(config, mapper);
  }

  /**
   * Writes into {@code schema}, the schema of a tool method parameter or of an elicited record
   * component, the keywords of the element's Swagger annotations, and of its Jakarta Validation
   * annotations when that jar is on the class path. Done once, when the schema is built; the same
   * mapping serves tool schemas and elicitation forms, so one annotation gives both the same
   * keywords. A constraint on the type argument of an {@code Optional} counts as the element's own;
   * those deeper in the type are {@link #parameterSchema}'s.
   *
   * @param element the parameter, field or accessor that carries the annotations
   * @param schema the schema to add keywords to; its {@code type}, if set, picks the length keyword
   * @param mapper the application's binding mapper, which reads example and default text
   */
  public static void applyTo(AnnotatedElement element, ObjectNode schema, ObjectMapper mapper) {
    if (JAKARTA) {
      JakartaParameterKeywords.apply(
          TypeArgumentConstraints.annotationsOf(element), element.toString(), schema);
    }
    if (element.getAnnotations().length > 0) {
      SwaggerParameterKeywords.apply(element, schema, mapper);
    }
  }

  /**
   * Describes the type of a tool method parameter, or of the value inside when that is an {@code
   * Optional} of any kind, with the keywords of the Jakarta Validation constraints inside it: on
   * the elements of a collection or array, and on the keys and values of a map, at any depth.
   * {@link #applyTo} adds the keywords of the parameter itself.
   *
   * @param parameter the parameter
   * @param type its type, with the type variables of its bean resolved
   * @param standard the generator's own schema of a type
   * @param where the parameter as an error names it
   * @throws UnsupportedAnnotationException if a constraint sits where no keyword can carry it
   */
  public static ObjectNode parameterSchema(
      Parameter parameter, Type type, Function<Type, ObjectNode> standard, String where) {
    ResolvedType resolved = new TypeResolver().resolve(type);
    if (JAKARTA && TypeArgumentConstraints.constrained(parameter.getAnnotatedType())) {
      return new TypeArgumentConstraints(standard::apply, where)
          .describe(parameter.getAnnotatedType(), resolved, true);
    }
    Optional<ResolvedType> value = OptionalValues.valueType(resolved);
    while (value.isPresent()) {
      resolved = value.get();
      value = OptionalValues.valueType(resolved);
    }
    return standard.apply(resolved);
  }

  /** The schema's single {@code type}, or null when it states none or several. */
  static String typeOf(ObjectNode schema) {
    JsonNode type = schema.get("type");
    return type != null && type.isString() ? type.asString() : null;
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
