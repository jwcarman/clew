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
import java.util.HashSet;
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
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.jwcarman.clew.engine.handler.AnnotationText;
import org.jwcarman.clew.engine.handler.Nullability;
import org.jwcarman.clew.engine.handler.internal.BindingIntrospection;
import org.jwcarman.clew.engine.internal.AnnotationModules;
import org.jwcarman.clew.engine.tool.ToolSchemaGenerator;
import org.jwcarman.methodical.schema.validation.SchemaValidator;
import org.jwcarman.methodical.schema.validation.SchemaViolation;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.introspect.BeanPropertyDefinition;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * The flat shape of a record that {@code ctx.elicit} asks the client to fill in: the {@code
 * requestedSchema} sent to the client, and the reading of the accepted content back into the
 * record.
 *
 * <p>The record's components must be {@code String}, a {@link URI} or a date type ({@link
 * LocalDate}, {@link OffsetDateTime}, {@link ZonedDateTime} or {@link Instant}, all strings in the
 * form), {@code boolean}, an integer type ({@code int}, {@code long}, {@code short}, {@code byte},
 * their wrappers or {@link BigInteger}), a number type ({@code double}, {@code float}, their
 * wrappers or {@link BigDecimal}), an enum, a {@code List} or {@code Set} of an enum, a {@code
 * List} or {@code Set} of strings given choices, or an {@link Optional} of one of these ({@code
 * OptionalInt}, {@code OptionalLong} and {@code OptionalDouble} too). A component is required
 * unless tool parameters would be optional too: it is an {@code Optional}, or a non-primitive with
 * a known {@code @Nullable} (see {@link Nullability}).
 *
 * <p>The form carries only the vocabulary the MCP elicitation form allows. A component's {@code
 * title} and {@code description} come from its Swagger {@code @Schema}, placeholders resolved; its
 * bounds ({@code minLength}, {@code maxLength}, {@code minimum}, {@code maximum}, and {@code
 * minItems} and {@code maxItems} of a multi-select) and {@code default} come from the same Jakarta
 * Validation and Swagger annotations that shape tool schemas, through {@link AnnotationModules}, so
 * one annotation gives a tool argument and a form field the same keywords. {@code format} is {@code
 * email} for {@code @Email}, {@code uri} for a {@link URI} (which the answer must supply absolute),
 * {@code date} for a {@link LocalDate} and {@code date-time} for the other date types. An enum
 * offers its constants as titled choices ({@code oneOf}, or {@code anyOf} items in a multi-select),
 * each titled by the Swagger {@code @Schema(title)} on the constant, or by the constant's name.
 *
 * <p>An answer is validated once, against one schema: the full schema a tool parameter of the type
 * would get, with the form's choices, formats and defaults merged into each property. So the
 * keywords the form cannot show (a {@code pattern}, an exclusive bound) are still enforced, and so
 * are the choices offered in this call. Only the schema's properties are then given to the
 * application's binding mapper, which builds the record, as it does for tool arguments; a value the
 * mapper refuses (an integer too large for an {@code int}, say) is rejected like any other invalid
 * answer. Extra keys are ignored whatever the mapper's unknown-property setting. An integer the
 * client writes as a decimal ({@code 3.0}) arrives as a double, as the wire parses it, so one above
 * 2^53 has already lost precision when it is read; an integer written as an integer stays exact.
 *
 * <p>What the client fills in is the user's data, so the application's binding mapper decides it:
 * its own introspection of the record (through {@link BindingIntrospection}, which tool schemas use
 * too) names the properties, so a naming strategy, {@code @JsonProperty} and {@code @JsonIgnore}
 * all agree with binding. A component the mapper drops when reading ({@code @JsonIgnore}, read-only
 * access, class-level {@code @JsonIgnoreProperties} or {@code @JsonIncludeProperties},
 * config-override ignorals, from the record or a mixin) is not asked for, so it must be an {@code
 * Optional}. The schema nodes themselves are clew's wire, built from plain JSON nodes.
 *
 * <p>The form with no {@link ElicitationOptions} is built once; one with options is built for its
 * call.
 */
final class ElicitationShape {

  private static final String RULE =
      "; elicit a record whose components are String, URI, LocalDate, OffsetDateTime,"
          + " ZonedDateTime, Instant, boolean, an integer or number type, an enum, a List or Set of"
          + " an enum, a List or Set of String given choices, or an Optional of one of these";

  private static final String ONE_OF = "oneOf";
  private static final String ANY_OF = "anyOf";

  private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

  private static final Set<Class<?>> INTEGER_TYPES =
      Set.of(
          byte.class,
          Byte.class,
          short.class,
          Short.class,
          int.class,
          Integer.class,
          OptionalInt.class,
          long.class,
          Long.class,
          OptionalLong.class,
          BigInteger.class);

  private static final Set<Class<?>> NUMBER_TYPES =
      Set.of(
          float.class,
          Float.class,
          double.class,
          Double.class,
          OptionalDouble.class,
          BigDecimal.class);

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

  /** The keywords that do not go with a list of choices, which fix the values on offer. */
  private static final List<String> NOT_WITH_CHOICES = List.of(MIN_LENGTH, MAX_LENGTH, FORMAT);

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
   * One choice a form offers.
   *
   * @param value the value the answer carries, as the binding mapper writes it
   * @param title the text the form shows
   */
  private record Offered(String value, String title) {}

  /**
   * One record component as a schema property.
   *
   * @param name the property name, as the binding mapper names it
   * @param component the record component's name, which {@link ElicitationOptions} use
   * @param declared the component's declared type
   * @param choosable whether {@link ElicitationOptions} may give it choices: a plain {@code
   *     String}, an enum, or a {@code List} or {@code Set} of strings or of an enum
   * @param kind the schema type
   * @param required whether the component is not an {@code Optional}
   * @param values the enum values, as the binding mapper writes them; empty unless an enum kind
   * @param offered the choices the type itself offers: an enum's titled constants; otherwise empty
   * @param keywords the form keywords besides the type (title, description, bounds, format,
   *     default), already limited to the form's vocabulary
   */
  private record Property(
      String name,
      String component,
      Type declared,
      boolean choosable,
      Kind kind,
      boolean required,
      List<String> values,
      List<Offered> offered,
      ObjectNode keywords) {

    /** Whether this is an enum or a multi-select of an enum. */
    boolean isEnum() {
      return kind == Kind.ENUM || kind == Kind.ENUM_ARRAY;
    }
  }

  /**
   * A form as one round asks for it: the schema sent, with the validator of the full schema it is
   * merged into.
   */
  record Form(ObjectNode schema, SchemaValidator validator) {

    /** A copy of the {@code requestedSchema}; changing it changes nothing here. */
    ObjectNode requestedSchema() {
      return schema.deepCopy();
    }
  }

  private final Class<?> type;
  private final ObjectMapper binding;
  private final List<Property> properties;
  private final ObjectNode full;
  private final ObjectNode identity;
  private final Form plain;

  private ElicitationShape(
      Class<?> type, ObjectMapper binding, List<Property> properties, ObjectNode full) {
    this.type = type;
    this.binding = binding;
    this.properties = properties;
    this.full = full;
    this.identity = schema(offeredBy(ElicitationOptions.none()));
    boolean needsChoices = properties.stream().anyMatch(p -> p.kind() == Kind.STRING_ARRAY);
    this.plain = needsChoices ? null : compile(ElicitationOptions.none());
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
   * The shape of {@code type}, with {@code @Schema} titles and descriptions resolved by {@code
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
    return new ElicitationShape(
        type, binding, List.copyOf(properties), generator.argumentSchema(type));
  }

  /**
   * The canonical constructor's parameter for a component, where a parameter-only annotation, such
   * as a declaration {@code @Nullable}, sits.
   */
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
    return requestedSchema(ElicitationOptions.none());
  }

  /**
   * A copy of the {@code requestedSchema} with {@code options} merged in; changing it changes
   * nothing here.
   *
   * @throws IllegalArgumentException naming the record and component, if the options name a
   *     component the record does not have, put choices on one that cannot have them, give a
   *     default that does not fit, or leave a {@code List<String>} component without choices
   */
  ObjectNode requestedSchema(ElicitationOptions options) {
    return form(options).requestedSchema();
  }

  /**
   * The schema of the type as it is without options: what identifies an elicit in the journal, so
   * that options may change between rounds. It is not necessarily askable (a {@code List<String>}
   * has no items until it has choices).
   */
  ObjectNode identitySchema() {
    return identity.deepCopy();
  }

  /**
   * Reads accepted content into the record with the binding mapper.
   *
   * @throws IllegalArgumentException if the content is not an object, breaks the schema (a missing
   *     required property, a wrong JSON type, a bound, a format or an enum value), or the binding
   *     mapper cannot build the record from it (a value out of its Java range, or the record's own
   *     checks); no message echoes client values
   */
  Object read(JsonNode content) {
    return read(content, ElicitationOptions.none());
  }

  /**
   * Reads accepted content as {@link #read(JsonNode)} does, also holding it to the choices of
   * {@code options}: a value outside them is rejected like any other violation.
   *
   * @throws IllegalArgumentException as {@link #read(JsonNode)}, and as {@link
   *     #requestedSchema(ElicitationOptions)} for options that do not fit
   */
  Object read(JsonNode content, ElicitationOptions options) {
    return read(content, form(options));
  }

  /**
   * Reads accepted content as {@link #read(JsonNode)} does, holding it to the choices of {@code
   * form}.
   *
   * @throws IllegalArgumentException as {@link #read(JsonNode)}
   */
  Object read(JsonNode content, Form form) {
    if (content == null || !content.isObject()) {
      throw new IllegalArgumentException("The elicited content must be an object");
    }
    ObjectNode filtered = NODES.objectNode();
    for (Property property : properties) {
      JsonNode node = content.get(property.name());
      if (node != null) {
        filtered.set(property.name(), node);
      }
    }
    List<SchemaViolation> violations = form.validator().validate(filtered);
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

  /**
   * The form with no options as built once, or the form of {@code options}, built now.
   *
   * @throws IllegalArgumentException as {@link #requestedSchema(ElicitationOptions)}
   */
  Form form(ElicitationOptions options) {
    Objects.requireNonNull(options, "options");
    return plain != null && options.isEmpty() ? plain : compile(options);
  }

  /**
   * The form of {@code options}: the schema sent, with its choices and defaults, and the validator
   * of the full schema with that form merged in.
   */
  private Form compile(ElicitationOptions options) {
    requireKnownComponents(options);
    Map<String, List<Offered>> offered = offeredBy(options);
    requireChoicesWhereNeeded(offered);
    ObjectNode sent = schema(offered);
    SchemaValidator validator = SchemaValidator.compile(merged(sent));
    ObjectNode members = (ObjectNode) sent.get(PROPERTIES);
    for (Property property : properties) {
      Object value = options.defaults().get(property.component());
      if (value != null) {
        ObjectNode member = (ObjectNode) members.get(property.name());
        member.set(
            DEFAULT, defaultNode(property, value, offered.get(property.component()), validator));
      }
    }
    return new Form(sent, validator);
  }

  /**
   * The full schema of the type with each property of the sent form merged into it: the form's
   * choices and its {@code uri} format hold for the answer, as do the full schema's own keywords.
   */
  private JsonNode merged(ObjectNode sent) {
    ObjectNode merged = full.deepCopy();
    ObjectNode members =
        merged.get(PROPERTIES) instanceof ObjectNode existing
            ? existing
            : merged.putObject(PROPERTIES);
    sent.get(PROPERTIES)
        .properties()
        .forEach(member -> {
          if (members.get(member.getKey()) instanceof ObjectNode property) {
            property.setAll((ObjectNode) member.getValue().deepCopy());
          } else {
            members.set(member.getKey(), member.getValue().deepCopy());
          }
        });
    return merged;
  }

  /** The choices each component offers under {@code options}, by component name. */
  private Map<String, List<Offered>> offeredBy(ElicitationOptions options) {
    Map<String, List<Offered>> offered = new LinkedHashMap<>();
    for (Property property : properties) {
      List<ElicitationOptions.Choice> given = options.choices().get(property.component());
      offered.put(
          property.component(), given == null ? property.offered() : offered(property, given));
    }
    return offered;
  }

  /** The choices given for {@code property}, each value written by the binding mapper. */
  private List<Offered> offered(Property property, List<ElicitationOptions.Choice> given) {
    String where = where(property);
    if (!property.choosable()) {
      throw new IllegalArgumentException(
          where
              + "choices need a String, an enum, or a List or Set of String or of an enum, but it"
              + " is "
              + property.declared().getTypeName());
    }
    if (given.isEmpty()) {
      throw new IllegalArgumentException(where + "choices need at least one choice");
    }
    List<Offered> offered = new ArrayList<>(given.size());
    Set<String> seen = new HashSet<>();
    for (ElicitationOptions.Choice choice : given) {
      String value = choiceValue(property, choice.value(), where);
      if (!seen.add(value)) {
        throw new IllegalArgumentException(where + "choices need distinct values");
      }
      offered.add(new Offered(value, choice.title() == null ? value : choice.title()));
    }
    return List.copyOf(offered);
  }

  /** A choice's value as the binding mapper writes it, which must be a string. */
  private String choiceValue(Property property, Object value, String where) {
    JsonNode written;
    try {
      written = binding.valueToTree(value);
    } catch (JacksonException e) {
      throw new IllegalArgumentException(
          where + "a choice cannot be written by the binding mapper", e);
    }
    if (!written.isString()) {
      throw new IllegalArgumentException(
          where + "a choice must be written as a string, such as a String or an enum constant");
    }
    if (property.isEnum() && !property.values().contains(written.stringValue())) {
      throw new IllegalArgumentException(where + "a choice is not one of the enum's values");
    }
    return written.stringValue();
  }

  /** The start of a message about one component of the record. */
  private String where(Property property) {
    return type.getName() + "." + property.component() + ": ";
  }

  /** A list of strings has no form without choices to pick from. */
  private void requireChoicesWhereNeeded(Map<String, List<Offered>> offered) {
    for (Property property : properties) {
      if (property.kind() == Kind.STRING_ARRAY && offered.get(property.component()).isEmpty()) {
        throw new IllegalArgumentException(
            where(property)
                + "a "
                + property.declared().getTypeName()
                + " is asked for only with choices; pass form.choose(\""
                + property.component()
                + "\", ...)");
      }
    }
  }

  private void requireKnownComponents(ElicitationOptions options) {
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
   * The default as the binding mapper writes it, checked as an answer is: against the choices,
   * against the merged schema, and read back into the component's type by the binding mapper.
   */
  private JsonNode defaultNode(
      Property property, Object value, List<Offered> offered, SchemaValidator validator) {
    String where = where(property) + "the default ";
    JsonNode node;
    try {
      node = binding.valueToTree(value);
    } catch (JacksonException e) {
      throw new IllegalArgumentException(where + "cannot be written by the binding mapper", e);
    }
    if (!offered.isEmpty() && !withinChoices(node, offered)) {
      throw new IllegalArgumentException(where + "is not one of the choices");
    }
    ObjectNode alone = NODES.objectNode();
    alone.set(property.name(), node);
    String pointer = "/" + property.name().replace("~", "~0").replace("/", "~1");
    // A violation at the root is about this lone value, such as a number out of range.
    List<SchemaViolation> broken =
        validator.validate(alone).stream()
            .filter(v ->
                v.pointer().isEmpty()
                    || v.pointer().equals(pointer)
                    || v.pointer().startsWith(pointer + "/"))
            .toList();
    if (!broken.isEmpty()) {
      throw new IllegalArgumentException(
          where
              + "breaks the type or constraints of "
              + property.declared().getTypeName()
              + ": "
              + SchemaValidator.describe(broken));
    }
    // The schema knows no Java range: the mapper must read the default back as the component.
    try {
      binding.treeToValue(node, binding.getTypeFactory().constructType(property.declared()));
    } catch (JacksonException e) {
      throw new IllegalArgumentException(
          where + "does not fit " + property.declared().getTypeName(), e);
    }
    return node;
  }

  private static boolean withinChoices(JsonNode node, List<Offered> offered) {
    Set<String> values = new HashSet<>();
    offered.forEach(choice -> values.add(choice.value()));
    if (node.isArray()) {
      return StreamSupport.stream(node.spliterator(), false)
          .allMatch(element -> element.isString() && values.contains(element.stringValue()));
    }
    return node.isString() && values.contains(node.stringValue());
  }

  private ObjectNode schema(Map<String, List<Offered>> offered) {
    ObjectNode root = NODES.objectNode();
    root.put(TYPE, OBJECT);
    ObjectNode members = root.putObject(PROPERTIES);
    ArrayNode required = NODES.arrayNode();
    for (Property property : properties) {
      members.set(property.name(), propertySchema(property, offered.get(property.component())));
      if (property.required()) {
        required.add(property.name());
      }
    }
    if (!required.isEmpty()) {
      root.set("required", required);
    }
    return root;
  }

  /** The property's schema: its type, its choices if it has any, then its keywords. */
  private static ObjectNode propertySchema(Property property, List<Offered> offered) {
    ObjectNode node =
        switch (property.kind()) {
          case ENUM_ARRAY, STRING_ARRAY ->
              offered.isEmpty() ? typed(ARRAY) : array(choiceSchema(ANY_OF, offered));
          case ENUM, STRING -> offered.isEmpty() ? typed(STRING) : choiceSchema(ONE_OF, offered);
          default -> typed(typeName(property.kind()));
        };
    node.setAll(property.keywords());
    if (!offered.isEmpty()) {
      node.remove(NOT_WITH_CHOICES);
      keepDefaultIfChoice(node, offered);
    }
    return node;
  }

  /** A static default that is not among the choices would make the form offer a wrong answer. */
  private static void keepDefaultIfChoice(ObjectNode node, List<Offered> offered) {
    JsonNode statik = node.get(DEFAULT);
    if (statik != null && !withinChoices(statik, offered)) {
      node.remove(DEFAULT);
    }
  }

  private static ObjectNode array(ObjectNode items) {
    ObjectNode array = typed(ARRAY);
    array.set(ITEMS, items);
    return array;
  }

  /** A schema that lists its alternatives as {@code const} with a {@code title}. */
  private static ObjectNode choiceSchema(String keyword, List<Offered> offered) {
    ObjectNode node = keyword.equals(ONE_OF) ? typed(STRING) : NODES.objectNode();
    ArrayNode alternatives = node.putArray(keyword);
    for (Offered choice : offered) {
      alternatives.addObject().put(CONST, choice.value()).put(TITLE, choice.title());
    }
    return node;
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

  /**
   * A record component being resolved into a {@link Property}.
   *
   * @param owner the record type
   * @param component the component
   * @param constructorParameter the canonical constructor's parameter for the component
   * @param binding the binding mapper
   * @param text resolves placeholders in {@code @Schema} titles and descriptions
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
     * annotations on it say (the mapping tool schemas use), with the placeholders in its
     * {@code @Schema} title and description resolved, limited to the form's vocabulary. A default
     * that is not a value of the field's kind is left out.
     */
    private ObjectNode keywords(Kind kind, List<String> values, String format) {
      ObjectNode annotated = NODES.objectNode();
      annotated.put(TYPE, typeName(kind));
      for (AnnotatedElement carrier : carriers()) {
        AnnotationModules.applyTo(carrier, annotated, binding);
      }
      resolveText(annotated, TITLE);
      resolveText(annotated, DESCRIPTION);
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

    /** Resolves the placeholders in a {@code @Schema} text, as tool descriptions are. */
    private void resolveText(ObjectNode annotated, String keyword) {
      JsonNode raw = annotated.get(keyword);
      if (raw != null && raw.isString()) {
        annotated.put(
            keyword,
            AnnotationText.resolve(
                text,
                owner.getName(),
                "@Schema %s of component '%s'".formatted(keyword, component.getName()),
                raw.asString()));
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

    private Property make(String name, boolean required, Kind kind, String format) {
      return make(name, required, kind, List.of(), format);
    }

    private Property make(
        String name, boolean required, Kind kind, List<Offered> constants, String format) {
      List<String> values = constants.stream().map(Offered::value).toList();
      boolean choosable =
          switch (kind) {
            case STRING -> format == null;
            case ENUM, ENUM_ARRAY, STRING_ARRAY -> true;
            case BOOLEAN, INTEGER, NUMBER -> false;
          };
      return new Property(
          name,
          component.getName(),
          component.getGenericType(),
          choosable,
          kind,
          required,
          values,
          constants,
          keywords(kind, values, format));
    }

    private Property property(String name, boolean required, Type valueType) {
      if (valueType instanceof Class<?> raw) {
        return scalar(name, required, raw);
      }
      if (valueType instanceof ParameterizedType parameterized
          && COLLECTIONS.contains(parameterized.getRawType())
          && parameterized.getActualTypeArguments()[0] instanceof Class<?> element) {
        if (element.isEnum()) {
          return make(name, required, Kind.ENUM_ARRAY, constants(element), null);
        }
        if (element == String.class) {
          return make(name, required, Kind.STRING_ARRAY, null);
        }
      }
      throw new IllegalArgumentException(rejected() + RULE);
    }

    private Property scalar(String name, boolean required, Class<?> raw) {
      if (raw == String.class || FORMATS.containsKey(raw)) {
        return make(name, required, Kind.STRING, FORMATS.get(raw));
      }
      if (BOOLEANS.contains(raw)) {
        return make(name, required, Kind.BOOLEAN, null);
      }
      if (INTEGER_TYPES.contains(raw)) {
        return make(name, required, Kind.INTEGER, null);
      }
      if (NUMBER_TYPES.contains(raw)) {
        return make(name, required, Kind.NUMBER, null);
      }
      if (raw.isEnum()) {
        return make(name, required, Kind.ENUM, constants(raw), null);
      }
      throw new IllegalArgumentException(rejected() + RULE);
    }

    /**
     * The constants as titled choices. Each is valued as the binding mapper writes it, which must
     * be a string the mapper reads back as the same constant, and titled by the Swagger
     * {@code @Schema(title)} on the constant, or by its name.
     */
    private List<Offered> constants(Class<?> enumType) {
      Object[] constants = enumType.getEnumConstants();
      if (constants.length == 0) {
        throw new IllegalArgumentException(rejected() + "; the enum has no constants");
      }
      List<Offered> offered = new ArrayList<>(constants.length);
      for (Object constant : constants) {
        JsonNode written = binding.valueToTree(constant);
        if (!written.isString()) {
          throw new IllegalArgumentException(
              rejected() + "; the binding mapper must write its constants as strings");
        }
        requireReadsBack(written, enumType, constant);
        offered.add(new Offered(written.stringValue(), title(enumType, (Enum<?>) constant)));
      }
      return List.copyOf(offered);
    }

    /** The Swagger {@code @Schema(title)} on the constant, or its name. */
    private String title(Class<?> enumType, Enum<?> constant) {
      ObjectNode annotated = NODES.objectNode();
      try {
        AnnotationModules.applyTo(enumType.getField(constant.name()), annotated, binding);
      } catch (NoSuchFieldException e) {
        throw new IllegalStateException(enumType.getName() + "." + constant.name(), e);
      }
      JsonNode title = annotated.get(TITLE);
      return title != null && title.isString()
          ? AnnotationText.resolve(
              text,
              enumType.getName(),
              "@Schema title of constant '%s'".formatted(constant.name()),
              title.stringValue())
          : constant.name();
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
}
