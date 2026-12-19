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

import static org.jwcarman.clew.engine.internal.SchemaKeywords.ARRAY;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.BOOLEAN;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.CONST;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.DATE_TIME;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.DEFAULT;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.DESCRIPTION;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.ENUM;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.FORMAT;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.INTEGER;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.ITEMS;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.MAXIMUM;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.MAX_ITEMS;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.MAX_LENGTH;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.MINIMUM;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.MIN_ITEMS;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.MIN_LENGTH;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.NUMBER;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.OBJECT;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.PROPERTIES;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.STRING;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.TITLE;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.TYPE;
import static org.jwcarman.clew.engine.internal.SchemaKeywords.UNIQUE_ITEMS;

import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.jwcarman.clew.api.Choice;
import org.jwcarman.clew.api.ClewParam;
import org.jwcarman.clew.api.ElicitOptions;
import org.jwcarman.clew.engine.handler.AnnotationText;
import org.jwcarman.clew.engine.handler.Nullability;
import org.jwcarman.clew.engine.handler.internal.BindingIntrospection;
import org.jwcarman.clew.engine.internal.AnnotationModules;
import org.jwcarman.clew.engine.internal.SchemaValidator;
import org.jwcarman.clew.engine.internal.SchemaViolation;
import org.jwcarman.clew.engine.tool.ToolSchemaGenerator;
import tools.jackson.core.JacksonException;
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
 * <p>The record's components must be {@code String}, a {@link URI} or a date type ({@link
 * LocalDate}, {@link OffsetDateTime}, {@link ZonedDateTime} or {@link Instant}, all strings in the
 * form), {@code boolean}, an integer type ({@code int}, {@code long}, {@code short}, {@code byte},
 * their wrappers or {@link BigInteger}), a number type ({@code double}, {@code float}, their
 * wrappers or {@link BigDecimal}), an enum, a {@code List} or {@code Set} of an enum, or an {@link
 * Optional} of one of these ({@code OptionalInt}, {@code OptionalLong} and {@code OptionalDouble}
 * too). A component is required unless tool parameters would be optional too: it is an {@code
 * Optional}, or a non-primitive with a known {@code @Nullable} (see {@link Nullability}).
 *
 * <p>The form carries only the vocabulary the MCP elicitation form allows. A component's {@code
 * title} and {@code description} come from {@link ClewParam} (or a Swagger {@code @Schema}); its
 * bounds ({@code minLength}, {@code maxLength}, {@code minimum}, {@code maximum}, and {@code
 * minItems} and {@code maxItems} of a multi-select) and {@code default} come from the same Jakarta
 * Validation and Swagger annotations that shape tool schemas, through {@link AnnotationModules}, so
 * one annotation gives a tool argument and a form field the same keywords. A keyword outside the
 * form's vocabulary (a {@code pattern}, an exclusive bound, examples) is not shown, but the answer
 * is also checked against the full schema a tool parameter of the type would get, so it is still
 * enforced. {@code format} is {@code email} for {@code @Email}, {@code uri} for a {@link URI}
 * (which the answer must supply absolute), {@code date} for a {@link LocalDate} and {@code
 * date-time} for the other date types.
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
 *
 * <p>The accepted content is also validated against the exact {@code requestedSchema} that was sent
 * (bounds, formats and enum values included), and against the full tool-style schema of the type,
 * before it is read into the record.
 */
final class ElicitationShape {

  private static final String OUT_OF_RANGE = " is out of range";

  private static final String RULE =
      "; elicit a record whose components are String, URI, LocalDate, OffsetDateTime,"
          + " ZonedDateTime, Instant, boolean, an integer or number type, an enum, a List or Set of"
          + " an enum, a List or Set of String given choices, or an Optional of one of these";

  /**
   * The most digits an integral decimal may have before it is out of range: the parser's default
   * limit on a number's length, so a decimal with a huge exponent is never expanded.
   */
  private static final int MAX_INTEGER_DIGITS = 1000;

  /** The most forms kept per shape, one for each distinct {@link ElicitOptions} used lately. */
  private static final int MAX_FORMS = 16;

  /** The bits of a double's significand after the implicit leading bit. */
  private static final int SIGNIFICAND_BITS = 52;

  private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

  private static final Predicate<JsonNode> ANY = node -> true;

  private static final Map<Class<?>, Predicate<JsonNode>> INTEGERS =
      Map.ofEntries(
          Map.entry(byte.class, range(Byte.MIN_VALUE, Byte.MAX_VALUE)),
          Map.entry(Byte.class, range(Byte.MIN_VALUE, Byte.MAX_VALUE)),
          Map.entry(short.class, range(Short.MIN_VALUE, Short.MAX_VALUE)),
          Map.entry(Short.class, range(Short.MIN_VALUE, Short.MAX_VALUE)),
          Map.entry(int.class, range(Integer.MIN_VALUE, Integer.MAX_VALUE)),
          Map.entry(Integer.class, range(Integer.MIN_VALUE, Integer.MAX_VALUE)),
          Map.entry(OptionalInt.class, range(Integer.MIN_VALUE, Integer.MAX_VALUE)),
          Map.entry(long.class, range(Long.MIN_VALUE, Long.MAX_VALUE)),
          Map.entry(Long.class, range(Long.MIN_VALUE, Long.MAX_VALUE)),
          Map.entry(OptionalLong.class, range(Long.MIN_VALUE, Long.MAX_VALUE)),
          Map.entry(BigInteger.class, ANY));

  private static final Map<Class<?>, Predicate<JsonNode>> NUMBERS =
      Map.of(
          float.class, ElicitationShape::fitsFloat,
          Float.class, ElicitationShape::fitsFloat,
          double.class, ElicitationShape::fitsDouble,
          Double.class, ElicitationShape::fitsDouble,
          OptionalDouble.class, ElicitationShape::fitsDouble,
          BigDecimal.class, ANY);

  /**
   * The {@code format} of the string types a form can ask for. A {@link URI} is {@code uri}, not
   * the tool schema's {@code uri-reference}: a form's formats are email, uri, date and date-time,
   * and a {@code uri} must be absolute.
   */
  private static final Map<Class<?>, String> FORMATS =
      Map.of(
          URI.class, "uri",
          LocalDate.class, "date",
          OffsetDateTime.class, DATE_TIME,
          ZonedDateTime.class, DATE_TIME,
          Instant.class, DATE_TIME);

  /** The formats the MCP elicitation form allows. */
  private static final Set<String> FORM_FORMATS = Set.of("email", "uri", "date", DATE_TIME);

  /** The keywords each kind of field may carry besides {@code type}, in the order they are sent. */
  private static final Map<Kind, List<String>> VOCABULARY =
      Map.of(
          Kind.STRING, List.of(TITLE, DESCRIPTION, MIN_LENGTH, MAX_LENGTH, FORMAT, DEFAULT),
          Kind.BOOLEAN, List.of(TITLE, DESCRIPTION, DEFAULT),
          Kind.INTEGER, List.of(TITLE, DESCRIPTION, MINIMUM, MAXIMUM, DEFAULT),
          Kind.NUMBER, List.of(TITLE, DESCRIPTION, MINIMUM, MAXIMUM, DEFAULT),
          Kind.ENUM, List.of(TITLE, DESCRIPTION, DEFAULT),
          Kind.ENUM_ARRAY, List.of(TITLE, DESCRIPTION, MIN_ITEMS, MAX_ITEMS),
          Kind.STRING_ARRAY, List.of(TITLE, DESCRIPTION, MIN_ITEMS, MAX_ITEMS));

  private static final Set<Class<?>> BOOLEANS = Set.of(boolean.class, Boolean.class);

  private static final Set<Class<?>> COLLECTIONS = Set.of(List.class, Set.class);

  private enum Kind {
    STRING,
    BOOLEAN,
    INTEGER,
    NUMBER,
    ENUM,
    ENUM_ARRAY,
    /** A {@code List} or {@code Set} of strings: asked for only with choices. */
    STRING_ARRAY
  }

  /**
   * One record component as a schema property.
   *
   * @param name the property name, as the binding mapper names it
   * @param component the record component's name, which {@link ElicitOptions} use
   * @param declared the component's declared type, for messages
   * @param choosable whether {@link ElicitOptions} may give it choices: a plain {@code String}, or
   *     a {@code List} or {@code Set} of strings
   * @param kind the schema type
   * @param required whether the component is not an {@code Optional}
   * @param values the enum values, as the binding mapper writes them; empty unless an enum kind
   * @param inRange whether a value of the right JSON type fits the component's Java type
   * @param keywords the form keywords besides the type (title, description, bounds, format,
   *     default), already limited to the form's vocabulary
   * @param unique whether the component is a {@code Set} of strings, whose answer may not repeat a
   *     value
   */
  private record Property(
      String name,
      String component,
      String declared,
      boolean choosable,
      Kind kind,
      boolean required,
      List<String> values,
      Predicate<JsonNode> inRange,
      ObjectNode keywords,
      boolean unique) {

    /** This property, for a component that is a {@code Set} and so takes no repeated value. */
    Property asSet() {
      return new Property(
          name, component, declared, choosable, kind, required, values, inRange, keywords, true);
    }
  }

  private final Class<?> type;
  private final ObjectMapper binding;
  private final List<Property> properties;
  private final ObjectNode schema;
  private final SchemaValidator full;
  private final Map<ElicitOptions, Form> forms =
      Collections.synchronizedMap(
          new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<ElicitOptions, Form> eldest) {
              return size() > MAX_FORMS;
            }
          });

  private ElicitationShape(
      Class<?> type,
      ObjectMapper binding,
      List<Property> properties,
      ToolSchemaGenerator generator) {
    this.type = type;
    this.binding = binding;
    this.properties = properties;
    this.schema = schema(properties, ElicitOptions.create());
    // What a tool parameter of this type would be held to: the constraints the form cannot show
    // (a pattern, an exclusive bound, allowed values) are still enforced on the answer.
    this.full = SchemaValidator.compile(withUniqueSets(generator.argumentSchema(type), properties));
  }

  /** Whether the shape asks for nothing: its record has no components the mapper binds. */
  boolean isEmpty() {
    return properties.isEmpty();
  }

  /**
   * The full schema with {@code uniqueItems} on each {@code Set<String>} property: the form cannot
   * say it, but a set answer with a repeated value is wrong.
   */
  private static JsonNode withUniqueSets(JsonNode full, List<Property> properties) {
    JsonNode copy = full.deepCopy();
    for (Property property : properties) {
      if (property.unique()
          && copy.at("/properties/" + property.name()) instanceof ObjectNode node) {
        node.put(UNIQUE_ITEMS, true);
      }
    }
    return copy;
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
    return of(type, binding, AnnotationText.VERBATIM, new ToolSchemaGenerator(binding));
  }

  /**
   * The shape of {@code type}, with {@code @ClewParam} titles and descriptions resolved by {@code
   * text}, and {@code generator} giving the full schema an answer must also satisfy.
   *
   * @throws IllegalArgumentException as {@link #of(Class, ObjectMapper)}, and if a primitive
   *     component carries a {@code @Nullable}, as tool parameters do
   * @throws IllegalStateException if a placeholder in a title or description cannot be resolved
   */
  static ElicitationShape of(
      Class<?> type, ObjectMapper binding, AnnotationText text, ToolSchemaGenerator generator) {
    Objects.requireNonNull(type, "type");
    Objects.requireNonNull(binding, "binding");
    if (!type.isRecord()) {
      throw new IllegalArgumentException(
          type.getName() + " cannot be elicited: it is not a record" + RULE);
    }
    Map<String, BeanPropertyDefinition> creator =
        BindingIntrospection.creatorProperties(binding, type);
    Set<String> dropped = BindingIntrospection.droppedOnRead(binding, type);
    List<Property> properties = new ArrayList<>();
    RecordComponent[] components = type.getRecordComponents();
    for (int i = 0; i < components.length; i++) {
      RecordComponent component = components[i];
      Component resolved =
          new Component(type, component, constructorParameter(type, i), binding, text);
      if (dropped.contains(component.getName())) {
        // Never asked for, so never bound: it must be able to stay empty.
        if (!resolved.nullable()) {
          throw new IllegalArgumentException(
              resolved.rejected()
                  + "; it is ignored by the binding mapper, so it must be an Optional or a"
                  + " @Nullable");
        }
        continue;
      }
      if (!BindingIntrospection.builtFrom(creator, component)) {
        throw new IllegalArgumentException(
            type.getName()
                + " cannot be elicited: the binding mapper does not build it from "
                + component.getName()
                + " through its canonical constructor; elicit a record the binding mapper builds"
                + " through its canonical constructor");
      }
      properties.add(resolved.property(creator.get(component.getName()).getName()));
    }
    return new ElicitationShape(type, binding, List.copyOf(properties), generator);
  }

  /** The canonical constructor's parameter for a component, where {@code @ClewParam} sits. */
  private static Optional<Parameter> constructorParameter(Class<?> owner, int index) {
    Class<?>[] types =
        Arrays.stream(owner.getRecordComponents())
            .map(RecordComponent::getType)
            .toArray(Class<?>[]::new);
    for (Constructor<?> constructor : owner.getDeclaredConstructors()) {
      if (Arrays.equals(constructor.getParameterTypes(), types)) {
        return Optional.of(constructor.getParameters()[index]);
      }
    }
    return Optional.empty();
  }

  /**
   * A copy of the {@code requestedSchema} for this shape with no options; changing it changes
   * nothing here.
   *
   * @throws IllegalArgumentException if a component needs choices, as a {@code List<String>} does
   */
  ObjectNode requestedSchema() {
    return requestedSchema(ElicitOptions.create());
  }

  /**
   * A copy of the {@code requestedSchema} with {@code options} merged in; changing it changes
   * nothing here.
   *
   * @throws IllegalArgumentException naming the record and component, if the options name a
   *     component the record does not have, put choices on one that cannot have them, give a
   *     default that does not fit, or leave a {@code List<String>} component without choices
   */
  ObjectNode requestedSchema(ElicitOptions options) {
    return form(options).schema.deepCopy();
  }

  /**
   * The schema of the type as it is without options: what identifies an elicit in the journal, so
   * that options may change between rounds. It is not necessarily askable (a {@code List<String>}
   * has no items until it has choices).
   */
  ObjectNode identitySchema() {
    return schema.deepCopy();
  }

  /** A schema that is sent, with the validator for exactly that schema. */
  private record Form(ObjectNode schema, SchemaValidator validator) {}

  /** The form for {@code options}, compiled once per distinct options among the latest few. */
  private Form form(ElicitOptions options) {
    Objects.requireNonNull(options, "options");
    Form cached = forms.get(options);
    if (cached != null) {
      return cached;
    }
    requireKnownComponents(options);
    requireChoicesWhereNeeded(options);
    ObjectNode merged = schema(properties, options);
    Form form = new Form(merged, SchemaValidator.compile(merged));
    forms.put(options, form);
    return form;
  }

  /** A list of strings has no form without choices to pick from. */
  private void requireChoicesWhereNeeded(ElicitOptions options) {
    for (Property property : properties) {
      if (property.kind() == Kind.STRING_ARRAY
          && !options.choices().containsKey(property.component())) {
        throw new IllegalArgumentException(
            type.getName()
                + "."
                + property.component()
                + ": a "
                + property.declared()
                + " is asked for only with choices; pass ElicitOptions.choices(\""
                + property.component()
                + "\", ...)");
      }
    }
  }

  private void requireKnownComponents(ElicitOptions options) {
    Set<String> known = new LinkedHashSet<>();
    properties.forEach(property -> known.add(property.component()));
    Stream.concat(options.defaults().keySet().stream(), options.choices().keySet().stream())
        .filter(component -> !known.contains(component))
        .findFirst()
        .ifPresent(component -> {
          throw new IllegalArgumentException(
              type.getName()
                  + "."
                  + component
                  + ": the form has no such component; its components are "
                  + known);
        });
  }

  /**
   * Reads accepted content into the record with the binding mapper.
   *
   * @throws IllegalArgumentException if the content is not an object, a required property is
   *     missing, a value has the wrong JSON type or is out of range, it breaks a bound, format or
   *     enum of the {@code requestedSchema}, or the binding mapper cannot build the record (its
   *     constructor's own checks included); no message echoes client values
   */
  Object read(JsonNode content) {
    return read(content, ElicitOptions.create());
  }

  /**
   * Reads accepted content as {@link #read(JsonNode)} does, also holding it to the choices of
   * {@code options}: a value outside them is rejected like any other violation.
   *
   * @throws IllegalArgumentException as {@link #read(JsonNode)}, and as {@link
   *     #requestedSchema(ElicitOptions)} for options that do not fit
   */
  Object read(JsonNode content, ElicitOptions options) {
    Form form = form(options);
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
    Set<SchemaViolation> found = new LinkedHashSet<>(form.validator().validate(filtered));
    found.addAll(full.validate(filtered));
    List<SchemaViolation> violations = List.copyOf(found);
    if (!violations.isEmpty()) {
      throw new IllegalArgumentException(
          "The elicited content does not match the requested schema: "
              + SchemaValidator.describe(violations));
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
        yield require(integral, property.inRange().test(integral), name + OUT_OF_RANGE);
      }
      case NUMBER -> {
        require(node, node.isNumber(), name + " must be a number");
        yield require(node, property.inRange().test(node), name + OUT_OF_RANGE);
      }
      case ENUM -> require(node, isValue(property, node), name + " must be one of the enum values");
      case ENUM_ARRAY ->
          require(
              node, isValueArray(property, node), name + " must be an array of the enum values");
      case STRING_ARRAY ->
          require(node, isStringArray(node), name + " must be an array of strings");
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
          name + OUT_OF_RANGE);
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

  private static boolean isStringArray(JsonNode node) {
    return node.isArray()
        && StreamSupport.stream(node.spliterator(), false).allMatch(JsonNode::isString);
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
   * @param owner the record type
   * @param component the component
   * @param constructorParameter the canonical constructor's parameter for the component
   * @param binding the binding mapper
   * @param text resolves placeholders in {@code @ClewParam} titles and descriptions
   */
  private record Component(
      Class<?> owner,
      RecordComponent component,
      Optional<Parameter> constructorParameter,
      ObjectMapper binding,
      AnnotationText text) {

    /** The start of every message that rejects this component. */
    String rejected() {
      return owner.getName()
          + " cannot be elicited: "
          + component.getName()
          + " is "
          + component.getGenericType().getTypeName();
    }

    /**
     * Whether the component may be left out, by the rule tool parameters follow: an {@code
     * Optional} of any kind, or a non-primitive with a known {@code @Nullable}.
     */
    boolean nullable() {
      Class<?> raw = component.getType();
      if (Nullability.isOptional(raw)) {
        return true;
      }
      return !raw.isPrimitive()
          && (Nullability.isNullable(component.getAnnotatedType())
              || constructorParameter.map(Nullability::carriesNullable).orElse(false));
    }

    /** The places an annotation of this component may have been propagated to. */
    private List<AnnotatedElement> carriers() {
      List<AnnotatedElement> carriers = new ArrayList<>();
      for (Field field : owner.getDeclaredFields()) {
        if (field.getName().equals(component.getName())) {
          carriers.add(field);
        }
      }
      Method accessor = component.getAccessor();
      carriers.add(accessor);
      constructorParameter.ifPresent(carriers::add);
      return carriers;
    }

    Property property(String name) {
      Type declared = component.getGenericType();
      boolean required = !nullable();
      if (declared instanceof ParameterizedType parameterized
          && parameterized.getRawType() == Optional.class) {
        return property(name, required, parameterized.getActualTypeArguments()[0]);
      }
      return property(name, required, declared);
    }

    /**
     * The keywords of this component besides its type: what the Jakarta Validation and Swagger
     * annotations on it say (the mapping tool schemas use), then {@code @ClewParam}'s title and
     * description, limited to the form's vocabulary. A default that is not a value of the field's
     * kind is left out.
     */
    private ObjectNode keywords(Kind kind, List<String> values, String format) {
      ObjectNode annotated = NODES.objectNode();
      annotated.put(TYPE, typeName(kind));
      for (AnnotatedElement carrier : carriers()) {
        AnnotationModules.applyTo(carrier, annotated, binding);
      }
      constructorParameter
          .map(parameter -> parameter.getAnnotation(ClewParam.class))
          .ifPresent(clew -> {
            putText(annotated, TITLE, resolved(TITLE, clew.title()));
            putText(annotated, DESCRIPTION, resolved(DESCRIPTION, clew.description()));
          });
      if (format != null) {
        annotated.put(FORMAT, format);
      }
      ObjectNode kept = NODES.objectNode();
      for (String keyword : VOCABULARY.get(kind)) {
        JsonNode value = annotated.get(keyword);
        if (value != null && allowed(kind, keyword, value, values)) {
          kept.set(keyword, value);
        }
      }
      requireSatisfiable(kept);
      return kept;
    }

    /** Rejects a form field whose minimum is above its maximum: no answer could satisfy it. */
    private void requireSatisfiable(ObjectNode kept) {
      for (List<String> bounds :
          List.of(
              List.of(MIN_LENGTH, MAX_LENGTH),
              List.of(MINIMUM, MAXIMUM),
              List.of(MIN_ITEMS, MAX_ITEMS))) {
        JsonNode low = kept.get(bounds.get(0));
        JsonNode high = kept.get(bounds.get(1));
        if (low != null && high != null && low.decimalValue().compareTo(high.decimalValue()) > 0) {
          throw new IllegalArgumentException(
              rejected() + "; its " + bounds.get(0) + " is above its " + bounds.get(1));
        }
      }
    }

    /** A {@code @ClewParam} text with its placeholders resolved, as tool descriptions are. */
    private String resolved(String attribute, String raw) {
      return AnnotationText.resolve(
          text,
          owner.getName(),
          "@ClewParam %s of component '%s'".formatted(attribute, component.getName()),
          raw);
    }

    private static void putText(ObjectNode node, String keyword, String text) {
      if (!text.isEmpty()) {
        node.put(keyword, text);
      }
    }

    private static boolean allowed(Kind kind, String keyword, JsonNode value, List<String> values) {
      return switch (keyword) {
        case DEFAULT -> defaultAllowed(kind, value, values);
        case FORMAT -> value.isString() && FORM_FORMATS.contains(value.stringValue());
        case TITLE, DESCRIPTION -> value.isString();
        default -> value.isNumber();
      };
    }

    /** Whether {@code value} is a default of the field's kind. */
    private static boolean defaultAllowed(Kind kind, JsonNode value, List<String> values) {
      return switch (kind) {
        case STRING -> value.isString();
        case BOOLEAN -> value.isBoolean();
        case INTEGER -> value.isIntegralNumber();
        case NUMBER -> value.isNumber();
        case ENUM -> value.isString() && values.contains(value.stringValue());
        case ENUM_ARRAY, STRING_ARRAY -> false;
      };
    }

    private Property make(
        String name,
        boolean required,
        Kind kind,
        List<String> values,
        Predicate<JsonNode> inRange,
        String format) {
      return new Property(
          name,
          component.getName(),
          component.getGenericType().getTypeName(),
          kind == Kind.STRING_ARRAY || (kind == Kind.STRING && format == null),
          kind,
          required,
          values,
          inRange,
          keywords(kind, values, format),
          false);
    }

    private Property property(String name, boolean required, Type valueType) {
      if (valueType instanceof Class<?> raw) {
        return scalar(name, required, raw);
      }
      if (valueType instanceof ParameterizedType parameterized
          && COLLECTIONS.contains(parameterized.getRawType())
          && parameterized.getActualTypeArguments()[0] instanceof Class<?> element) {
        if (element.isEnum()) {
          return make(name, required, Kind.ENUM_ARRAY, enumValues(element), ANY, null);
        }
        if (element == String.class) {
          Property strings = make(name, required, Kind.STRING_ARRAY, List.of(), ANY, null);
          return parameterized.getRawType() == Set.class ? strings.asSet() : strings;
        }
      }
      throw new IllegalArgumentException(rejected() + RULE);
    }

    private Property scalar(String name, boolean required, Class<?> raw) {
      if (raw == String.class || FORMATS.containsKey(raw)) {
        return make(name, required, Kind.STRING, List.of(), ANY, FORMATS.get(raw));
      }
      if (BOOLEANS.contains(raw)) {
        return make(name, required, Kind.BOOLEAN, List.of(), ANY, null);
      }
      if (INTEGERS.containsKey(raw)) {
        return make(name, required, Kind.INTEGER, List.of(), INTEGERS.get(raw), null);
      }
      if (NUMBERS.containsKey(raw)) {
        return make(name, required, Kind.NUMBER, List.of(), NUMBERS.get(raw), null);
      }
      if (raw.isEnum()) {
        return make(name, required, Kind.ENUM, enumValues(raw), ANY, null);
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

  private ObjectNode schema(List<Property> properties, ElicitOptions options) {
    ObjectNode root = NODES.objectNode();
    root.put(TYPE, OBJECT);
    ObjectNode members = root.putObject(PROPERTIES);
    ArrayNode required = NODES.arrayNode();
    for (Property property : properties) {
      members.set(property.name(), propertySchema(property, options));
      if (property.required()) {
        required.add(property.name());
      }
    }
    if (!required.isEmpty()) {
      root.set("required", required);
    }
    return root;
  }

  /** The keywords that do not go with a list of choices, which fix the values on offer. */
  private static final List<String> NOT_WITH_CHOICES = List.of(MIN_LENGTH, MAX_LENGTH, FORMAT);

  /**
   * The property's schema: its type, then its keywords, with the choices and default of {@code
   * options} merged in.
   */
  private ObjectNode propertySchema(Property property, ElicitOptions options) {
    List<Choice> choices = options.choices().get(property.component());
    if (choices != null) {
      requireChoosable(property, choices);
    }
    JsonNode given =
        options.defaults().containsKey(property.component())
            ? defaultNode(property, options.defaults().get(property.component()), choices)
            : null;
    ObjectNode node =
        switch (property.kind()) {
          case ENUM_ARRAY -> array(enumSchema(property.values()));
          case STRING_ARRAY ->
              choices == null ? typed(ARRAY) : array(choiceSchema("anyOf", choices));
          case ENUM -> enumSchema(property.values());
          case STRING -> choices == null ? typed(STRING) : choiceSchema("oneOf", choices);
          default -> typed(typeName(property.kind()));
        };
    node.setAll(property.keywords());
    if (choices != null) {
      node.remove(NOT_WITH_CHOICES);
      keepDefaultIfChoice(node, choices);
    }
    if (given != null) {
      node.set(DEFAULT, given);
    }
    return node;
  }

  /** A static default that is not among the choices would make the form offer a wrong answer. */
  private static void keepDefaultIfChoice(ObjectNode node, List<Choice> choices) {
    JsonNode statik = node.get(DEFAULT);
    if (statik != null
        && choices.stream()
            .noneMatch(c -> statik.isString() && c.value().equals(statik.stringValue()))) {
      node.remove(DEFAULT);
    }
  }

  private static ObjectNode array(ObjectNode items) {
    ObjectNode array = typed(ARRAY);
    array.set(ITEMS, items);
    return array;
  }

  /** A string schema that lists its alternatives as {@code const} with a {@code title}. */
  private static ObjectNode choiceSchema(String keyword, List<Choice> choices) {
    ObjectNode node = keyword.equals("oneOf") ? typed(STRING) : NODES.objectNode();
    ArrayNode alternatives = node.putArray(keyword);
    for (Choice choice : choices) {
      alternatives.addObject().put(CONST, choice.value()).put(TITLE, choice.title());
    }
    return node;
  }

  private void requireChoosable(Property property, List<Choice> choices) {
    String where = type.getName() + "." + property.component() + ": ";
    if (!property.choosable()) {
      throw new IllegalArgumentException(
          where
              + "choices need a String, List<String> or Set<String> component, but it is "
              + property.declared());
    }
    if (choices.isEmpty()) {
      throw new IllegalArgumentException(where + "choices need at least one choice");
    }
    if (choices.stream().map(Choice::value).distinct().count() != choices.size()) {
      throw new IllegalArgumentException(where + "choices need distinct values");
    }
  }

  /**
   * The default as the application's mapper writes it, checked as an answer is: the JSON type, the
   * range, and the enum values, then the choices.
   */
  private JsonNode defaultNode(Property property, Object value, List<Choice> choices) {
    String where = type.getName() + "." + property.component() + ": the default ";
    JsonNode node;
    try {
      node = binding.valueToTree(value);
      node = checked(property, node);
    } catch (JacksonException e) {
      throw new IllegalArgumentException(where + "cannot be written by the binding mapper", e);
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException(
          where + "does not fit " + property.declared() + ": " + e.getMessage(), e);
    }
    if (choices != null && !withinChoices(node, choices)) {
      throw new IllegalArgumentException(where + "is not one of the choices");
    }
    requireWithinBounds(property, node, where);
    return node;
  }

  /** A default must pass the full schema too: the bounds the form cannot show hold for it. */
  private void requireWithinBounds(Property property, JsonNode node, String where) {
    ObjectNode alone = NODES.objectNode();
    alone.set(property.name(), node);
    String prefix = "/" + property.name().replace("~", "~0").replace("/", "~1");
    List<SchemaViolation> broken =
        full.validate(alone).stream()
            .filter(v -> v.pointer().equals(prefix) || v.pointer().startsWith(prefix + "/"))
            .toList();
    if (!broken.isEmpty()) {
      throw new IllegalArgumentException(
          where + "breaks the component's constraints: " + SchemaValidator.describe(broken));
    }
  }

  private static boolean withinChoices(JsonNode node, List<Choice> choices) {
    Set<String> values = new LinkedHashSet<>();
    choices.forEach(choice -> values.add(choice.value()));
    if (node.isArray()) {
      return StreamSupport.stream(node.spliterator(), false)
          .allMatch(element -> values.contains(element.stringValue()));
    }
    return values.contains(node.stringValue());
  }

  private static String typeName(Kind kind) {
    return switch (kind) {
      case STRING, ENUM -> STRING;
      case BOOLEAN -> BOOLEAN;
      case INTEGER -> INTEGER;
      case NUMBER -> NUMBER;
      case ENUM_ARRAY, STRING_ARRAY -> ARRAY;
    };
  }

  private static ObjectNode typed(String type) {
    return NODES.objectNode().put(TYPE, type);
  }

  private static ObjectNode enumSchema(List<String> values) {
    ObjectNode node = typed(STRING);
    ArrayNode array = node.putArray(ENUM);
    values.forEach(array::add);
    return node;
  }
}
