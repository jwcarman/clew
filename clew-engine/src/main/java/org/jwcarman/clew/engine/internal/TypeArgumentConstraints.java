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
import com.github.victools.jsonschema.generator.FieldScope;
import com.github.victools.jsonschema.generator.MethodScope;
import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedArrayType;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.AnnotatedParameterizedType;
import java.lang.reflect.AnnotatedType;
import java.lang.reflect.AnnotatedWildcardType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.lang.reflect.ParameterizedType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Stream;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Describes a value whose type arguments carry Jakarta Validation constraints, as in {@code
 * Optional<@Positive BigDecimal>} or {@code Map<String, List<@Size(max = 4) String>>}: each keyword
 * is written where the value it constrains is described ({@code items}, {@code
 * additionalProperties}, {@code propertyNames}, or the value itself for an {@code Optional}). A
 * constraint with no such place is refused rather than dropped.
 *
 * <p>An annotation on a declaration of array type, as in {@code @Size(max = 4) String[] names}, is
 * recorded by the compiler on the element type as well; it is read as the declaration's alone.
 * Loaded only when the Jakarta Validation jar is on the class path.
 */
final class TypeArgumentConstraints {

  /** The keyword that constrains the keys of a map. */
  static final String PROPERTY_NAMES = "propertyNames";

  /** The type parameter of a raw type. */
  private static final ResolvedType RAW = new TypeResolver().resolve(Object.class);

  private final Function<ResolvedType, ObjectNode> standard;
  private final String where;

  /**
   * @param standard the generator's own schema of a type, for what carries no constraint
   * @param where the value described, as an error names it, such as {@code "parameter 'city'"}
   */
  TypeArgumentConstraints(Function<ResolvedType, ObjectNode> standard, String where) {
    this.standard = standard;
    this.where = where;
  }

  /**
   * A value's type, and the annotations its place in a declaration gives it.
   *
   * @param declared whether the type is the declaration's own, or an element of it when that is an
   *     array, so that annotations on its array elements are the declaration's
   */
  record Place(
      AnnotatedType type, ResolvedType resolved, List<Annotation> annotations, boolean declared) {

    /** The value itself, or the one inside when it is an {@code Optional} of any kind. */
    private Place unwrapped() {
      ResolvedType value = OptionalValues.valueType(resolved).orElse(null);
      if (value == null) {
        return this;
      }
      AnnotatedType inner = argument(type, 0, 1);
      List<Annotation> all = new ArrayList<>(annotations);
      all.addAll(annotationsOf(inner));
      return new Place(inner, value, all, false).unwrapped();
    }
  }

  /**
   * The places the field's value, or for a container item scope the item, has in the field's type
   * and in its getter's. The annotations are those of the type arguments that lead there: none for
   * a value that is not inside an {@code Optional} or a container.
   */
  static List<Place> places(FieldScope field) {
    List<AnnotatedType> types = new ArrayList<>();
    types.add(field.getRawMember().getAnnotatedType());
    MethodScope getter = field.findGetter();
    if (getter != null) {
      types.add(getter.getRawMember().getAnnotatedReturnType());
    }
    return types.stream()
        .map(type -> new Place(type, field.getDeclaredType(), List.of(), true).unwrapped())
        .map(place -> field.isFakeContainerItemScope() ? item(place) : place)
        .toList();
  }

  /** The element of a collection or array, or the value of a map. */
  private static Place item(Place container) {
    AnnotatedType type = container.type();
    ResolvedType resolved = container.resolved();
    if (type instanceof AnnotatedArrayType array) {
      AnnotatedType component = array.getAnnotatedGenericComponentType();
      List<Annotation> annotations = container.declared() ? List.of() : annotationsOf(component);
      return new Place(component, resolved.getArrayElementType(), annotations, container.declared())
          .unwrapped();
    }
    boolean map = resolved.isInstanceOf(Map.class);
    AnnotatedType item = map ? argument(type, 1, 2) : argument(type, 0, 1);
    ResolvedType itemType =
        map ? parameter(resolved, Map.class, 1) : parameter(resolved, Collection.class, 0);
    return new Place(item, itemType, annotationsOf(item), false).unwrapped();
  }

  /**
   * The annotations on the element, then those of the value inside when it is an {@code Optional}.
   */
  static List<Annotation> annotationsOf(AnnotatedElement element) {
    List<Annotation> all = new ArrayList<>(List.of(element.getAnnotations()));
    AnnotatedType type =
        switch (element) {
          case Parameter parameter -> parameter.getAnnotatedType();
          case Field field -> field.getAnnotatedType();
          case Method method -> method.getAnnotatedReturnType();
          default -> null;
        };
    while (type instanceof AnnotatedParameterizedType generic
        && generic.getType() instanceof ParameterizedType raw
        && raw.getRawType() == Optional.class) {
      type = generic.getAnnotatedActualTypeArguments()[0];
      all.addAll(annotationsOf(type));
    }
    return all;
  }

  /** Whether {@code type}, or anything inside it, carries a constraint that has a keyword. */
  static boolean constrained(AnnotatedType type) {
    return first(type).isPresent();
  }

  /** Whether a type argument or array element of {@code type}, at any depth, is constrained. */
  static boolean inside(AnnotatedType type) {
    return children(type).anyMatch(child -> first(child).isPresent());
  }

  /**
   * Describes a value, or the one inside when it is an {@code Optional}. Its own keywords, and
   * whether it may be {@code null}, are the caller's to add.
   *
   * @throws UnsupportedAnnotationException if a constraint inside {@code type} has no place in a
   *     schema
   */
  ObjectNode describe(AnnotatedType type, ResolvedType resolved, boolean declared) {
    requirePlaces(type, resolved, declared);
    return value(new Place(type, resolved, List.of(), declared).unwrapped());
  }

  /** Describes the value at a place that is not an {@code Optional}. */
  private ObjectNode value(Place place) {
    AnnotatedType type = place.type();
    ResolvedType resolved = place.resolved();
    if (first(type).isEmpty()) {
      return standard.apply(resolved);
    }
    if (type instanceof AnnotatedArrayType array && !resolved.getArrayElementType().isPrimitive()) {
      AnnotatedType component = array.getAnnotatedGenericComponentType();
      ResolvedType componentType = resolved.getArrayElementType();
      return arrayOf(
          place.declared()
              ? element(new Place(component, componentType, List.of(), true))
              : element(component, componentType));
    }
    if (resolved.isInstanceOf(Collection.class)) {
      return arrayOf(element(argument(type, 0, 1), parameter(resolved, Collection.class, 0)));
    }
    if (resolved.isInstanceOf(Map.class)) {
      return mapOf(type, resolved);
    }
    return standard.apply(resolved);
  }

  /** The schema of a value in a type argument or array element, with its own keywords. */
  private ObjectNode element(AnnotatedType type, ResolvedType resolved) {
    return element(new Place(type, resolved, annotationsOf(type), false));
  }

  /** As the element's own, with {@code null} admitted when it is an {@code Optional}. */
  private ObjectNode element(Place element) {
    Place place = element.unwrapped();
    ObjectNode schema = value(place);
    JakartaParameterKeywords.apply(place.annotations(), where, schema);
    return place == element ? schema : OptionalValues.orNull(schema);
  }

  private static ObjectNode arrayOf(ObjectNode items) {
    ObjectNode schema = JsonNodeFactory.instance.objectNode();
    schema.put(SchemaKeywords.TYPE, SchemaKeywords.ARRAY);
    schema.set(SchemaKeywords.ITEMS, items);
    return schema;
  }

  private ObjectNode mapOf(AnnotatedType type, ResolvedType resolved) {
    ObjectNode schema = JsonNodeFactory.instance.objectNode();
    schema.put(SchemaKeywords.TYPE, SchemaKeywords.OBJECT);
    propertyNames(type, where).ifPresent(names -> schema.set(PROPERTY_NAMES, names));
    ResolvedType valueType = parameter(resolved, Map.class, 1);
    if (valueType.getErasedType() != Object.class) {
      schema.set("additionalProperties", element(argument(type, 1, 2), valueType));
    }
    return schema;
  }

  /** What the constraints on a map's {@code String} keys say of them, or empty with none. */
  static Optional<ObjectNode> propertyNames(AnnotatedType map, String where) {
    ObjectNode names = JsonNodeFactory.instance.objectNode();
    names.put(SchemaKeywords.TYPE, SchemaKeywords.STRING);
    JakartaParameterKeywords.apply(annotationsOf(argument(map, 0, 2)), where, names);
    names.remove(SchemaKeywords.TYPE);
    return names.isEmpty() ? Optional.empty() : Optional.of(names);
  }

  /**
   * Refuses a constraint inside {@code type} that {@link #describe} would have to drop: one on the
   * type argument of any other generic type, on a wildcard, on a key that is not a string, or on
   * the elements of a primitive array, which may be described as one string.
   */
  void requirePlaces(AnnotatedType type, ResolvedType resolved, boolean declared) {
    if (!inside(type)) {
      return;
    }
    if (type instanceof AnnotatedArrayType array) {
      AnnotatedType component = array.getAnnotatedGenericComponentType();
      ResolvedType componentType = resolved.getArrayElementType();
      if (componentType.isPrimitive()) {
        if (!declared) {
          refuse(component, resolved);
        }
        return;
      }
      requirePlaces(component, componentType, declared);
    } else if (resolved.getErasedType() == Optional.class) {
      requireArgument(type, 0, 1, resolved, Optional.class);
    } else if (resolved.isInstanceOf(Collection.class)) {
      requireArgument(type, 0, 1, resolved, Collection.class);
    } else if (resolved.isInstanceOf(Map.class)) {
      AnnotatedType key = argument(type, 0, 2);
      if (key != null && parameter(resolved, Map.class, 0).getErasedType() != String.class) {
        refuse(key, resolved);
      }
      requireArgument(type, 1, 2, resolved, Map.class);
    } else {
      refuseInside(type, resolved);
    }
  }

  private void requireArgument(
      AnnotatedType type, int index, int count, ResolvedType resolved, Class<?> as) {
    AnnotatedType argument = argument(type, index, count);
    if (argument == null) {
      refuseInside(type, resolved);
    } else if (argument instanceof AnnotatedWildcardType) {
      refuse(argument, resolved);
    } else {
      requirePlaces(argument, parameter(resolved, as, index), false);
    }
  }

  private void refuseInside(AnnotatedType type, ResolvedType holder) {
    children(type).forEach(child -> refuse(child, holder));
  }

  /** Refuses the first constraint in {@code type}, if there is one, naming {@code holder}. */
  private void refuse(AnnotatedType type, ResolvedType holder) {
    first(type)
        .ifPresent(constraint -> {
          throw new UnsupportedAnnotationException(
              ("%s has @%s inside the type %s, where no schema keyword can carry it; clew reads"
                      + " a constraint on the value of an Optional, an element of a Collection"
                      + " or array, and a value or String key of a Map; remove it, or put it on"
                      + " a record component")
                  .formatted(
                      where,
                      constraint.annotationType().getSimpleName(),
                      holder.getErasedType().getSimpleName()));
        });
  }

  /** The first constraint with a keyword on {@code type} or anywhere inside it. */
  private static Optional<Annotation> first(AnnotatedType type) {
    return Stream.concat(
            annotationsOf(type).stream().filter(JakartaParameterKeywords::hasKeyword),
            children(type).flatMap(child -> first(child).stream()))
        .findFirst();
  }

  private static Stream<AnnotatedType> children(AnnotatedType type) {
    return switch (type) {
      case AnnotatedParameterizedType generic ->
          Arrays.stream(generic.getAnnotatedActualTypeArguments());
      case AnnotatedArrayType array -> Stream.of(array.getAnnotatedGenericComponentType());
      case AnnotatedWildcardType wildcard -> Arrays.stream(wildcard.getAnnotatedUpperBounds());
      case null, default -> Stream.empty();
    };
  }

  private static List<Annotation> annotationsOf(AnnotatedType type) {
    return type == null ? List.of() : List.of(type.getAnnotations());
  }

  /**
   * The type argument at {@code index}, or null when the type is not written with {@code count}.
   */
  private static AnnotatedType argument(AnnotatedType type, int index, int count) {
    if (type instanceof AnnotatedParameterizedType generic) {
      AnnotatedType[] arguments = generic.getAnnotatedActualTypeArguments();
      return arguments.length == count ? arguments[index] : null;
    }
    return null;
  }

  /** What {@code type} gives for the type parameter of {@code as}; {@code Object} when raw. */
  private static ResolvedType parameter(ResolvedType type, Class<?> as, int index) {
    List<ResolvedType> parameters = type.typeParametersFor(as);
    return parameters == null || parameters.size() <= index ? RAW : parameters.get(index);
  }
}
