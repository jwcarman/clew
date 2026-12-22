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

import com.github.victools.jsonschema.generator.CustomDefinition;
import com.github.victools.jsonschema.generator.FieldScope;
import com.github.victools.jsonschema.generator.MethodScope;
import com.github.victools.jsonschema.generator.Option;
import com.github.victools.jsonschema.generator.OptionPreset;
import com.github.victools.jsonschema.generator.SchemaBuilder;
import com.github.victools.jsonschema.generator.SchemaGenerationContext;
import com.github.victools.jsonschema.generator.SchemaGenerator;
import com.github.victools.jsonschema.generator.SchemaGeneratorConfigBuilder;
import com.github.victools.jsonschema.generator.SchemaVersion;
import com.github.victools.jsonschema.module.jackson.JacksonOption;
import com.github.victools.jsonschema.module.jackson.JacksonSchemaModule;
import io.swagger.v3.oas.annotations.media.Schema;
import java.lang.reflect.Parameter;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.math.BigInteger;
import java.net.URI;
import java.net.URL;
import java.time.Duration;
import java.time.LocalTime;
import java.time.MonthDay;
import java.time.Period;
import java.time.Year;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Predicate;
import org.jwcarman.clew.api.tool.ToolResult;
import org.jwcarman.clew.engine.handler.AnnotationText;
import org.jwcarman.clew.engine.handler.HandlerMethod;
import org.jwcarman.clew.engine.handler.HandlerParameter;
import org.jwcarman.clew.engine.handler.Nullability;
import org.jwcarman.clew.engine.handler.internal.BindingIntrospection;
import org.jwcarman.clew.engine.internal.AnnotationModules;
import org.jwcarman.clew.engine.internal.SchemaAnnotations;
import org.jwcarman.clew.engine.internal.UnsupportedAnnotationException;
import org.jwcarman.specular.TypeRef;
import tools.jackson.databind.BeanDescription;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.introspect.BeanPropertyDefinition;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Generates a tool's input and output JSON Schemas (draft 2020-12) from its {@link ToolSignature},
 * with shared and generic types described once under {@code $defs}.
 *
 * <p>The generator is built from the binding mapper, the one that reads the tool's arguments and
 * writes its structured results, so the schema names what binding accepts: each member's name is
 * the one that mapper's own bean introspection gives, so a {@code PropertyNamingStrategy}
 * configured on the mapper, {@code @JsonNaming} and {@code @JsonProperty} all agree with binding;
 * {@code @JsonIgnore} members are omitted, and enum constants follow their {@code @JsonProperty} or
 * {@code @JsonValue}.
 *
 * <p>Required: at every depth, a record component or bean property the binding mapper reads is
 * {@code required}, by its wire name, as a top-level parameter is. Opt out with an {@code Optional}
 * ({@code OptionalInt}, {@code OptionalLong} and {@code OptionalDouble} too), a {@code @Nullable}
 * (one of those {@link Nullability} knows, matched by type), on the field, getter, setter or
 * creator parameter as the mapper introspects them, so mixins count; nothing else opts out, and a
 * {@code @JsonProperty(isRequired)} or {@code @JsonProperty(required = true)} there is a startup
 * error, as a {@code @Schema(requiredMode)} is. A mixin must use a declaration annotation, since
 * Jackson does not merge a mixin's type-use annotations (a type-use {@code @Nullable} there is not
 * seen). A result's schema also leaves out of {@code required} what the mapper may omit: a property
 * is required there only when its effective {@code @JsonInclude} (mapper default, the class's
 * {@code @JsonInclude} overridden by the class's config override, the property type's config
 * override, then property) is {@code ALWAYS}, or it is a primitive under {@code NON_NULL}, {@code
 * NON_ABSENT} or {@code NON_EMPTY}. A bean property with a field initialiser is still required on
 * input.
 *
 * <p>Nullable: an {@code Optional} (of any kind) or {@code @Nullable} field that is not a primitive
 * may be read or written as {@code null}, so its schema admits {@code null} ({@code "type":
 * ["string", "null"]}, or a {@code -nullable} definition under {@code $defs}) in both the input and
 * the output schema; so does such a top-level parameter in the input schema ({@code "type": [<t>,
 * "null"]}, or {@code anyOf} its schema and {@code null}), unless it is mirrored into a header,
 * which cannot carry null. A known {@code @Nullable} on a primitive is a startup error.
 *
 * <p>Keywords: Swagger {@code @Schema} annotations, and Jakarta Validation constraints when that
 * jar is on the class path, add keywords (see {@link AnnotationModules}); a {@code Map}'s values
 * are described under {@code additionalProperties}. Every property of a tool's input needs a
 * description, which a model reads to know what to send; a record that is only elicited does not.
 * {@code OptionalInt} and {@code OptionalLong} are described as {@code integer}, {@code
 * OptionalDouble} as {@code number}. A {@code float}, {@code double}, {@code byte} or {@code long}
 * (and their wrappers and {@code Optional}s) is bounded by its range, so a value it would bind
 * wrongly (as an infinity, a negative byte, or {@link Long#MAX_VALUE}) is refused.
 *
 * <p>Known gaps, where the schema can disagree with binding: {@code @JsonUnwrapped} is not handled,
 * so an unwrapped child may get a wrong {@code required} set; a {@code @Nullable} on a type
 * argument or array element does not make the field optional; a custom serializer or deserializer
 * registered on the mapper is invisible to the generator, which still describes the Java type's
 * members; names come from the mapper's serialization introspection, so a property named
 * differently for reading than for writing (asymmetric {@code @JsonProperty} on a setter and a
 * getter, say) is advertised by its written name; enum constants are the values the mapper writes,
 * so a mapper that reads them differently (writing with {@code toString()} but reading names, say)
 * disagrees; and the {@code java.time} types are described as the mapper writes them by default, as
 * strings, not as the numbers a mapper writing dates as timestamps would use. In each case annotate
 * the type to match, or supply the schema with {@code @ClewTool(inputSchema)}.
 */
public final class ToolSchemaGenerator {

  private static final String DEFS = "$defs";
  private static final String REF = "$ref";
  private static final String TYPE = "type";
  private static final String TITLE = "title";
  private static final String DESCRIPTION = "description";
  private static final String NULL = "null";
  private static final String INTEGER = "integer";

  /** The keywords after which a schema's own {@code type} cannot simply be widened to null. */
  private static final List<String> CONSTRAINING =
      List.of(REF, "allOf", "anyOf", "oneOf", "enum", "const");

  private static final String STRING = "string";
  private static final String FORMAT = "format";

  /**
   * A number type's JSON type and the bounds within which it binds without loss, as keywords and
   * values in order. The bounds are clew's own schema keywords, so they are plain number nodes,
   * never written by the application's mapper.
   */
  private record Range(String type, List<Map.Entry<String, JsonNode>> bounds) {}

  private static final JsonNodeFactory NUMBERS = JsonNodeFactory.instance;
  private static final String MINIMUM = "minimum";
  private static final String MAXIMUM = "maximum";

  private static final Range FLOAT_RANGE =
      new Range(
          "number",
          List.of(
              Map.entry(MINIMUM, NUMBERS.numberNode(-Float.MAX_VALUE)),
              Map.entry(MAXIMUM, NUMBERS.numberNode(Float.MAX_VALUE))));
  private static final Range DOUBLE_RANGE =
      new Range(
          "number",
          List.of(
              Map.entry(MINIMUM, NUMBERS.numberNode(-Double.MAX_VALUE)),
              Map.entry(MAXIMUM, NUMBERS.numberNode(Double.MAX_VALUE))));
  private static final Range BYTE_RANGE =
      new Range(
          INTEGER,
          List.of(
              Map.entry(MINIMUM, NUMBERS.numberNode((int) Byte.MIN_VALUE)),
              Map.entry(MAXIMUM, NUMBERS.numberNode((int) Byte.MAX_VALUE))));

  /**
   * A {@code long} has only an exclusive maximum of 2^63: a long-valued {@code minimum} would make
   * the validator convert each argument to a long, which fails past the long range.
   */
  private static final Range LONG_RANGE =
      new Range(
          INTEGER,
          List.of(
              Map.entry(
                  "exclusiveMaximum",
                  NUMBERS.numberNode(BigInteger.ONE.shiftLeft(Long.SIZE - 1)))));

  /**
   * The number types the binding mapper would read wrongly beyond their range, rather than refuse:
   * a {@code float} or {@code double} reads a number past its largest finite value as an infinity,
   * a {@code byte} reads 128 to 255 as negative, and a {@code long} reads 2^63 written as a decimal
   * ({@code 9223372036854775808.0}) as {@link Long#MAX_VALUE}.
   */
  private static final Map<Class<?>, Range> RANGES =
      Map.of(
          float.class, FLOAT_RANGE,
          Float.class, FLOAT_RANGE,
          double.class, DOUBLE_RANGE,
          Double.class, DOUBLE_RANGE,
          OptionalDouble.class, DOUBLE_RANGE,
          byte.class, BYTE_RANGE,
          Byte.class, BYTE_RANGE,
          long.class, LONG_RANGE,
          Long.class, LONG_RANGE,
          OptionalLong.class, LONG_RANGE);

  /**
   * The types whose generator default disagrees with what the binding mapper writes and reads, with
   * the type (and format) that agrees: an {@code OptionalInt}, which the generator does not know; a
   * {@code byte[]} (base64) and {@code char[]}, which it writes as one string; a {@code LocalTime},
   * which has no offset, so is not an RFC 3339 {@code time}; a {@code Duration} or {@code Period},
   * which may be negative ({@code PT-1M}), so is not an RFC 3339 {@code duration}; a {@code URI},
   * which may be relative; and {@code URL}, {@code Locale}, {@code Year}, {@code YearMonth}, {@code
   * MonthDay} and {@code ZoneOffset}, which it writes as scalars. Each entry is the definition's
   * keywords and values, in pairs.
   */
  private static final Map<Class<?>, List<String>> FIXED_TYPES =
      Map.ofEntries(
          Map.entry(OptionalInt.class, List.of(TYPE, INTEGER)),
          Map.entry(byte[].class, List.of(TYPE, STRING, "contentEncoding", "base64")),
          Map.entry(char[].class, List.of(TYPE, STRING)),
          Map.entry(LocalTime.class, List.of(TYPE, STRING)),
          Map.entry(Duration.class, List.of(TYPE, STRING)),
          Map.entry(Period.class, List.of(TYPE, STRING)),
          Map.entry(URI.class, List.of(TYPE, STRING, FORMAT, "uri-reference")),
          Map.entry(URL.class, List.of(TYPE, STRING, FORMAT, "uri")),
          Map.entry(Locale.class, List.of(TYPE, STRING)),
          Map.entry(Year.class, List.of(TYPE, INTEGER)),
          Map.entry(YearMonth.class, List.of(TYPE, STRING)),
          Map.entry(MonthDay.class, List.of(TYPE, STRING)),
          Map.entry(ZoneOffset.class, List.of(TYPE, STRING)));

  private static final TypeRef<Object> OBJECT = TypeRef.of(Object.class);

  /** The property name SEP-2243 uses to mirror an argument into an {@code Mcp-Param-*} header. */
  public static final String X_MCP_HEADER = "x-mcp-header";

  /** The schema types SEP-2243 allows an {@code x-mcp-header} argument to have. */
  static final Set<String> HEADER_TYPES = Set.of(STRING, INTEGER, "boolean");

  private final ObjectMapper mapper;

  /** Resolves the placeholders in {@code @Schema} titles and descriptions. */
  private final AnnotationText text;

  /** Describes what the binding mapper reads: tool arguments. */
  private final SchemaGenerator inputGenerator;

  /** Describes what the binding mapper writes: structured results. */
  private final SchemaGenerator outputGenerator;

  /**
   * As {@link #inputGenerator}, but for a record that is only elicited, whose form is for a person,
   * so its components need no description.
   */
  private final SchemaGenerator argumentGenerator;

  /** Each class's property names when read, by field name, as the binding mapper sees them. */
  private final Map<Class<?>, Map<String, String>> readNames = new ConcurrentHashMap<>();

  /** Each class's property names when written, by field name, as the binding mapper sees them. */
  private final Map<Class<?>, Map<String, String>> writtenNames = new ConcurrentHashMap<>();

  /** Each class's fields whose properties the binding mapper drops when reading. */
  private final Map<Class<?>, Set<String>> droppedOnRead = new ConcurrentHashMap<>();

  /** Each class's fields whose properties the binding mapper drops when writing. */
  private final Map<Class<?>, Set<String>> droppedOnWrite = new ConcurrentHashMap<>();

  /**
   * Creates a generator driven by {@code binding}, the mapper that binds arguments and writes
   * structured results: its naming strategy, annotation introspection and modules decide member
   * names and which members exist, and it builds the schema nodes.
   */
  public ToolSchemaGenerator(ObjectMapper binding) {
    this(binding, AnnotationText.VERBATIM);
  }

  /**
   * As {@link #ToolSchemaGenerator(ObjectMapper)}, resolving the placeholders in each
   * {@code @Schema} title and description with {@code text}.
   */
  public ToolSchemaGenerator(ObjectMapper binding, AnnotationText text) {
    this.mapper = binding;
    this.text = text;
    Function<FieldScope, String> readName =
        field ->
            readNames
                .computeIfAbsent(
                    describedType(field),
                    t ->
                        names(
                            BindingIntrospection.forDeserialization(binding, t),
                            BeanPropertyDefinition::couldDeserialize))
                .get(field.getDeclaredName());
    Predicate<FieldScope> droppedOnReading =
        field ->
            droppedOnRead
                .computeIfAbsent(
                    describedType(field), t -> BindingIntrospection.droppedOnRead(binding, t))
                .contains(field.getDeclaredName());
    this.inputGenerator =
        generator(
            binding, text, readName, droppedOnReading, new RequiredFields(binding, false), true);
    this.argumentGenerator =
        generator(
            binding, text, readName, droppedOnReading, new RequiredFields(binding, false), false);
    this.outputGenerator =
        generator(
            binding,
            text,
            field ->
                writtenNames
                    .computeIfAbsent(
                        describedType(field),
                        t ->
                            names(
                                BindingIntrospection.forSerialization(binding, t),
                                BeanPropertyDefinition::couldSerialize))
                    .get(field.getDeclaredName()),
            field ->
                droppedOnWrite
                    .computeIfAbsent(
                        describedType(field), t -> BindingIntrospection.droppedOnWrite(binding, t))
                    .contains(field.getDeclaredName()),
            new RequiredFields(binding, true),
            false);
  }

  /**
   * A generator that leaves out the fields {@code dropped} names. The Jackson module's own checks
   * miss the ignorals and inclusions Jackson applies only when it builds a (de)serializer
   * (class-level {@code @JsonIgnoreProperties} under a naming strategy,
   * {@code @JsonIncludeProperties}, config overrides), so the binding mapper's own view is added.
   * When {@code described}, a property the model fills in must have a description.
   */
  private static SchemaGenerator generator(
      ObjectMapper binding,
      AnnotationText text,
      Function<FieldScope, String> name,
      Predicate<FieldScope> dropped,
      RequiredFields required,
      boolean described) {
    SchemaGeneratorConfigBuilder config =
        new SchemaGeneratorConfigBuilder(
            binding, SchemaVersion.DRAFT_2020_12, OptionPreset.PLAIN_JSON);
    // Registered before the Jackson module so it wins: victools takes the first name it is given.
    // A known name is returned even when it equals the declared one, so a mixin that undoes a
    // @JsonProperty rename wins over the Jackson module's direct reading of the annotation, as it
    // does in binding; null leaves an unknown field to the module.
    config.forFields().withPropertyNameOverrideResolver(name::apply);
    config.forFields().withIgnoreCheck(dropped);
    config.forFields().withRequiredCheck(required::isRequired);
    config.forFields().withNullableCheck(required::isNullable);
    // Registered before the Swagger module so they win: victools takes the first text it is given.
    config.forFields().withTitleResolver(field -> schemaText(field, text, TITLE, Schema::title));
    config
        .forFields()
        .withDescriptionResolver(
            field -> schemaText(field, text, DESCRIPTION, Schema::description));
    if (described) {
      config.forFields().withInstanceAttributeOverride(ToolSchemaGenerator::requireDescription);
    }
    config
        .forTypesInGeneral()
        .withCustomDefinitionProvider(
            (javaType, context) -> customDefinition(javaType.getErasedType(), binding));
    config.with(Option.MAP_VALUES_AS_ADDITIONAL_PROPERTIES);
    AnnotationModules.register(config, binding);
    return new SchemaGenerator(
        config
            .with(
                new JacksonSchemaModule(
                    JacksonOption.FLATTENED_ENUMS_FROM_JSONVALUE,
                    JacksonOption.FLATTENED_ENUMS_FROM_JSONPROPERTY))
            .build());
  }

  /**
   * The definition of {@code type} where the generator's own would disagree with binding, or null
   * to leave it to the generator: a {@link #RANGES} entry, bounded, inline; a {@link #FIXED_TYPES}
   * entry, inline; a {@link JsonNode}, any value; an enum, the values the binding mapper writes for
   * its constants (so {@code @JsonValue}, {@code @JsonProperty}, {@code @EnumNaming} and the
   * mapper's enum features all count), with their type when they share one.
   */
  private static CustomDefinition customDefinition(Class<?> type, ObjectMapper binding) {
    Range range = RANGES.get(type);
    if (range != null) {
      ObjectNode definition = binding.createObjectNode();
      definition.put(TYPE, range.type());
      range.bounds().forEach(bound -> definition.set(bound.getKey(), bound.getValue()));
      return inline(definition);
    }
    List<String> fixed = FIXED_TYPES.get(type);
    if (fixed != null) {
      ObjectNode definition = binding.createObjectNode();
      for (int i = 0; i < fixed.size(); i += 2) {
        definition.put(fixed.get(i), fixed.get(i + 1));
      }
      return inline(definition);
    }
    if (type == JsonNode.class) {
      return inline(binding.createObjectNode());
    }
    if (type.isEnum() && type.getEnumConstants().length > 0) {
      return new CustomDefinition(enumDefinition(type, binding));
    }
    return null;
  }

  /**
   * A field's {@code @Schema} title or description (on the field or its getter) with its
   * placeholders resolved, or null when it has none. A container's items are left to the Swagger
   * module, which reads them from {@code @ArraySchema(schema)}.
   */
  private static String schemaText(
      FieldScope field, AnnotationText text, String keyword, Function<Schema, String> attribute) {
    if (field.isFakeContainerItemScope()) {
      return null;
    }
    Schema annotation = SchemaAnnotations.schemaOf(field.getRawMember());
    if (annotation == null) {
      MethodScope getter = field.findGetter();
      annotation = getter == null ? null : SchemaAnnotations.schemaOf(getter.getRawMember());
    }
    String raw = annotation == null ? "" : attribute.apply(annotation);
    if (raw.isEmpty()) {
      return null;
    }
    Class<?> owner = field.getDeclaringType().getErasedType();
    return AnnotationText.resolve(
        text,
        owner.getName(),
        "@Schema %s of %s '%s'"
            .formatted(keyword, owner.isRecord() ? "component" : "field", field.getDeclaredName()),
        raw);
  }

  /**
   * Refuses a property without a description: the model fills it in, and reads nothing but its name
   * and its description to know what to send. A container's items share the property's.
   */
  private static void requireDescription(
      ObjectNode property, FieldScope field, SchemaGenerationContext context) {
    if (field.isFakeContainerItemScope()) {
      return;
    }
    JsonNode description = property.get(DESCRIPTION);
    if (description == null || description.asString().isBlank()) {
      throw new Undescribed(field);
    }
  }

  /** A property of a tool's argument without a description. */
  static final class Undescribed extends RuntimeException {

    private static final long serialVersionUID = 1L;

    Undescribed(FieldScope field) {
      super(message(field));
    }

    private static String message(FieldScope field) {
      Class<?> owner = field.getDeclaringType().getErasedType();
      return "add @Schema(description = \"…\") to %s %s of %s %s"
          .formatted(
              owner.isRecord() ? "component" : "field",
              field.getDeclaredName(),
              owner.isRecord() ? "record" : "class",
              owner.getSimpleName());
    }
  }

  private static CustomDefinition inline(ObjectNode definition) {
    return new CustomDefinition(
        definition,
        CustomDefinition.DefinitionType.INLINE,
        CustomDefinition.AttributeInclusion.YES);
  }

  /**
   * An enum's values as the binding mapper writes them ({@code const} for a single constant, as the
   * generator writes it), with {@code "type"} when they are all strings or all integers.
   */
  private static ObjectNode enumDefinition(Class<?> type, ObjectMapper binding) {
    ArrayNode values = binding.createArrayNode();
    for (Object constant : type.getEnumConstants()) {
      values.add(binding.valueToTree(constant));
    }
    ObjectNode definition = binding.createObjectNode();
    if (values.valueStream().allMatch(JsonNode::isString)) {
      definition.put(TYPE, STRING);
    } else if (values.valueStream().allMatch(JsonNode::isIntegralNumber)) {
      definition.put(TYPE, INTEGER);
    }
    if (values.size() == 1) {
      definition.set("const", values.get(0));
    } else {
      definition.set("enum", values);
    }
    return definition;
  }

  /**
   * The type whose schema the field is part of. For an inherited field that is the subclass, not
   * the class that declares the field, so the subclass's own naming, ignorals and inclusions apply.
   */
  static Class<?> describedType(FieldScope field) {
    return field.getDeclaringTypeMembers().mainTypeAndOverrides().get(0).getErasedType();
  }

  /**
   * Property names by internal (field) name, as {@code description} introspects them. A property
   * whose getter and setter carry different names is two properties with one internal name; only
   * the one this side can use ({@code usable}) names the field. A field carrying a third name of
   * its own (a {@code @JsonProperty} on the field besides differently named getter and setter) is
   * named after only one of the properties this side can use, whichever introspection lists last;
   * the other name is left out of the schema, so the schema promises less than binding accepts.
   */
  private static Map<String, String> names(
      BeanDescription description, Predicate<BeanPropertyDefinition> usable) {
    Map<String, String> names = new HashMap<>();
    for (BeanPropertyDefinition property : description.findProperties()) {
      if (usable.test(property)) {
        names.put(property.getInternalName(), property.getName());
      }
    }
    return names;
  }

  /**
   * Returns the {@code inputSchema}: an object with one property per argument (a {@code
   * ClewToolContext} parameter is not one), the required arguments, and {@code $defs} when any type
   * is shared. The property of an argument with a {@code @ClewParam(header)} carries {@code
   * x-mcp-header} and states its type in place, never through {@code $ref}.
   *
   * @throws IllegalStateException if an argument with a header is not described as a {@code
   *     string}, {@code integer} or {@code boolean}, the only types SEP-2243 allows, or if a
   *     primitive record component or field carries a {@code @Nullable}
   */
  public ObjectNode inputSchema(ToolSignature sig) {
    try {
      return buildInputSchema(sig);
    } catch (RequiredFields.Refused | Undescribed | UnsupportedAnnotationException e) {
      throw new IllegalStateException("%s: %s".formatted(sig.subject(), e.getMessage()), e);
    }
  }

  private ObjectNode buildInputSchema(ToolSignature sig) {
    SchemaBuilder builder = inputGenerator.buildMultipleSchemaDefinitions();
    Map<HandlerParameter, ObjectNode> references = new LinkedHashMap<>();
    Set<HandlerParameter> nullable = new HashSet<>();
    ArrayNode required = mapper.createArrayNode();
    Parameter[] declared = sig.handler().method().getParameters();
    for (int i = 0; i < sig.parameters().size(); i++) {
      HandlerParameter parameter = sig.parameters().get(i);
      if (parameter.isContext()) {
        continue;
      }
      ObjectNode reference = builder.createSchemaReference(schemaType(parameter.type()));
      AnnotationModules.applyTo(declared[i], reference, mapper);
      resolveTitle(reference, sig, parameter);
      references.put(parameter, reference);
      if (Nullability.isNullable(declared[i])) {
        nullable.add(parameter);
      }
      if (parameter.required()) {
        required.add(parameter.name());
      }
    }
    ObjectNode defs = builder.collectDefinitions(DEFS);

    ObjectNode schema = mapper.createObjectNode();
    schema.put(TYPE, "object");
    ObjectNode properties = schema.putObject("properties");
    references.forEach((parameter, reference) ->
        properties.set(
            parameter.name(),
            propertyOf(sig, parameter, reference, defs, nullable.contains(parameter))));
    if (!required.isEmpty()) {
      schema.set("required", required);
    }
    if (!defs.isEmpty()) {
      schema.set(DEFS, defs);
    }
    return schema;
  }

  /** A parameter's {@code @Schema} title with its placeholders resolved, as its description is. */
  private void resolveTitle(ObjectNode reference, ToolSignature sig, HandlerParameter parameter) {
    JsonNode title = reference.get(TITLE);
    if (title != null && title.isString()) {
      reference.put(
          TITLE,
          AnnotationText.resolve(
              text,
              sig.subject(),
              "@Schema title of parameter '%s'".formatted(parameter.name()),
              title.asString()));
    }
  }

  private ObjectNode propertyOf(
      ToolSignature sig,
      HandlerParameter parameter,
      ObjectNode reference,
      ObjectNode defs,
      boolean nullable) {
    ObjectNode property;
    if (parameter.header() != null) {
      // Mirrored into a header, which cannot carry null: the argument is omitted instead.
      property = headerProperty(sig, parameter, reference, defs);
    } else if (nullable) {
      property = withNull(reference);
    } else {
      property = reference;
    }
    if (parameter.description() != null) {
      property.put(DESCRIPTION, parameter.description());
    }
    return property;
  }

  /**
   * Returns the schema a tool parameter of {@code type} gets, as a standalone document: its
   * definitions sit under {@code $defs} of the returned node. Elicitation checks an answer against
   * it as well as against the form, so a constraint the form cannot show is still enforced.
   *
   * @throws IllegalArgumentException if a primitive component or field of the type carries a
   *     {@code @Nullable}
   */
  public ObjectNode argumentSchema(Class<?> type) {
    try {
      SchemaBuilder builder = argumentGenerator.buildMultipleSchemaDefinitions();
      ObjectNode schema = builder.createSchemaReference(type);
      ObjectNode defs = builder.collectDefinitions(DEFS);
      if (!defs.isEmpty()) {
        schema.set(DEFS, defs);
      }
      return schema;
    } catch (RequiredFields.Refused | UnsupportedAnnotationException e) {
      throw new IllegalArgumentException(type.getName() + ": " + e.getMessage(), e);
    }
  }

  /**
   * Returns the property name the binding mapper reads each component of the record {@code type}
   * by, by component name and in component order. It is the name of the component's property in
   * {@link #argumentSchema}, which has none for a component that an annotation hides from the
   * schema only. A component the mapper ignores when reading is left out.
   */
  public Map<String, String> argumentNames(Class<?> type) {
    Set<String> dropped = BindingIntrospection.droppedOnRead(mapper, type);
    Map<String, String> read =
        names(
            BindingIntrospection.forDeserialization(mapper, type),
            BeanPropertyDefinition::couldDeserialize);
    Map<String, String> names = new LinkedHashMap<>();
    for (RecordComponent component : type.getRecordComponents()) {
      String name = component.getName();
      if (!dropped.contains(name)) {
        names.put(name, read.getOrDefault(name, name));
      }
    }
    return names;
  }

  /**
   * Returns the component of the record {@code type} that collects the names no other component
   * has, as a {@code @JsonAnySetter} the binding mapper fills, or empty if there is none.
   */
  public Optional<String> collectorOfOtherNames(Class<?> type) {
    return BindingIntrospection.collectorOfOtherNames(mapper, type);
  }

  /**
   * Returns the components of the record {@code type}, by component name, that keep their value
   * when the binding mapper writes the record and reads it back.
   */
  public Set<String> writtenAndReadBack(Class<?> type) {
    return BindingIntrospection.writtenAndReadBack(mapper, type);
  }

  /**
   * Returns the components of the record {@code type} that the binding mapper is certain to write
   * as a member of the root, unless {@link #resultSchema} leaves them out of {@code required}: each
   * as the names it is read by, its written name among them.
   */
  public List<Set<String>> alwaysWritten(Class<?> type) {
    return BindingIntrospection.alwaysWritten(mapper, type);
  }

  /**
   * Returns the primitive components of the record {@code type} that the binding mapper reads, each
   * as the names it is read by.
   */
  public List<Set<String>> primitivesRead(Class<?> type) {
    return BindingIntrospection.primitivesRead(mapper, type);
  }

  /**
   * Returns whether the binding mapper writes {@code type} with a serializer of its own or through
   * a property filter, so that it may leave out what {@link #resultSchema} says is there.
   */
  public boolean writtenItsOwnWay(Class<?> type) {
    return BindingIntrospection.writtenItsOwnWay(mapper, type);
  }

  /**
   * Returns whether the binding mapper writes the properties of {@code type} as an array, which
   * {@link #resultSchema} does not see.
   */
  public boolean writtenAsArray(Class<?> type) {
    return BindingIntrospection.writtenAsArray(mapper, type);
  }

  /**
   * Requires the binding mapper to supply every component of the record {@code type}, as is
   * required of a tool's record argument.
   *
   * @param subject what takes the record, to start the message with
   * @throws IllegalStateException if the record's creator leaves a component out
   */
  public void requireEveryComponent(Class<?> type, String subject) {
    BindingIntrospection.requireEveryComponent(mapper, type, subject);
  }

  /**
   * Returns the {@code outputSchema} for the tool's result, or empty when the result is not
   * structured: {@code void}, text, a content block or a collection, array or stream of them, a
   * {@code CallToolResult}, {@code Object} or a raw {@code JsonNode}. A stream or an iterator is
   * described as the {@code List} it is drained into. A {@code ToolResult<T>} is described as its
   * {@code T}, text included ({@code {"type": "string"}}); a raw or wildcard one, or one of {@code
   * Object} or a {@code JsonNode}, has none.
   *
   * @throws IllegalStateException if a {@code ToolResult}'s {@code T} is {@code Void}, a {@code
   *     CallToolResult}, a content block or a collection or array of them, another {@code
   *     ToolResult}, or a type a tool method may not return ({@code Optional}, a future, a reactive
   *     publisher); or if a primitive component or field of the result carries a {@code @Nullable}
   */
  public Optional<ObjectNode> outputSchema(ToolSignature sig) {
    TypeRef<?> type = outputType(sig);
    ResultShape shape = ResultShape.of(type);
    ResultShape.Kind kind = shape.kind();
    if (kind == ResultShape.Kind.TEXT && sig.handler().resultType().erasure() == ToolResult.class) {
      // Text inside a ToolResult is structured data: a JSON string, whatever its CharSequence.
      return Optional.of(mapper.createObjectNode().put(TYPE, STRING));
    }
    if (kind != ResultShape.Kind.STRUCTURED) {
      return Optional.empty();
    }
    try {
      return Optional.of(buildOutputSchema(shape.described()));
    } catch (RequiredFields.Refused | UnsupportedAnnotationException e) {
      throw new IllegalStateException("%s: %s".formatted(sig.subject(), e.getMessage()), e);
    }
  }

  /**
   * Returns the schema a tool's structured result of {@code type} gets, as a standalone document:
   * its definitions sit under {@code $defs} of the returned node. A type that refers to itself is
   * described there, and the root is a {@code $ref} to it.
   *
   * @throws IllegalArgumentException if a primitive component or field of the type carries a
   *     {@code @Nullable}
   */
  public ObjectNode resultSchema(Class<?> type) {
    try {
      return buildOutputSchema(TypeRef.of(type));
    } catch (RequiredFields.Refused | UnsupportedAnnotationException e) {
      throw new IllegalArgumentException(type.getName() + ": " + e.getMessage(), e);
    }
  }

  /**
   * Checks the tool's result type as {@link #outputSchema} does, without generating a schema: for a
   * tool whose output schema the author supplies.
   *
   * @throws IllegalStateException if a {@code ToolResult}'s {@code T} is not structured data or not
   *     a type a tool method may return
   */
  public void checkOutputType(ToolSignature sig) {
    outputType(sig);
  }

  /**
   * The type a result's schema describes: a {@code ToolResult<T>} is described as its {@code T}; a
   * raw or wildcard {@code ToolResult} has none: it is described as {@code Object}, which gets no
   * schema.
   *
   * @throws IllegalStateException if {@code T} is not structured data or not a type a tool method
   *     may return
   */
  private static TypeRef<?> outputType(ToolSignature sig) {
    TypeRef<?> declared = sig.handler().resultType();
    if (declared.erasure() != ToolResult.class) {
      return declared;
    }
    TypeRef<?> value =
        declared.typeArgument(ToolResult.class, 0).filter(t -> !t.isWildcard()).orElse(OBJECT);
    String problem = HandlerMethod.resultTypeProblem(value).orElseGet(() -> valueProblem(value));
    if (problem != null) {
      throw new IllegalStateException(
          "%s returns %s, which is not supported: %s"
              .formatted(sig.subject(), declared.type().getTypeName(), problem));
    }
    return value;
  }

  /**
   * Why {@code value} cannot be a {@code ToolResult}'s value, or null if it can: the value is the
   * tool's structured content, so it must be structured data. Text is (a JSON string); nothing, a
   * whole result and content blocks are not.
   */
  private static String valueProblem(TypeRef<?> value) {
    if (value.erasure() == ToolResult.class) {
      return "a ToolResult cannot hold another ToolResult; return the inner ToolResult directly";
    }
    return switch (ResultShape.of(value).kind()) {
      case NOTHING, CONTENT, RESULT ->
          "a ToolResult's value is the tool's structured content, and a %s is not structured data;"
                  .formatted(value.type().getTypeName())
              + " return the value directly, or build a CallToolResult";
      case TEXT, UNTYPED, STRUCTURED -> null;
    };
  }

  private ObjectNode buildOutputSchema(TypeRef<?> type) {
    SchemaBuilder builder = outputGenerator.buildMultipleSchemaDefinitions();
    ObjectNode schema = builder.createSchemaReference(type.type());
    ObjectNode defs = builder.collectDefinitions(DEFS);
    if (!defs.isEmpty()) {
      schema.set(DEFS, defs);
    }
    return schema;
  }

  /**
   * {@code property} admitting {@code null} too, by victools' own rule: {@code "type": [<t>,
   * "null"]} when it states one type and none of {@code $ref}, {@code allOf}, {@code anyOf}, {@code
   * oneOf}, {@code enum} or {@code const}; else, when it has any of those, {@code anyOf} the
   * property and {@code null}. A property with none of them and no {@code type}, such as one for
   * {@code Object}, already admits anything, null included.
   */
  private ObjectNode withNull(ObjectNode property) {
    boolean constrained = CONSTRAINING.stream().anyMatch(property::has);
    JsonNode type = property.get(TYPE);
    if (!constrained && type != null && type.isString()) {
      ArrayNode types = property.putArray(TYPE);
      types.add(type.asString());
      types.add(NULL);
      return property;
    }
    if (!constrained && type == null) {
      return property;
    }
    ObjectNode wrapped = mapper.createObjectNode();
    ArrayNode anyOf = wrapped.putArray("anyOf");
    anyOf.add(property);
    anyOf.addObject().put(TYPE, NULL);
    return wrapped;
  }

  /**
   * The property of an argument mirrored into a header: a client checks its type where it stands,
   * without following {@code $ref}, so a reference into {@code $defs} is replaced by a copy.
   */
  private static ObjectNode headerProperty(
      ToolSignature sig, HandlerParameter parameter, ObjectNode reference, ObjectNode defs) {
    ObjectNode property = reference;
    JsonNode ref = reference.get(REF);
    if (ref != null
        && ref.isString()
        && ref.asString().startsWith("#/" + DEFS + "/")
        && defs.at(ref.asString().substring(("#/" + DEFS).length())) instanceof ObjectNode def) {
      reference.remove(REF);
      property = def.deepCopy();
      property.setAll(reference);
    }
    JsonNode type = property.get(TYPE);
    if (type == null || !type.isString() || !HEADER_TYPES.contains(type.asString())) {
      throw new IllegalStateException(
          ("%s: parameter '%s' has @ClewParam(header = \"%s\"), but its schema type is %s; an"
                  + " argument mirrored into a header must be a string, integer or boolean (a"
                  + " String, an enum, an integral number, a boolean, or an Optional of one)")
              .formatted(
                  sig.subject(),
                  parameter.name(),
                  parameter.header(),
                  type == null ? "unstated" : type.toString()));
    }
    property.put(X_MCP_HEADER, parameter.header());
    return property;
  }

  /** An {@code Optional<T>} argument is described as its {@code T}, since absence is allowed. */
  private static Type schemaType(TypeRef<?> type) {
    if (type.erasure() == Optional.class) {
      return type.typeArgument(Optional.class, 0).map(TypeRef::type).orElse(Object.class);
    }
    return type.type();
  }
}
