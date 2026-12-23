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
import java.util.stream.IntStream;
import java.util.stream.Stream;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Describes a value whose type arguments carry Jakarta Validation constraints, as in {@code
 * Optional<@Positive BigDecimal>} or {@code Map<String, List<@Size(max = 4) String>>}: each keyword
 * is written where the value it constrains is described ({@code items}, {@code
 * additionalProperties}, {@code propertyNames}, or the value itself for an {@code Optional}). A
 * constraint with no such place is refused rather than dropped. A subclass of a collection or map
 * counts by what its type parameters mean to the collection or map, not by their order.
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
      AnnotatedType inner = argument(type, Optional.class, 0);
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
        .map(type -> new Place(type, field.getDeclaredType(), onArray(type), true).unwrapped())
        .map(place -> field.isFakeContainerItemScope() ? item(place) : place)
        .toList();
  }

  /** The element of a collection or array, or the value of a map. */
  private static Place item(Place container) {
    AnnotatedType type = container.type();
    ResolvedType resolved = container.resolved();
    if (type instanceof AnnotatedArrayType array) {
      return component(array, resolved, container.declared()).unwrapped();
    }
    Class<?> as = resolved.isInstanceOf(Map.class) ? Map.class : Collection.class;
    int index = as == Map.class ? 1 : 0;
    AnnotatedType item = argument(type, as, index);
    ResolvedType itemType = parameter(resolved, as, index);
    return new Place(item, itemType, annotationsOf(item), false).unwrapped();
  }

  /** The element of an array: annotated as the declaration when {@code declared}, or by itself. */
  private static Place component(
      AnnotatedArrayType array, ResolvedType resolved, boolean declared) {
    AnnotatedType component = array.getAnnotatedGenericComponentType();
    return new Place(
        component,
        resolved.getArrayElementType(),
        declared ? onArray(component) : annotationsOf(component),
        declared);
  }

  /**
   * The annotations on an array's own brackets, as in {@code String @Size(max = 2) []}, which are
   * never the declaration's; none for any other type.
   */
  private static List<Annotation> onArray(AnnotatedType type) {
    return type instanceof AnnotatedArrayType ? annotationsOf(type) : List.of();
  }

  /**
   * The annotations on the element, those on its brackets when it is an array, and then those of
   * the value inside when it is an {@code Optional}.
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
    all.addAll(onArray(type));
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
      return arrayOf(element(component(array, resolved, place.declared())));
    }
    if (resolved.isInstanceOf(Collection.class)) {
      return arrayOf(element(type, resolved, Collection.class, 0));
    }
    if (resolved.isInstanceOf(Map.class)) {
      return mapOf(type, resolved);
    }
    return standard.apply(resolved);
  }

  /** The schema of what {@code type} gives for the type parameter of {@code as}. */
  private ObjectNode element(AnnotatedType type, ResolvedType resolved, Class<?> as, int index) {
    AnnotatedType argument = argument(type, as, index);
    return element(
        new Place(argument, parameter(resolved, as, index), annotationsOf(argument), false));
  }

  /**
   * The schema of a value in a type argument or array element, with its own keywords, admitting
   * {@code null} when it is an {@code Optional}.
   */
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
      schema.set("additionalProperties", element(type, resolved, Map.class, 1));
    }
    return schema;
  }

  /** What the constraints on a map's {@code String} keys say of them, or empty with none. */
  static Optional<ObjectNode> propertyNames(AnnotatedType map, String where) {
    ObjectNode names = JsonNodeFactory.instance.objectNode();
    names.put(SchemaKeywords.TYPE, SchemaKeywords.STRING);
    JakartaParameterKeywords.apply(annotationsOf(argument(map, Map.class, 0)), where, names);
    names.remove(SchemaKeywords.TYPE);
    return names.isEmpty() ? Optional.empty() : Optional.of(names);
  }

  /**
   * Refuses a constraint inside {@code type} that {@link #describe} would have to drop: one on a
   * type argument that is not the value of an {@code Optional}, the element of a collection, or the
   * key or value of a map; on a wildcard; on a key that is not a string; or on the elements of a
   * primitive array, which may be described as one string.
   */
  void requirePlaces(AnnotatedType type, ResolvedType resolved, boolean declared) {
    if (type instanceof AnnotatedArrayType array) {
      AnnotatedType component = array.getAnnotatedGenericComponentType();
      if (!resolved.getArrayElementType().isPrimitive()) {
        requirePlaces(component, resolved.getArrayElementType(), declared);
      } else if (!declared) {
        refuse(component, resolved);
      }
    } else if (type instanceof AnnotatedParameterizedType generic) {
      Class<?> as = container(resolved);
      int count = as == Map.class ? 2 : 1;
      AnnotatedType[] arguments = generic.getAnnotatedActualTypeArguments();
      for (int i = 0; i < arguments.length; i++) {
        int argument = i;
        int role =
            as == null
                ? -1
                : IntStream.range(0, count)
                    .filter(index -> position(resolved.getErasedType(), as, index) == argument)
                    .findFirst()
                    .orElse(-1);
        requirePlace(arguments[i], resolved, as, role);
      }
    }
  }

  /**
   * Checks a type argument that is what {@code holder} gives for a type parameter of {@code as}.
   */
  private void requirePlace(AnnotatedType argument, ResolvedType holder, Class<?> as, int role) {
    if (role < 0) {
      refuse(argument, holder);
    } else if (argument instanceof AnnotatedWildcardType) {
      refuse(argument, "a wildcard of the type " + name(holder));
    } else {
      ResolvedType resolved = parameter(holder, as, role);
      if (as == Map.class && role == 0 && resolved.getErasedType() != String.class) {
        refuse(argument, holder);
      }
      requirePlaces(argument, resolved, false);
    }
  }

  /** The type whose parameters clew describes: the one {@code type} is, or null for any other. */
  private static Class<?> container(ResolvedType type) {
    return Stream.<Class<?>>of(Optional.class, Collection.class, Map.class)
        .filter(type::isInstanceOf)
        .findFirst()
        .orElse(null);
  }

  private static String name(ResolvedType type) {
    return type.getErasedType().getSimpleName();
  }

  private void refuse(AnnotatedType type, ResolvedType holder) {
    refuse(type, "the type " + name(holder));
  }

  /** Refuses the first constraint in {@code type}, if there is one, naming what holds it. */
  private void refuse(AnnotatedType type, String holder) {
    first(type)
        .ifPresent(constraint -> {
          throw new UnsupportedAnnotationException(
              ("%s has @%s inside %s, where no schema keyword can carry it; clew reads a constraint"
                      + " on the value of an Optional, an element of a Collection or array, and a"
                      + " value or String key of a Map, but not on a wildcard; remove it, or put it"
                      + " on a record component")
                  .formatted(where, constraint.annotationType().getSimpleName(), holder));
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
   * The type argument written in {@code type} that is what it gives for the type parameter of
   * {@code as}, or null when none is, as in a raw type or a subclass that fixes that parameter.
   */
  private static AnnotatedType argument(AnnotatedType type, Class<?> as, int index) {
    if (type instanceof AnnotatedParameterizedType generic
        && generic.getType() instanceof ParameterizedType written
        && written.getRawType() instanceof Class<?> raw) {
      int position = position(raw, as, index);
      return position < 0 ? null : generic.getAnnotatedActualTypeArguments()[position];
    }
    return null;
  }

  /**
   * Which type parameter of {@code raw} is, unchanged, the one {@code as} has at {@code index}, or
   * -1 when none is: for {@code Multi<K, V> extends HashMap<K, List<V>>} as a {@code Map}, 0 is the
   * key, and no parameter is the value.
   */
  private static int position(Class<?> raw, Class<?> as, int index) {
    if (raw == as) {
      return index;
    }
    return Stream.concat(
            Stream.ofNullable(raw.getGenericSuperclass()),
            Arrays.stream(raw.getGenericInterfaces()))
        .filter(ParameterizedType.class::isInstance)
        .map(ParameterizedType.class::cast)
        .filter(parent -> as.isAssignableFrom((Class<?>) parent.getRawType()))
        .mapToInt(parent -> {
          int above = position((Class<?>) parent.getRawType(), as, index);
          return above < 0
              ? -1
              : Arrays.asList(raw.getTypeParameters())
                  .indexOf(parent.getActualTypeArguments()[above]);
        })
        .findFirst()
        .orElse(-1);
  }

  /** What {@code type} gives for the type parameter of {@code as}; {@code Object} when raw. */
  private static ResolvedType parameter(ResolvedType type, Class<?> as, int index) {
    List<ResolvedType> parameters = type.typeParametersFor(as);
    return parameters == null || parameters.size() <= index ? RAW : parameters.get(index);
  }
}
