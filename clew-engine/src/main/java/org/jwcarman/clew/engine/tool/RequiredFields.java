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
import com.github.victools.jsonschema.generator.MethodScope;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.AnnotatedType;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.jwcarman.clew.engine.handler.Nullability;
import org.jwcarman.clew.engine.handler.internal.BindingIntrospection;
import org.jwcarman.clew.engine.internal.SchemaAnnotations;
import tools.jackson.databind.BeanDescription;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.cfg.MapperConfig;
import tools.jackson.databind.introspect.Annotated;
import tools.jackson.databind.introspect.AnnotatedField;
import tools.jackson.databind.introspect.AnnotatedMethod;
import tools.jackson.databind.introspect.AnnotatedParameter;
import tools.jackson.databind.introspect.BeanPropertyDefinition;

/**
 * Decides whether a field is {@code required} in a tool schema, and whether it may be null, reading
 * the binding mapper's own introspection so that mixins and annotation bundles count as they do in
 * binding.
 *
 * <p>A field is optional when its type is an {@code Optional}, {@code OptionalInt}, {@code
 * OptionalLong} or {@code OptionalDouble}; when any of its members (field, getter, setter or
 * creator parameter) carries a {@code @Nullable} that {@link Nullability} knows, as a declaration
 * or type-use annotation. Nothing else decides it: a Swagger {@code @Schema(requiredMode)}, {@code
 * nullable} or {@code required} on the field or its getter, and a {@code @JsonProperty(isRequired)}
 * or {@code @JsonProperty(required = true)} on any of its members, mixins included, are refused. A
 * mixin counts only for declaration annotations: Jackson does not merge a mixin's type-use
 * annotations, so a type-use {@code @Nullable} on a mixin member is not seen.
 *
 * <p>An {@code Optional} (of any kind) or {@code @Nullable} field that is not a primitive is also
 * nullable: the mapper may read or write it as {@code null}, so its schema admits {@code null}.
 *
 * <p>For a result, a field is also optional unless the mapper always writes it: the effective
 * {@code @JsonInclude} (mapper default, then the class's {@code @JsonInclude} overridden by the
 * class's config override, then the property type's config override, then the property) is {@code
 * ALWAYS}, or the field is a primitive under {@code NON_NULL}, {@code NON_ABSENT} or {@code
 * NON_EMPTY}. Otherwise a null field would be omitted while its name is listed as required.
 */
final class RequiredFields {

  private final ObjectMapper binding;
  private final boolean writing;

  /** Each class's introspection, done once per class. */
  private final Map<Class<?>, Introspected> introspected = new ConcurrentHashMap<>();

  /**
   * @param writing whether the schema describes what the mapper writes (a result) rather than reads
   */
  RequiredFields(ObjectMapper binding, boolean writing) {
    this.binding = binding;
    this.writing = writing;
  }

  boolean isRequired(FieldScope field) {
    refuseOptionalityAnnotation(field);
    Class<?> type = ToolSchemaGenerator.describedType(field);
    Introspected bean = introspected(type);
    List<Annotated> members = bean.members(field.getDeclaredName());
    refuseJsonOptionality(field, members);
    if (isOptionalType(field)) {
      return false;
    }
    if (nullable(field.getRawMember(), members)) {
      if (field.getType().getErasedType().isPrimitive()) {
        throw new Refused(
            ("%s is a primitive but carries @Nullable; a primitive can never be null, so remove"
                    + " the annotation or use the boxed type")
                .formatted(what(field)));
      }
      return false;
    }
    // A result follows what the mapper writes.
    return !writing || alwaysWritten(field, bean);
  }

  /**
   * Whether the field's schema admits {@code null}: an {@code Optional} of any kind, or a
   * non-primitive {@code @Nullable}.
   */
  boolean isNullable(FieldScope field) {
    refuseOptionalityAnnotation(field);
    Introspected bean = introspected(ToolSchemaGenerator.describedType(field));
    List<Annotated> members = bean.members(field.getDeclaredName());
    refuseJsonOptionality(field, members);
    if (isOptionalType(field)) {
      return true;
    }
    if (field.getType().getErasedType().isPrimitive()) {
      return false;
    }
    return nullable(field.getRawMember(), members);
  }

  /**
   * Whether an argument of {@code type} may leave out what {@code field} holds, or send it as null:
   * the rule by which {@link #isRequired} leaves a field the mapper reads out of {@code required}.
   */
  boolean isOptional(Class<?> type, Field field) {
    return Nullability.isOptional(field.getType())
        || nullable(field, introspected(type).members(field.getName()));
  }

  /**
   * A field clew refuses to describe: a primitive that carries a {@code @Nullable}, which can never
   * be null, or one whose {@code @Schema} tries to decide whether it is optional.
   */
  static final class Refused extends RuntimeException {

    private static final long serialVersionUID = 1L;

    Refused(String message) {
      super(message);
    }
  }

  /**
   * Refuses a {@code @Schema(requiredMode)}, {@code nullable} or {@code required} on the field or
   * its getter: the Java type alone decides what is optional.
   */
  private static void refuseOptionalityAnnotation(FieldScope field) {
    Optional<String> attribute = SchemaAnnotations.optionality(field.getRawMember());
    if (attribute.isEmpty()) {
      MethodScope getter = field.findGetter();
      if (getter != null) {
        attribute = SchemaAnnotations.optionality(getter.getRawMember());
      }
    }
    attribute.ifPresent(found -> {
      throw new Refused(SchemaAnnotations.refusal(what(field), found));
    });
  }

  /**
   * Refuses a {@code @JsonProperty(isRequired)} or {@code @JsonProperty(required = true)} on any of
   * the field's members as the mapper sees them, mixins included: the Java type alone decides what
   * is optional.
   */
  private static void refuseJsonOptionality(FieldScope field, List<Annotated> members) {
    for (Annotated member : members) {
      JsonProperty json = member.getAnnotation(JsonProperty.class);
      if (json != null && json.isRequired() != OptBoolean.DEFAULT) {
        throw new Refused(
            SchemaAnnotations.refusal(
                what(field), "@JsonProperty(isRequired = " + json.isRequired() + ")"));
      }
      if (json != null && json.required()) {
        throw new Refused(SchemaAnnotations.refusal(what(field), "@JsonProperty(required = true)"));
      }
    }
  }

  /** Names the field in an error, as {@code component 'x' of com.example.Thing}. */
  private static String what(FieldScope field) {
    Class<?> owner = field.getDeclaringType().getErasedType();
    return "%s '%s' of %s"
        .formatted(
            owner.isRecord() ? "component" : "field", field.getDeclaredName(), owner.getName());
  }

  private static boolean isOptionalType(FieldScope field) {
    return Nullability.isOptional(field.getType().getErasedType());
  }

  private Introspected introspected(Class<?> type) {
    return introspected.computeIfAbsent(type, this::introspect);
  }

  private Introspected introspect(Class<?> type) {
    BeanDescription description =
        writing
            ? BindingIntrospection.forSerialization(binding, type)
            : BindingIntrospection.forDeserialization(binding, type);
    Map<String, List<BeanPropertyDefinition>> byName = new HashMap<>();
    for (BeanPropertyDefinition property : description.findProperties()) {
      byName.computeIfAbsent(property.getInternalName(), n -> new ArrayList<>()).add(property);
    }
    Map<String, AnnotatedField> fields = new HashMap<>();
    for (AnnotatedField candidate : description.getClassInfo().fields()) {
      fields.put(candidate.getName(), candidate);
    }
    return new Introspected(description, byName, fields);
  }

  /** Whether any member, or the raw field's type-use annotations, carries a {@code @Nullable}. */
  private static boolean nullable(Field field, List<Annotated> members) {
    return Nullability.isNullable(field.getAnnotatedType())
        || members.stream().anyMatch(RequiredFields::nullable);
  }

  private static boolean nullable(Annotated member) {
    return member.annotations().anyMatch(Nullability::isNullable)
        || Nullability.isNullable(typeUse(member));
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

  /** Whether the mapper writes the field even when it is null (or, for a primitive, always). */
  private boolean alwaysWritten(FieldScope field, Introspected bean) {
    MapperConfig<?> config = binding.serializationConfig();
    Class<?> type = bean.description().getBeanClass();
    Class<?> propertyType = field.getType().getErasedType();
    // In Jackson's PropertyBuilder order: the bean class's config override beats its
    // @JsonInclude, and both beat the mapper default.
    JsonInclude.Value perType =
        JsonInclude.Value.merge(
            bean.description().findPropertyInclusion(JsonInclude.Value.empty()),
            config.getDefaultPropertyInclusion(type, JsonInclude.Value.empty()));
    JsonInclude.Value inclusion =
        JsonInclude.Value.merge(config.getDefaultPropertyInclusion(), perType);
    // Then the property type's config override: both the base and the property type are the
    // property's, as PropertyBuilder passes them.
    inclusion = config.getDefaultInclusion(propertyType, propertyType, inclusion);
    for (BeanPropertyDefinition definition : bean.definitions(field.getDeclaredName())) {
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

  /**
   * A class as the binding mapper introspects it: its properties by internal (field) name and its
   * fields, mixins merged in.
   */
  private record Introspected(
      BeanDescription description,
      Map<String, List<BeanPropertyDefinition>> properties,
      Map<String, AnnotatedField> fields) {

    List<BeanPropertyDefinition> definitions(String fieldName) {
      return properties.getOrDefault(fieldName, List.of());
    }

    /**
     * The field's members as the mapper sees them: each property's field, getter, setter and
     * creator parameters, then the class's own field. Jackson leaves a field out of the properties
     * when an accessor stands in for it, but its annotations, mixins included, still count.
     */
    List<Annotated> members(String fieldName) {
      List<Annotated> members = new ArrayList<>();
      for (BeanPropertyDefinition definition : definitions(fieldName)) {
        members.add(definition.getField());
        members.add(definition.getGetter());
        members.add(definition.getSetter());
        definition.getConstructorParameters().forEachRemaining(members::add);
      }
      members.add(fields.get(fieldName));
      members.removeIf(Objects::isNull);
      return members;
    }
  }
}
