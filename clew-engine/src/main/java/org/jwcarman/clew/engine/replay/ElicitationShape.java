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
package org.jwcarman.clew.engine.replay;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * The flat shape of a record that {@code ctx.elicit} asks the client to fill in: the {@code
 * requestedSchema} sent to the client, and the strict reading of the accepted content back into the
 * record.
 *
 * <p>The record's components must be {@code String}, {@code boolean}, an integer type ({@code int},
 * {@code long}, {@code short}, {@code byte}, their wrappers or {@link BigInteger}), a number type
 * ({@code double}, {@code float}, their wrappers or {@link BigDecimal}), an enum, a {@code List} or
 * {@code Set} of an enum, or an {@link Optional} of one of these. Every non-{@code Optional}
 * component is required.
 *
 * <p>The schema is clew's wire, built from plain JSON nodes. The enum values in it, and the binding
 * of each accepted value, come from the application's binding mapper. Before a value is bound, its
 * JSON type is checked against its schema type, and integers against their Java range, so the
 * binding mapper never coerces: {@code 1.5} does not bind an {@code int} and {@code 1} does not
 * bind a {@code boolean}.
 */
final class ElicitationShape {

  private static final String RULE =
      "; elicit a record whose components are String, boolean, an integer or number type, an enum,"
          + " a List or Set of an enum, or an Optional of one of these";

  private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

  private static final Map<Class<?>, Predicate<JsonNode>> INTEGERS =
      Map.of(
          byte.class, range(Byte.MIN_VALUE, Byte.MAX_VALUE),
          Byte.class, range(Byte.MIN_VALUE, Byte.MAX_VALUE),
          short.class, range(Short.MIN_VALUE, Short.MAX_VALUE),
          Short.class, range(Short.MIN_VALUE, Short.MAX_VALUE),
          int.class, range(Integer.MIN_VALUE, Integer.MAX_VALUE),
          Integer.class, range(Integer.MIN_VALUE, Integer.MAX_VALUE),
          long.class, range(Long.MIN_VALUE, Long.MAX_VALUE),
          Long.class, range(Long.MIN_VALUE, Long.MAX_VALUE),
          BigInteger.class, node -> true);

  private static final Map<Class<?>, Predicate<JsonNode>> NUMBERS =
      Map.of(
          float.class, ElicitationShape::fitsFloat,
          Float.class, ElicitationShape::fitsFloat,
          double.class, ElicitationShape::fitsDouble,
          Double.class, ElicitationShape::fitsDouble,
          BigDecimal.class, node -> true);

  private static final Set<Class<?>> BOOLEANS = Set.of(boolean.class, Boolean.class);

  private static final Set<Class<?>> COLLECTIONS = Set.of(List.class, Set.class);

  /**
   * The record's canonical constructor, spread over an array of its arguments. It is public only
   * because {@link MethodHandleProxies} implements public interfaces alone; the enclosing class
   * keeps it package-private. Calling the handle through it needs no {@code catch (Throwable)}: a
   * canonical constructor cannot declare checked exceptions, so only unchecked ones come through.
   */
  @FunctionalInterface
  public interface Canonical {

    /** Builds the record from its component values, in component order. */
    Object construct(Object[] arguments);
  }

  private enum Kind {
    STRING,
    BOOLEAN,
    INTEGER,
    NUMBER,
    ENUM,
    ENUM_ARRAY
  }

  /**
   * One record component as a schema property.
   *
   * @param name the component name, which is the property name
   * @param kind the schema type
   * @param optional whether the component is an {@code Optional}, so not required
   * @param target the type the binding mapper reads the value into, without the {@code Optional}
   * @param values the enum values, as the binding mapper writes them; empty unless an enum kind
   * @param inRange whether a value of the right JSON type fits {@code target}
   */
  private record Property(
      String name,
      Kind kind,
      boolean optional,
      JavaType target,
      List<String> values,
      Predicate<JsonNode> inRange) {}

  private final Class<?> type;
  private final ObjectMapper binding;
  private final List<Property> properties;
  private final ObjectNode schema;
  private final Canonical canonical;

  private ElicitationShape(
      Class<?> type, ObjectMapper binding, List<Property> properties, Canonical canonical) {
    this.type = type;
    this.binding = binding;
    this.properties = properties;
    this.schema = schema(properties);
    this.canonical = canonical;
  }

  /**
   * The shape of {@code type}, with enum values and bindings from {@code binding}.
   *
   * @throws IllegalArgumentException naming the type and the offending component, if {@code type}
   *     is not a record, a component is outside the flat-schema rule, or the canonical constructor
   *     is not accessible
   */
  static ElicitationShape of(Class<?> type, ObjectMapper binding) {
    Objects.requireNonNull(type, "type");
    Objects.requireNonNull(binding, "binding");
    if (!type.isRecord()) {
      throw new IllegalArgumentException(
          type.getName() + " cannot be elicited: it is not a record" + RULE);
    }
    RecordComponent[] components = type.getRecordComponents();
    List<Property> properties = new ArrayList<>(components.length);
    for (RecordComponent component : components) {
      properties.add(property(type, component, binding));
    }
    return new ElicitationShape(
        type, binding, List.copyOf(properties), canonical(type, components));
  }

  /** A copy of the {@code requestedSchema} for this shape; changing it changes nothing here. */
  ObjectNode requestedSchema() {
    return schema.deepCopy();
  }

  /**
   * Reads accepted content into the record.
   *
   * @throws IllegalArgumentException if the content is not an object, a required property is
   *     missing, a value has the wrong JSON type or is out of range, the binding mapper cannot read
   *     a value, or the record's constructor rejects the values
   */
  Object read(JsonNode content) {
    if (content == null || !content.isObject()) {
      throw new IllegalArgumentException("The elicited content must be an object");
    }
    Object[] arguments = new Object[properties.size()];
    for (int i = 0; i < arguments.length; i++) {
      Property property = properties.get(i);
      arguments[i] = value(property, content.get(property.name()));
    }
    try {
      return canonical.construct(arguments);
    } catch (RuntimeException e) {
      throw new IllegalArgumentException(type.getName() + " rejected the elicited content", e);
    }
  }

  private Object value(Property property, JsonNode node) {
    if (node == null) {
      if (property.optional()) {
        return Optional.empty();
      }
      throw new IllegalArgumentException(property.name() + " is required");
    }
    check(property, node);
    Object value;
    try {
      value = binding.treeToValue(node, property.target());
    } catch (JacksonException e) {
      throw new IllegalArgumentException(
          property.name() + " cannot be read as " + property.target().toCanonical(), e);
    }
    return property.optional() ? Optional.of(value) : value;
  }

  private static void check(Property property, JsonNode node) {
    String name = property.name();
    switch (property.kind()) {
      case STRING -> require(node.isString(), name + " must be a string");
      case BOOLEAN -> require(node.isBoolean(), name + " must be a boolean");
      case INTEGER -> {
        require(node.isIntegralNumber(), name + " must be an integer");
        require(property.inRange().test(node), name + " is out of range");
      }
      case NUMBER -> {
        require(node.isNumber(), name + " must be a number");
        require(property.inRange().test(node), name + " is out of range");
      }
      case ENUM -> require(isValue(property, node), name + " must be one of the enum values");
      case ENUM_ARRAY ->
          require(isValueArray(property, node), name + " must be an array of the enum values");
    }
  }

  private static boolean isValue(Property property, JsonNode node) {
    return node.isString() && property.values().contains(node.stringValue());
  }

  private static boolean isValueArray(Property property, JsonNode node) {
    if (!node.isArray()) {
      return false;
    }
    for (JsonNode element : node) {
      if (!isValue(property, element)) {
        return false;
      }
    }
    return true;
  }

  private static void require(boolean condition, String message) {
    if (!condition) {
      throw new IllegalArgumentException(message);
    }
  }

  private static Predicate<JsonNode> range(long min, long max) {
    BigInteger lower = BigInteger.valueOf(min);
    BigInteger upper = BigInteger.valueOf(max);
    return node -> {
      BigInteger value = node.bigIntegerValue();
      return value.compareTo(lower) >= 0 && value.compareTo(upper) <= 0;
    };
  }

  private static boolean fitsFloat(JsonNode node) {
    return Math.abs(node.doubleValue()) <= Float.MAX_VALUE;
  }

  private static boolean fitsDouble(JsonNode node) {
    return Double.isFinite(node.doubleValue());
  }

  private static Property property(
      Class<?> record, RecordComponent component, ObjectMapper binding) {
    Type declared = component.getGenericType();
    Type valueType = declared;
    boolean optional = false;
    if (declared instanceof ParameterizedType parameterized
        && parameterized.getRawType() == Optional.class) {
      optional = true;
      valueType = parameterized.getActualTypeArguments()[0];
    }
    String rejected =
        record.getName()
            + " cannot be elicited: "
            + component.getName()
            + " is "
            + declared.getTypeName();
    Component resolved = new Component(component.getName(), optional, rejected, binding);
    if (valueType instanceof Class<?> raw) {
      return resolved.scalar(raw);
    }
    if (valueType instanceof ParameterizedType parameterized
        && COLLECTIONS.contains(parameterized.getRawType())
        && parameterized.getActualTypeArguments()[0] instanceof Class<?> element
        && element.isEnum()) {
      return resolved.of(Kind.ENUM_ARRAY, valueType, resolved.enumValues(element), node -> true);
    }
    throw resolved.outsideTheRule();
  }

  /**
   * A record component being resolved into a {@link Property}.
   *
   * @param name the component name
   * @param optional whether the component is an {@code Optional}
   * @param rejected the start of the message that rejects the component
   * @param binding the binding mapper
   */
  private record Component(String name, boolean optional, String rejected, ObjectMapper binding) {

    Property scalar(Class<?> raw) {
      if (raw == String.class) {
        return of(Kind.STRING, raw, List.of(), node -> true);
      }
      if (BOOLEANS.contains(raw)) {
        return of(Kind.BOOLEAN, raw, List.of(), node -> true);
      }
      if (INTEGERS.containsKey(raw)) {
        return of(Kind.INTEGER, raw, List.of(), INTEGERS.get(raw));
      }
      if (NUMBERS.containsKey(raw)) {
        return of(Kind.NUMBER, raw, List.of(), NUMBERS.get(raw));
      }
      if (raw.isEnum()) {
        return of(Kind.ENUM, raw, enumValues(raw), node -> true);
      }
      throw outsideTheRule();
    }

    Property of(Kind kind, Type valueType, List<String> values, Predicate<JsonNode> inRange) {
      return new Property(name, kind, optional, binding.constructType(valueType), values, inRange);
    }

    /** The constants as the binding mapper writes them, each of which must be a string. */
    List<String> enumValues(Class<?> enumType) {
      Object[] constants = enumType.getEnumConstants();
      List<String> values = new ArrayList<>(constants.length);
      for (Object constant : constants) {
        JsonNode written = binding.valueToTree(constant);
        if (!written.isString()) {
          throw new IllegalArgumentException(
              rejected + "; the binding mapper must write its constants as strings");
        }
        values.add(written.stringValue());
      }
      return List.copyOf(values);
    }

    IllegalArgumentException outsideTheRule() {
      return new IllegalArgumentException(rejected + RULE);
    }
  }

  private static Canonical canonical(Class<?> type, RecordComponent[] components) {
    Class<?>[] parameters = new Class<?>[components.length];
    for (int i = 0; i < components.length; i++) {
      parameters[i] = components[i].getType();
    }
    MethodHandle constructor;
    try {
      constructor =
          MethodHandles.lookup()
              .findConstructor(type, MethodType.methodType(void.class, parameters));
    } catch (NoSuchMethodException | IllegalAccessException e) {
      throw new IllegalArgumentException(
          type.getName()
              + " cannot be elicited: its canonical constructor is not accessible; make the record"
              + " public",
          e);
    }
    MethodHandle spread =
        constructor
            .asSpreader(Object[].class, parameters.length)
            .asType(MethodType.methodType(Object.class, Object[].class));
    return MethodHandleProxies.asInterfaceInstance(Canonical.class, spread);
  }

  private static ObjectNode schema(List<Property> properties) {
    ObjectNode schema = NODES.objectNode();
    schema.put("type", "object");
    ObjectNode members = schema.putObject("properties");
    ArrayNode required = NODES.arrayNode();
    for (Property property : properties) {
      members.set(property.name(), propertySchema(property));
      if (!property.optional()) {
        required.add(property.name());
      }
    }
    if (!required.isEmpty()) {
      schema.set("required", required);
    }
    return schema;
  }

  private static ObjectNode propertySchema(Property property) {
    return switch (property.kind()) {
      case STRING -> typed("string");
      case BOOLEAN -> typed("boolean");
      case INTEGER -> typed("integer");
      case NUMBER -> typed("number");
      case ENUM -> enumSchema(property.values());
      case ENUM_ARRAY -> {
        ObjectNode array = typed("array");
        array.set("items", enumSchema(property.values()));
        yield array;
      }
    };
  }

  private static ObjectNode typed(String type) {
    return NODES.objectNode().put("type", type);
  }

  private static ObjectNode enumSchema(List<String> values) {
    ObjectNode node = typed("string");
    ArrayNode array = node.putArray("enum");
    values.forEach(array::add);
    return node;
  }
}
