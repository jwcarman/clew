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
package org.jwcarman.clew.engine.tool;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.OptBoolean;
import com.github.victools.jsonschema.generator.FieldScope;
import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.AnnotatedType;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.jwcarman.clew.engine.handler.internal.BindingIntrospection;
import tools.jackson.databind.BeanDescription;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.cfg.MapperConfig;
import tools.jackson.databind.introspect.Annotated;
import tools.jackson.databind.introspect.AnnotatedField;
import tools.jackson.databind.introspect.AnnotatedMethod;
import tools.jackson.databind.introspect.AnnotatedParameter;
import tools.jackson.databind.introspect.BeanPropertyDefinition;

/**
 * Decides whether a field is {@code required} in a tool schema, reading the binding mapper's own
 * introspection so that mixins and annotation bundles count as they do in binding.
 *
 * <p>A field is optional when its type is an {@code Optional}, {@code OptionalInt}, {@code
 * OptionalLong} or {@code OptionalDouble}; when any of its members (field, getter, setter or
 * creator parameter) carries a {@code @Nullable}, as a declaration or type-use annotation, matched
 * by simple name so that JSpecify, Jakarta and Spring all work; or when one carries
 * {@code @JsonProperty(isRequired = OptBoolean.FALSE)}.
 *
 * <p>For a result, a field is also optional unless the mapper always writes it: the effective
 * {@code @JsonInclude} (mapper default, class, then property) is {@code ALWAYS}, or the field is a
 * primitive under {@code NON_NULL}, {@code NON_ABSENT} or {@code NON_EMPTY}. Otherwise a null field
 * would be omitted while its name is listed as required.
 */
final class RequiredFields {

  private static final Set<Class<?>> OPTIONALS =
      Set.of(Optional.class, OptionalInt.class, OptionalLong.class, OptionalDouble.class);

  private final ObjectMapper binding;
  private final boolean writing;

  /** Each class's introspected properties by internal (field) name. */
  private final Map<Class<?>, Map<String, List<BeanPropertyDefinition>>> properties =
      new ConcurrentHashMap<>();

  /**
   * @param writing whether the schema describes what the mapper writes (a result) rather than reads
   */
  RequiredFields(ObjectMapper binding, boolean writing) {
    this.binding = binding;
    this.writing = writing;
  }

  boolean isRequired(FieldScope field) {
    if (OPTIONALS.contains(field.getType().getErasedType())) {
      return false;
    }
    Class<?> type = ToolSchemaGenerator.describedType(field);
    List<BeanPropertyDefinition> definitions =
        properties
            .computeIfAbsent(type, this::introspect)
            .getOrDefault(field.getDeclaredName(), List.of());
    if (optedOut(field, type, definitions)) {
      return false;
    }
    return !writing || alwaysWritten(field, type, definitions);
  }

  private Map<String, List<BeanPropertyDefinition>> introspect(Class<?> type) {
    BeanDescription description = introspectClass(type);
    Map<String, List<BeanPropertyDefinition>> byName = new HashMap<>();
    for (BeanPropertyDefinition property : description.findProperties()) {
      byName.computeIfAbsent(property.getInternalName(), n -> new ArrayList<>()).add(property);
    }
    return byName;
  }

  private boolean optedOut(
      FieldScope field, Class<?> type, List<BeanPropertyDefinition> definitions) {
    for (BeanPropertyDefinition definition : definitions) {
      List<Annotated> members = new ArrayList<>();
      members.add(definition.getField());
      members.add(definition.getGetter());
      members.add(definition.getSetter());
      definition.getConstructorParameters().forEachRemaining(members::add);
      for (Annotated member : members) {
        if (optsOut(member)) {
          return true;
        }
      }
    }
    // Jackson leaves a field out of the properties when an accessor stands in for it, but its
    // annotations, mixins included, still count.
    Field raw = field.getRawMember();
    return nullable(raw.getAnnotatedType()) || optsOut(classField(type, field));
  }

  /** The mapper's annotated view of the field, mixins merged in, or null when it has none. */
  private Annotated classField(Class<?> type, FieldScope field) {
    for (AnnotatedField candidate : introspectClass(type).getClassInfo().fields()) {
      if (candidate.getName().equals(field.getDeclaredName())) {
        return candidate;
      }
    }
    return null;
  }

  private BeanDescription introspectClass(Class<?> type) {
    return writing
        ? BindingIntrospection.forSerialization(binding, type)
        : BindingIntrospection.forDeserialization(binding, type);
  }

  private static boolean optsOut(Annotated member) {
    if (member == null) {
      return false;
    }
    JsonProperty json = member.getAnnotation(JsonProperty.class);
    return (json != null && json.isRequired() == OptBoolean.FALSE)
        || member.annotations().anyMatch(RequiredFields::isNullable)
        || nullable(typeUse(member));
  }

  /** The type-use annotations the mapper's annotation maps do not carry. */
  private static AnnotatedType typeUse(Annotated member) {
    AnnotatedElement element = member.getAnnotated();
    if (element instanceof Field field) {
      return field.getAnnotatedType();
    }
    if (member instanceof AnnotatedMethod method && element instanceof Method reflected) {
      return method.getParameterCount() == 1
          ? reflected.getAnnotatedParameterTypes()[0]
          : reflected.getAnnotatedReturnType();
    }
    if (member instanceof AnnotatedParameter parameter
        && parameter.getOwner().getAnnotated() instanceof Executable owner) {
      return owner.getAnnotatedParameterTypes()[parameter.getIndex()];
    }
    return null;
  }

  private static boolean nullable(Annotation[] annotations) {
    for (Annotation annotation : annotations) {
      if (isNullable(annotation)) {
        return true;
      }
    }
    return false;
  }

  private static boolean nullable(AnnotatedType type) {
    return type != null && nullable(type.getAnnotations());
  }

  private static boolean isNullable(Annotation annotation) {
    return annotation.annotationType().getSimpleName().equals("Nullable");
  }

  /** Whether the mapper writes the field even when it is null (or, for a primitive, always). */
  private boolean alwaysWritten(
      FieldScope field, Class<?> type, List<BeanPropertyDefinition> definitions) {
    MapperConfig<?> config = binding.serializationConfig();
    Class<?> propertyType = field.getType().getErasedType();
    BeanDescription description = BindingIntrospection.forSerialization(binding, type);
    JsonInclude.Value inclusion = config.getDefaultPropertyInclusion(type);
    JsonInclude.Value onClass =
        config
            .getAnnotationIntrospector()
            .findPropertyInclusion(config, description.getClassInfo());
    if (onClass != null) {
      inclusion = inclusion.withOverrides(onClass);
    }
    inclusion = config.getDefaultInclusion(type, propertyType, inclusion);
    for (BeanPropertyDefinition definition : definitions) {
      // A property the mapper cannot write (a lone setter) has no member to carry an inclusion.
      if (definition.couldSerialize()) {
        inclusion = inclusion.withOverrides(definition.findInclusion());
      }
    }
    return switch (inclusion.getValueInclusion()) {
      case ALWAYS, USE_DEFAULTS -> true;
      case NON_NULL, NON_ABSENT, NON_EMPTY -> propertyType.isPrimitive();
      default -> false;
    };
  }
}
