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

import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import org.jwcarman.clew.engine.handler.internal.BindingIntrospection;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.BeanDescription;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.introspect.BeanPropertyDefinition;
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
 * <p>What the client fills in is the user's data, so the application's binding mapper decides it,
 * as it does for tool arguments: its own introspection of the record (through {@link
 * BindingIntrospection}, which tool schemas use too) names the properties, so a naming strategy,
 * {@code @JsonProperty} and {@code @JsonIgnore} all agree with binding, and the mapper builds the
 * record. A component the mapper drops when reading ({@code @JsonIgnore}, read-only access,
 * class-level {@code @JsonIgnoreProperties} or {@code @JsonIncludeProperties}, config-override
 * ignorals, from the record or a mixin) is not asked for, so it must be an {@code Optional}. The
 * schema nodes themselves are clew's wire, built from plain JSON nodes.
 *
 * <p>Before binding, each present value's JSON type is checked against its schema type, and
 * integers against their Java range, so the binding mapper never coerces: {@code 1.5} does not bind
 * an {@code int} and {@code 1} does not bind a {@code boolean}. An integral decimal such as {@code
 * 1.0} is an integer, as JSON Schema says, and is normalised to an integer node first. Only the
 * schema's properties reach the mapper, so extra keys are ignored whatever the mapper's
 * unknown-property setting.
 */
final class ElicitationShape {

  private static final String RULE =
      "; elicit a record whose components are String, boolean, an integer or number type, an enum,"
          + " a List or Set of an enum, or an Optional of one of these";

  /**
   * The most digits an integral decimal may have before it is out of range: the parser's default
   * limit on a number's length, so a decimal with a huge exponent is never expanded.
   */
  private static final int MAX_INTEGER_DIGITS = 1000;

  /** The bits of a double's significand after the implicit leading bit. */
  private static final int SIGNIFICAND_BITS = 52;

  private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

  private static final Predicate<JsonNode> ANY = node -> true;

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
          BigInteger.class, ANY);

  private static final Map<Class<?>, Predicate<JsonNode>> NUMBERS =
      Map.of(
          float.class, ElicitationShape::fitsFloat,
          Float.class, ElicitationShape::fitsFloat,
          double.class, ElicitationShape::fitsDouble,
          Double.class, ElicitationShape::fitsDouble,
          BigDecimal.class, ANY);

  private static final Set<Class<?>> BOOLEANS = Set.of(boolean.class, Boolean.class);

  private static final Set<Class<?>> COLLECTIONS = Set.of(List.class, Set.class);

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
   * @param name the property name, as the binding mapper names it
   * @param kind the schema type
   * @param required whether the component is not an {@code Optional}
   * @param values the enum values, as the binding mapper writes them; empty unless an enum kind
   * @param inRange whether a value of the right JSON type fits the component's Java type
   */
  private record Property(
      String name, Kind kind, boolean required, List<String> values, Predicate<JsonNode> inRange) {}

  private final Class<?> type;
  private final ObjectMapper binding;
  private final List<Property> properties;
  private final ObjectNode schema;

  private ElicitationShape(Class<?> type, ObjectMapper binding, List<Property> properties) {
    this.type = type;
    this.binding = binding;
    this.properties = properties;
    this.schema = schema(properties);
  }

  /**
   * The shape of {@code type}, as {@code binding} sees and builds it.
   *
   * @throws IllegalArgumentException naming the type, and the component where there is one, if
   *     {@code type} is not a record, the mapper does not build it from its components through its
   *     canonical constructor, a component is outside the flat-schema rule, an ignored component is
   *     not an {@code Optional}, or an enum has no constants or does not read its written values
   *     back
   */
  static ElicitationShape of(Class<?> type, ObjectMapper binding) {
    Objects.requireNonNull(type, "type");
    Objects.requireNonNull(binding, "binding");
    if (!type.isRecord()) {
      throw new IllegalArgumentException(
          type.getName() + " cannot be elicited: it is not a record" + RULE);
    }
    BeanDescription description = BindingIntrospection.forDeserialization(binding, type);
    Map<String, BeanPropertyDefinition> creator = new HashMap<>();
    for (BeanPropertyDefinition definition : description.findProperties()) {
      if (definition.hasConstructorParameter()) {
        creator.put(definition.getInternalName(), definition);
      }
    }
    Set<String> dropped = BindingIntrospection.droppedOnRead(binding, type);
    List<Property> properties = new ArrayList<>();
    for (RecordComponent component : type.getRecordComponents()) {
      Component resolved = new Component(type, component, binding);
      if (dropped.contains(component.getName())) {
        // Never asked for, so never bound: it must be able to stay empty.
        if (component.getType() != Optional.class) {
          throw new IllegalArgumentException(
              resolved.rejected()
                  + "; it is ignored by the binding mapper, so it must be an Optional");
        }
        continue;
      }
      BeanPropertyDefinition definition = creator.get(component.getName());
      if (definition == null || definition.getRawPrimaryType() != component.getType()) {
        throw new IllegalArgumentException(
            type.getName()
                + " cannot be elicited: the binding mapper does not build it from "
                + component.getName()
                + " through its canonical constructor; elicit a record the binding mapper builds"
                + " through its canonical constructor");
      }
      properties.add(resolved.property(definition.getName()));
    }
    return new ElicitationShape(type, binding, List.copyOf(properties));
  }

  /** A copy of the {@code requestedSchema} for this shape; changing it changes nothing here. */
  ObjectNode requestedSchema() {
    return schema.deepCopy();
  }

  /**
   * Reads accepted content into the record with the binding mapper.
   *
   * @throws IllegalArgumentException if the content is not an object, a required property is
   *     missing, a value has the wrong JSON type or is out of range, or the binding mapper cannot
   *     build the record (its constructor's own checks included); no message echoes client values
   */
  Object read(JsonNode content) {
    if (content == null || !content.isObject()) {
      throw new IllegalArgumentException("The elicited content must be an object");
    }
    ObjectNode filtered = NODES.objectNode();
    for (Property property : properties) {
      JsonNode node = content.get(property.name());
      if (node != null) {
        filtered.set(property.name(), checked(property, node));
      } else if (property.required()) {
        throw new IllegalArgumentException(property.name() + " is required");
      }
    }
    try {
      return binding.treeToValue(filtered, type);
    } catch (JacksonException e) {
      throw new IllegalArgumentException(
          type.getName() + " cannot be read from the elicited content", e);
    }
  }

  /** {@code node} checked against the property's schema type, integral decimals normalised. */
  private static JsonNode checked(Property property, JsonNode node) {
    String name = property.name();
    return switch (property.kind()) {
      case STRING -> require(node, node.isString(), name + " must be a string");
      case BOOLEAN -> require(node, node.isBoolean(), name + " must be a boolean");
      case INTEGER -> {
        JsonNode integral = integral(name, node);
        yield require(integral, property.inRange().test(integral), name + " is out of range");
      }
      case NUMBER -> {
        require(node, node.isNumber(), name + " must be a number");
        yield require(node, property.inRange().test(node), name + " is out of range");
      }
      case ENUM -> require(node, isValue(property, node), name + " must be one of the enum values");
      case ENUM_ARRAY ->
          require(
              node, isValueArray(property, node), name + " must be an array of the enum values");
    };
  }

  /**
   * {@code node} as an integer node: an integer as it is, a decimal with an integral value
   * converted. A decimal's size is checked before it is expanded.
   */
  private static JsonNode integral(String name, JsonNode node) {
    if (node.isIntegralNumber()) {
      return node;
    }
    String notInteger = name + " must be an integer";
    require(node, node.isNumber(), notInteger);
    if (node.isBigDecimal()) {
      BigDecimal value = node.decimalValue().stripTrailingZeros();
      require(node, value.scale() <= 0, notInteger);
      require(
          node,
          (long) value.precision() - value.scale() <= MAX_INTEGER_DIGITS,
          name + " is out of range");
      return NODES.numberNode(value.toBigIntegerExact());
    }
    double value = node.doubleValue();
    require(node, Double.isFinite(value) && value == Math.rint(value), notInteger);
    return NODES.numberNode(exact(value));
  }

  /**
   * The exact value of a whole double. {@code BigDecimal.valueOf} would go through the shortest
   * decimal form, which past 2^53 is not the double's value (2^63 prints as 9.223372036854776E18).
   */
  private static BigInteger exact(double whole) {
    // Scale the value to its 53-bit significand, which a long holds exactly, then shift it back.
    // For a value below 2^52 the shift is negative, and only zero bits are shifted out.
    int shift = Math.getExponent(whole) - SIGNIFICAND_BITS;
    return BigInteger.valueOf((long) Math.scalb(whole, -shift)).shiftLeft(shift);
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

  private static JsonNode require(JsonNode node, boolean condition, String message) {
    if (!condition) {
      throw new IllegalArgumentException(message);
    }
    return node;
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

  /**
   * A record component being resolved into a {@link Property}.
   *
   * @param record the record type
   * @param component the component
   * @param binding the binding mapper
   */
  private record Component(Class<?> record, RecordComponent component, ObjectMapper binding) {

    /** The start of every message that rejects this component. */
    String rejected() {
      return record.getName()
          + " cannot be elicited: "
          + component.getName()
          + " is "
          + component.getGenericType().getTypeName();
    }

    Property property(String name) {
      Type declared = component.getGenericType();
      if (declared instanceof ParameterizedType parameterized
          && parameterized.getRawType() == Optional.class) {
        return property(name, false, parameterized.getActualTypeArguments()[0]);
      }
      return property(name, true, declared);
    }

    private Property property(String name, boolean required, Type valueType) {
      if (valueType instanceof Class<?> raw) {
        return scalar(name, required, raw);
      }
      if (valueType instanceof ParameterizedType parameterized
          && COLLECTIONS.contains(parameterized.getRawType())
          && parameterized.getActualTypeArguments()[0] instanceof Class<?> element
          && element.isEnum()) {
        return new Property(name, Kind.ENUM_ARRAY, required, enumValues(element), ANY);
      }
      throw new IllegalArgumentException(rejected() + RULE);
    }

    private Property scalar(String name, boolean required, Class<?> raw) {
      if (raw == String.class) {
        return new Property(name, Kind.STRING, required, List.of(), ANY);
      }
      if (BOOLEANS.contains(raw)) {
        return new Property(name, Kind.BOOLEAN, required, List.of(), ANY);
      }
      if (INTEGERS.containsKey(raw)) {
        return new Property(name, Kind.INTEGER, required, List.of(), INTEGERS.get(raw));
      }
      if (NUMBERS.containsKey(raw)) {
        return new Property(name, Kind.NUMBER, required, List.of(), NUMBERS.get(raw));
      }
      if (raw.isEnum()) {
        return new Property(name, Kind.ENUM, required, enumValues(raw), ANY);
      }
      throw new IllegalArgumentException(rejected() + RULE);
    }

    /**
     * The constants as the binding mapper writes them: each must be a string that the mapper reads
     * back as the same constant.
     */
    private List<String> enumValues(Class<?> enumType) {
      Object[] constants = enumType.getEnumConstants();
      if (constants.length == 0) {
        throw new IllegalArgumentException(rejected() + "; the enum has no constants");
      }
      List<String> values = new ArrayList<>(constants.length);
      for (Object constant : constants) {
        JsonNode written = binding.valueToTree(constant);
        if (!written.isString()) {
          throw new IllegalArgumentException(
              rejected() + "; the binding mapper must write its constants as strings");
        }
        requireReadsBack(written, enumType, constant);
        values.add(written.stringValue());
      }
      return List.copyOf(values);
    }

    /** Checks that the mapper reads {@code written} back as {@code constant}. */
    private void requireReadsBack(JsonNode written, Class<?> enumType, Object constant) {
      String problem =
          rejected() + "; the binding mapper does not read back each constant it writes";
      Object read;
      try {
        read = binding.treeToValue(written, enumType);
      } catch (JacksonException e) {
        throw new IllegalArgumentException(problem, e);
      }
      if (!constant.equals(read)) {
        throw new IllegalArgumentException(problem);
      }
    }
  }

  private static ObjectNode schema(List<Property> properties) {
    ObjectNode schema = NODES.objectNode();
    schema.put("type", "object");
    ObjectNode members = schema.putObject("properties");
    ArrayNode required = NODES.arrayNode();
    for (Property property : properties) {
      members.set(property.name(), propertySchema(property));
      if (property.required()) {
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
