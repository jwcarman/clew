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
package org.jwcarman.clew.engine.event;

import static java.util.stream.Collectors.toSet;

import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import org.jwcarman.clew.engine.tool.ToolSchemaGenerator;
import org.jwcarman.specular.TypeRef;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Clew's own filter, for an event with neither a predicate nor a source: an occurrence reaches a
 * subscriber when each component of the input equals the payload component of the same name. Built
 * once per event; all lookups happen then, since it runs for every occurrence a poll reads.
 *
 * <p>An input component without a value (null or an empty {@code Optional}) matches everything if
 * the input schema leaves it out of {@code required}. In a required one it matches nothing: schema
 * validation refuses such arguments, and if it ever let some through, the subscriber must not get
 * every occurrence. A component the binding mapper ignores is not an argument, so it does not
 * filter.
 */
public final class AutoFilter {

  /**
   * The types, boxed, whose {@code equals} is what a subscriber means by equal; enums are too. Not
   * {@code BigDecimal}, for which 1.0 and 1.00 differ, nor a record, which may hold an array.
   */
  private static final Set<Class<?>> COMPARABLE =
      Set.of(
          String.class,
          Boolean.class,
          Byte.class,
          Short.class,
          Integer.class,
          Long.class,
          BigInteger.class,
          UUID.class);

  private static final Object[] NO_ARGUMENTS = {};

  /** One input component and the payload component it is compared with, by their accessors. */
  private record Comparison(Method input, Method payload, boolean required) {}

  private final Comparison[] comparisons;

  private AutoFilter(List<Comparison> comparisons) {
    this.comparisons = comparisons.toArray(Comparison[]::new);
  }

  /**
   * Pairs each component of the input record with its payload component, comparing types without
   * their {@code Optional} and boxed.
   *
   * @param payloadType the event's payload record
   * @param inputType the event's input record, or {@code Void.class} for none
   * @param inputSchema the input's schema, whose {@code required} says which components always
   *     filter; it has a property for every component the binding mapper reads
   * @param schemas made the schema, and says how the binding mapper names the input's components
   *     and which payload components it keeps
   * @param subject names the event, to start a message with
   * @return the filter, or empty for an event with no input
   * @throws IllegalStateException if an input component has a type that equality is not safe for,
   *     or no payload component of its name and type, or one the binding mapper does not write and
   *     read back, or a primitive one that it may leave out
   */
  static Optional<AutoFilter> of(
      Class<?> payloadType,
      Class<?> inputType,
      ObjectNode inputSchema,
      ToolSchemaGenerator schemas,
      String subject) {
    if (inputType == Void.class) {
      return Optional.empty();
    }
    Map<String, String> names = schemas.argumentNames(inputType);
    Set<String> required =
        inputSchema.path("required").valueStream().map(JsonNode::asString).collect(toSet());
    Set<String> stored = schemas.writtenAndReadBack(payloadType);
    List<Comparison> comparisons = new ArrayList<>();
    for (RecordComponent input : inputType.getRecordComponents()) {
      String name = names.get(input.getName());
      if (name != null) {
        requireComparable(input, subject);
        RecordComponent payload = payloadComponent(payloadType, input, subject);
        requireStored(payload, stored, subject);
        requireToldFromOmitted(payload, schemas, subject);
        comparisons.add(
            new Comparison(accessor(input), accessor(payload), required.contains(name)));
      }
    }
    return Optional.of(new AutoFilter(comparisons));
  }

  /**
   * Returns whether a subscriber with these arguments gets this occurrence.
   *
   * @param payload the occurrence's payload record
   * @param input the subscriber's arguments, as the input record
   */
  public boolean matches(Object payload, Object input) {
    for (Comparison comparison : comparisons) {
      Object wanted = value(comparison.input(), input);
      boolean matched =
          wanted == null
              ? !comparison.required()
              : wanted.equals(value(comparison.payload(), payload));
      if (!matched) {
        return false;
      }
    }
    return true;
  }

  private static void requireComparable(RecordComponent input, String subject) {
    Class<?> type = valueType(input);
    if (!type.isEnum() && !COMPARABLE.contains(type)) {
      throw new IllegalStateException(
          ("%s: input component '%s' has type %s, which clew cannot compare by equality; use"
                  + " String, boolean, an integral type, an enum or UUID, or add a"
                  + " ClewEventPredicate")
              .formatted(subject, input.getName(), input.getGenericType().getTypeName()));
    }
  }

  private static RecordComponent payloadComponent(
      Class<?> payloadType, RecordComponent input, String subject) {
    return Arrays.stream(payloadType.getRecordComponents())
        .filter(payload -> payload.getName().equals(input.getName()))
        .filter(payload -> valueType(payload) == valueType(input))
        .findFirst()
        .orElseThrow(() ->
            new IllegalStateException(
                ("%s: input component '%s' (%s) has no payload component of the same name and"
                        + " type in %s; rename it, or add a ClewEventPredicate to define what"
                        + " it means")
                    .formatted(
                        subject,
                        input.getName(),
                        input.getGenericType().getTypeName(),
                        payloadType.getName())));
  }

  /**
   * Refuses a payload component that is lost between publishing and polling: the filter compares
   * the payload as read back from the store, where the component would be null, or a primitive's
   * zero, and the subscriber would get the wrong occurrences, or none, without knowing why.
   */
  private static void requireStored(RecordComponent payload, Set<String> stored, String subject) {
    if (!stored.contains(payload.getName())) {
      throw new IllegalStateException(
          ("%s: input component '%s' is compared with a component of %s that the application's"
                  + " JsonMapper does not both write and read back, so its value would be lost; let"
                  + " the mapper write and read the component, or add a ClewEventPredicate")
              .formatted(subject, payload.getName(), payload.getDeclaringRecord().getName()));
    }
  }

  /**
   * Refuses a primitive payload component of a type with a serializer of its own or a
   * {@code @JsonFilter}. Left out by either, it reads back as 0 or false, whatever was published,
   * and a subscriber who asked for that would get occurrences meant for others.
   */
  private static void requireToldFromOmitted(
      RecordComponent payload, ToolSchemaGenerator schemas, String subject) {
    Class<?> payloadType = payload.getDeclaringRecord();
    if (payload.getType().isPrimitive() && schemas.writtenItsOwnWay(payloadType)) {
      throw new IllegalStateException(
          ("%s: input component '%s' is compared with a primitive component of %s, which has a"
                  + " serializer of its own or a @JsonFilter; if that leaves the component out, it"
                  + " reads back as 0 or false, which clew cannot tell from a published value; add a"
                  + " ClewEventPredicate")
              .formatted(subject, payload.getName(), payloadType.getName()));
    }
  }

  /** The type of the values {@link #value} reads: without an {@code Optional}, and boxed. */
  private static Class<?> valueType(RecordComponent component) {
    Class<?> type = component.getType();
    if (type == Optional.class) {
      return TypeRef.of(component.getGenericType())
          .typeArgument(Optional.class, 0)
          .<Class<?>>map(TypeRef::erasure)
          .orElse(Object.class);
    }
    if (type == OptionalInt.class) {
      return Integer.class;
    }
    if (type == OptionalLong.class) {
      return Long.class;
    }
    return MethodType.methodType(type).wrap().returnType();
  }

  /** The component's accessor, callable even when the application's record is not public. */
  private static Method accessor(RecordComponent component) {
    Method accessor = component.getAccessor();
    accessor.setAccessible(true);
    return accessor;
  }

  /** The component's value in {@code instance}, or null for a null or an empty {@code Optional}. */
  private static Object value(Method accessor, Object instance) {
    return switch (BeanCalls.invoke(accessor, instance, NO_ARGUMENTS)) {
      case Optional<?> optional -> optional.orElse(null);
      case OptionalInt optional -> optional.isPresent() ? optional.getAsInt() : null;
      case OptionalLong optional -> optional.isPresent() ? optional.getAsLong() : null;
      case null -> null;
      case Object value -> value;
    };
  }
}
