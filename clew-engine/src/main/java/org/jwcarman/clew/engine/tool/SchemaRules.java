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

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.OptBoolean;
import com.github.victools.jsonschema.generator.FieldScope;
import com.github.victools.jsonschema.generator.MemberScope;
import com.github.victools.jsonschema.generator.MethodScope;
import com.github.victools.jsonschema.generator.SchemaGeneratorConfigBuilder;
import com.github.victools.jsonschema.generator.SchemaGeneratorConfigPart;
import io.swagger.v3.oas.annotations.media.Schema;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.AnnotatedType;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Stream;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.engine.handler.AnnotationText;
import org.jwcarman.clew.engine.handler.Nullability;
import org.jwcarman.clew.engine.handler.internal.BindingIntrospection;
import org.jwcarman.clew.engine.internal.SchemaAnnotations;
import org.jwcarman.methodical.schema.AnnotationLibrary;
import tools.jackson.databind.BeanDescription;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.introspect.Annotated;
import tools.jackson.databind.introspect.AnnotatedMethod;
import tools.jackson.databind.introspect.AnnotatedParameter;
import tools.jackson.databind.introspect.BeanPropertyDefinition;
import tools.jackson.databind.node.ObjectNode;

/**
 * clew's own rules for the properties of the types a schema describes, on top of what methodical
 * writes:
 *
 * <ul>
 *   <li>the placeholders in a {@code @Schema} title or description are resolved;
 *   <li>the Java type alone decides what is optional, so a {@code @Schema(requiredMode)}, {@code
 *       nullable} or {@code required}, and a {@code @JsonProperty(isRequired)} or
 *       {@code @JsonProperty(required = true)}, mixins included, are refused;
 *   <li>a primitive is never null, so a {@code @Nullable} on one is refused;
 *   <li>a property a model fills in has a description.
 * </ul>
 *
 * @param binding the binding mapper, whose introspection of a type is the one that counts
 * @param text resolves the placeholders
 * @param written whether the schemas are of what the mapper writes (results) rather than reads
 * @param described whether each property must have a description
 */
record SchemaRules(
    ObjectMapper binding,
    AnnotationText text,
    boolean written,
    boolean described,
    Map<Class<?>, BeanDescription> introspected)
    implements AnnotationLibrary {

  private static final String TITLE = "title";
  private static final String DESCRIPTION = "description";

  SchemaRules(ObjectMapper binding, AnnotationText text, boolean written, boolean described) {
    this(binding, text, written, described, new ConcurrentHashMap<>());
  }

  /** A property clew refuses to describe, for the reason its message gives. */
  static final class Refused extends RuntimeException {

    private static final long serialVersionUID = 1L;

    Refused(String message) {
      super(message);
    }
  }

  /** Registered before the Swagger library, so clew's texts win: the first one given is used. */
  @Override
  public void register(SchemaGeneratorConfigBuilder config) {
    SchemaGeneratorConfigPart<FieldScope> fields = config.forFields();
    fields.withTitleResolver(field -> resolved(field, TITLE, Schema::title));
    fields.withDescriptionResolver(field -> resolved(field, DESCRIPTION, Schema::description));
    fields.withInstanceAttributeOverride((schema, field, _) -> check(field, schema));
    SchemaGeneratorConfigPart<MethodScope> getters = config.forMethods();
    getters.withTitleResolver(getter -> resolved(getter, TITLE, Schema::title));
    getters.withDescriptionResolver(getter -> resolved(getter, DESCRIPTION, Schema::description));
    getters.withInstanceAttributeOverride((schema, getter, _) -> check(getter, schema));
  }

  /**
   * Holds a property without a field to the same rules. The generator has no member for one, so
   * {@link #register} does not reach it; it comes here by the parameter the mapper reads it to, a
   * builder's included, and by its getter. It writes nothing.
   */
  @Override
  public void apply(AnnotatedElement element, ObjectNode schema, ObjectMapper mapper) {
    Executable declaring = declaring(element);
    if (declaring != null) {
      Class<?> owner = declaring.getDeclaringClass();
      Stream.of(introspect(owner), BindingIntrospection.forBuilder(binding, owner))
          .flatMap(bean -> bean.findProperties().stream())
          .filter(property -> carriers(property).contains(element))
          .findFirst()
          .ifPresent(property -> check(owner, property));
    }
  }

  /**
   * Resolves the placeholders in the title and description of a property without a field, once the
   * Swagger library has written them. For any other element the schema doesn't have the text as it
   * was written, and nothing changes.
   */
  @Override
  public void complete(AnnotatedElement element, ObjectNode schema) {
    Executable declaring = declaring(element);
    Schema annotation = declaring == null ? null : SchemaAnnotations.schemaOf(element);
    if (annotation != null) {
      resolve(declaring, schema, TITLE, annotation.title());
      resolve(declaring, schema, DESCRIPTION, annotation.description());
    }
  }

  private void resolve(Executable declaring, ObjectNode schema, String keyword, String raw) {
    if (!raw.isEmpty() && raw.equals(schema.path(keyword).asString(""))) {
      schema.put(
          keyword,
          AnnotationText.resolve(
              text,
              declaring.getDeclaringClass().getName(),
              "@Schema %s on '%s'".formatted(keyword, declaring.getName()),
              raw));
    }
  }

  /**
   * The getter itself, or the setter or creator that has the parameter; null for anything else, a
   * tool's own parameter included, whose rules are checked when the tool is registered.
   */
  private static Executable declaring(AnnotatedElement element) {
    Executable declaring =
        switch (element) {
          case Parameter parameter -> parameter.getDeclaringExecutable();
          case Method getter -> getter;
          default -> null;
        };
    return declaring == null || declaring.isAnnotationPresent(ClewTool.class) ? null : declaring;
  }

  /**
   * Where the {@code @Schema} of a property without a field may be: the parameter the mapper reads
   * it to, its creator's or else its setter's, then its getter.
   */
  private static List<AnnotatedElement> carriers(BeanPropertyDefinition property) {
    List<AnnotatedElement> carriers = new ArrayList<>();
    property
        .getConstructorParameters()
        .forEachRemaining(parameter -> {
          if (parameter.getOwner().getAnnotated() instanceof Executable creator) {
            carriers.add(creator.getParameters()[parameter.getIndex()]);
          }
        });
    if (carriers.isEmpty() && property.getSetter() != null) {
      carriers.add(property.getSetter().getAnnotated().getParameters()[0]);
    }
    if (property.getGetter() != null) {
      carriers.add(property.getGetter().getAnnotated());
    }
    return carriers;
  }

  private void check(Class<?> owner, BeanPropertyDefinition property) {
    String name = property.getInternalName();
    String what = "property '%s' of %s".formatted(name, owner.getName());
    List<AnnotatedElement> carriers = carriers(property);
    List<Annotated> members = members(property);
    refuseOptionality(what, carriers.stream(), members);
    if (property.getRawPrimaryType().isPrimitive()) {
      refuseNullable(what, members);
    }
    if (described
        && carriers.stream().map(SchemaAnnotations::description).allMatch(String::isBlank)) {
      throw new Refused(
          "add @Schema(description = \"…\") to the parameter that sets %s of class %s"
              .formatted(name, owner.getSimpleName()));
    }
  }

  /**
   * A property's {@code @Schema} title or description with its placeholders resolved, or null when
   * it has none. A container's items are left to the Swagger module, which reads them from
   * {@code @ArraySchema(schema)}.
   */
  private String resolved(
      MemberScope<?, ?> property, String keyword, Function<Schema, String> attribute) {
    if (property.isFakeContainerItemScope()) {
      return null;
    }
    String raw =
        carriers(property)
            .map(SchemaAnnotations::schemaOf)
            .filter(Objects::nonNull)
            .findFirst()
            .map(attribute)
            .orElse("");
    if (raw.isEmpty()) {
      return null;
    }
    Class<?> owner = property.getDeclaringType().getErasedType();
    return AnnotationText.resolve(
        text,
        owner.getName(),
        "@Schema %s of %s '%s'".formatted(keyword, kind(property), name(property)),
        raw);
  }

  /** Where a property's {@code @Schema} may be: its field, then its getter. */
  private static Stream<AnnotatedElement> carriers(MemberScope<?, ?> property) {
    MethodScope getter = property instanceof FieldScope field ? field.findGetter() : null;
    return Stream.concat(
        Stream.of((AnnotatedElement) property.getRawMember()),
        Stream.ofNullable(getter).map(MethodScope::getRawMember));
  }

  private void check(MemberScope<?, ?> property, ObjectNode schema) {
    if (property.isFakeContainerItemScope()) {
      return;
    }
    List<Annotated> members = members(property);
    refuseOptionality(what(property), carriers(property), members);
    if (property.getType().getErasedType().isPrimitive()) {
      refuseNullable(what(property), members);
    }
    if (described) {
      requireDescription(property, schema);
    }
  }

  private static void refuseOptionality(
      String what, Stream<AnnotatedElement> carriers, List<Annotated> members) {
    Stream.concat(
            carriers.map(SchemaAnnotations::optionality),
            members.stream().map(SchemaRules::optionality))
        .flatMap(Optional::stream)
        .findFirst()
        .ifPresent(attribute -> {
          throw new Refused(SchemaAnnotations.refusal(what, attribute));
        });
  }

  private static void refuseNullable(String what, List<Annotated> members) {
    if (members.stream().anyMatch(SchemaRules::nullable)) {
      throw new Refused(
          ("%s is a primitive but carries @Nullable; a primitive can never be null, so remove"
                  + " the annotation or use the boxed type")
              .formatted(what));
    }
  }

  /** The {@code @JsonProperty} attribute that tries to decide whether the property is optional. */
  private static Optional<String> optionality(Annotated member) {
    JsonProperty json = member.getAnnotation(JsonProperty.class);
    if (json == null) {
      return Optional.empty();
    }
    if (json.isRequired() != OptBoolean.DEFAULT) {
      return Optional.of("@JsonProperty(isRequired = " + json.isRequired() + ")");
    }
    return json.required() ? Optional.of("@JsonProperty(required = true)") : Optional.empty();
  }

  /**
   * Refuses a property without a description: the model fills it in, and reads nothing but its name
   * and its description to know what to send. A container's items share the property's.
   */
  private static void requireDescription(MemberScope<?, ?> property, ObjectNode schema) {
    JsonNode description = schema.get(DESCRIPTION);
    if (description == null || description.asString().isBlank()) {
      Class<?> owner = property.getDeclaringType().getErasedType();
      throw new Refused(
          "add @Schema(description = \"…\") to %s %s of %s %s"
              .formatted(
                  kind(property),
                  name(property),
                  owner.isRecord() ? "record" : "class",
                  owner.getSimpleName()));
    }
  }

  /**
   * The property's members as the mapper sees them, mixins merged in: each property's field,
   * getter, setter and creator parameters, then the class's own field. Jackson leaves a field out
   * of the properties when an accessor stands in for it, but its annotations still count.
   */
  private List<Annotated> members(MemberScope<?, ?> property) {
    // For an inherited member that is the subclass, so the subclass's own mixins apply.
    Class<?> type =
        property.getDeclaringTypeMembers().mainTypeAndOverrides().get(0).getErasedType();
    BeanDescription bean = introspect(type);
    Member member = property.getRawMember();
    List<Annotated> members = new ArrayList<>();
    for (BeanPropertyDefinition definition : bean.findProperties()) {
      AnnotatedMethod getter = definition.getGetter();
      if (member instanceof Field
          ? definition.getInternalName().equals(member.getName())
          : getter != null && getter.getAnnotated().equals(member)) {
        members.addAll(members(definition));
      }
    }
    if (member instanceof Field) {
      for (Annotated field : bean.getClassInfo().fields()) {
        if (field.getName().equals(member.getName())) {
          members.add(field);
        }
      }
    }
    return members;
  }

  /** The members the mapper reads or writes a property by, mixins merged in. */
  private static List<Annotated> members(BeanPropertyDefinition definition) {
    List<Annotated> members = new ArrayList<>();
    members.add(definition.getField());
    members.add(definition.getGetter());
    members.add(definition.getSetter());
    definition.getConstructorParameters().forEachRemaining(members::add);
    members.removeIf(Objects::isNull);
    return members;
  }

  private BeanDescription introspect(Class<?> type) {
    return introspected.computeIfAbsent(
        type,
        t ->
            written
                ? BindingIntrospection.forSerialization(binding, t)
                : BindingIntrospection.forDeserialization(binding, t));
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

  /** Names the property in an error, as {@code component 'x' of com.example.Thing}. */
  private static String what(MemberScope<?, ?> property) {
    return "%s '%s' of %s"
        .formatted(
            kind(property), name(property), property.getDeclaringType().getErasedType().getName());
  }

  private static String kind(MemberScope<?, ?> property) {
    if (property instanceof MethodScope) {
      return "getter";
    }
    return property.getDeclaringType().getErasedType().isRecord() ? "component" : "field";
  }

  private static String name(MemberScope<?, ?> property) {
    return property.getRawMember().getName();
  }
}
