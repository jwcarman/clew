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

import java.lang.reflect.Parameter;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import org.jwcarman.clew.api.tool.ToolResult;
import org.jwcarman.clew.engine.handler.AnnotationText;
import org.jwcarman.clew.engine.handler.HandlerMethod;
import org.jwcarman.clew.engine.handler.HandlerParameter;
import org.jwcarman.clew.engine.handler.Nullability;
import org.jwcarman.clew.engine.handler.internal.BindingIntrospection;
import org.jwcarman.clew.engine.internal.AnnotationModules;
import org.jwcarman.methodical.BoundParameter;
import org.jwcarman.methodical.ParameterInfo;
import org.jwcarman.methodical.ParameterResolver;
import org.jwcarman.methodical.schema.JsonSchemas;
import org.jwcarman.methodical.schema.MethodSchemas;
import org.jwcarman.specular.TypeRef;
import tools.jackson.databind.BeanDescription;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.introspect.BeanPropertyDefinition;
import tools.jackson.databind.node.ArrayNode;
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
 * <p>Nullable: an {@code Optional} (of any kind) or {@code @Nullable} property that is not a
 * primitive may be read or written as {@code null}, so its schema admits {@code null}, in the input
 * and the output schema alike; so does such a top-level parameter, unless it is mirrored into a
 * header, which cannot carry null. {@code @NotNull}, {@code @NotEmpty} or {@code @NotBlank} on a
 * {@code @Nullable} one makes it required and refuses null. A known {@code @Nullable} on a
 * primitive is a startup error.
 *
 * <p>Keywords: Swagger {@code @Schema} annotations, and Jakarta Validation constraints when that
 * jar is on the class path, add keywords (see {@link AnnotationModules}); a constraint that no
 * keyword can enforce is a startup error. Every property of a tool's input needs a description,
 * which a model reads to know what to send; a record that is only elicited does not. A number is
 * bounded by its type's range, so a value it would bind wrongly is refused.
 *
 * <p>Known gaps: a custom serializer or deserializer registered on the mapper is invisible to the
 * schema, which still describes the Java type's members; and the {@code java.time} types are
 * described as the mapper writes them by default, as strings, not as the numbers a mapper writing
 * dates as timestamps would use. For either, annotate the type to match, or supply the schema with
 * {@code @ClewTool(inputSchema)}.
 */
public final class ToolSchemaGenerator {

  private static final String DEFS = "$defs";
  private static final String REF = "$ref";
  private static final String TYPE = "type";
  private static final String TITLE = "title";
  private static final String DESCRIPTION = "description";
  private static final String INTEGER = "integer";

  private static final String STRING = "string";

  /** Marks the parameters a tool's caller supplies, all of which the input schema describes. */
  private static final ParameterResolver<Object> DESCRIBED = parameter -> Optional.empty();

  private static final TypeRef<Object> OBJECT = TypeRef.of(Object.class);

  /** The property name SEP-2243 uses to mirror an argument into an {@code Mcp-Param-*} header. */
  public static final String X_MCP_HEADER = "x-mcp-header";

  /** The schema types SEP-2243 allows an {@code x-mcp-header} argument to have. */
  static final Set<String> HEADER_TYPES = Set.of(STRING, INTEGER, "boolean");

  private final ObjectMapper mapper;

  /** Resolves the placeholders in {@code @Schema} titles and descriptions. */
  private final AnnotationText text;

  /** Describes what the binding mapper reads: tool arguments. */
  private final MethodSchemas inputSchemas;

  /**
   * As {@link #inputSchemas}, but for a record that is only elicited, whose form is for a person,
   * so its components need no description.
   */
  private final JsonSchemas argumentSchemas;

  /** Describes what the binding mapper writes: structured results. */
  private final JsonSchemas resultSchemas;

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
    this.inputSchemas =
        MethodSchemas.create(schemas(binding, new SchemaRules(binding, text, false, true)));
    this.argumentSchemas = schemas(binding, new SchemaRules(binding, text, false, false));
    this.resultSchemas = schemas(binding, new SchemaRules(binding, text, true, false));
  }

  private static JsonSchemas schemas(ObjectMapper binding, SchemaRules rules) {
    JsonSchemas.Builder schemas = JsonSchemas.builder(binding).requireProperties();
    AnnotationModules.libraries(schemas);
    // Last, so the texts it resolves replace the ones the Swagger library wrote as they are.
    schemas.annotations(rules);
    return schemas.build();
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
    } catch (SchemaRules.Refused | IllegalArgumentException e) {
      throw new IllegalStateException("%s: %s".formatted(sig.subject(), e.getMessage()), e);
    }
  }

  private ObjectNode buildInputSchema(ToolSignature sig) {
    Parameter[] declared = sig.handler().method().getParameters();
    List<BoundParameter> bound = new ArrayList<>();
    for (int i = 0; i < sig.parameters().size(); i++) {
      HandlerParameter parameter = sig.parameters().get(i);
      if (!parameter.isContext()) {
        bound.add(
            new BoundParameter(
                new ParameterInfo(declared[i], i, parameter.name(), parameter.type()),
                DESCRIBED,
                parameter.required(),
                parameter.header() == null && Nullability.isNullable(declared[i])));
      }
    }
    ObjectNode schema = inputSchemas.parameters(bound, DESCRIBED);
    ObjectNode properties = (ObjectNode) schema.get("properties");
    ObjectNode defs =
        schema.get(DEFS) instanceof ObjectNode shared ? shared : mapper.createObjectNode();
    for (HandlerParameter parameter : sig.parameters()) {
      if (!parameter.isContext()) {
        ObjectNode property = (ObjectNode) properties.get(parameter.name());
        resolveTitle(property, sig, parameter);
        properties.set(parameter.name(), propertyOf(sig, parameter, property, defs));
      }
    }
    if (defs.isEmpty()) {
      schema.remove(DEFS);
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
      ToolSignature sig, HandlerParameter parameter, ObjectNode reference, ObjectNode defs) {
    ObjectNode property;
    if (parameter.header() != null) {
      // Mirrored into a header, which cannot carry null: the argument is omitted instead.
      property = headerProperty(sig, parameter, reference, defs);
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
      return argumentSchemas.forReading(type);
    } catch (SchemaRules.Refused | IllegalArgumentException e) {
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
      return Optional.of(resultSchemas.forWriting(shape.described()));
    } catch (SchemaRules.Refused | IllegalArgumentException e) {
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
      return resultSchemas.forWriting(type);
    } catch (SchemaRules.Refused | IllegalArgumentException e) {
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
    JsonNode type = withoutNull(property.get(TYPE));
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
    property.set(TYPE, type);
    property.put(X_MCP_HEADER, parameter.header());
    return property;
  }

  /** {@code ["integer", "null"]} as {@code "integer"}: a header leaves an empty argument out. */
  private static JsonNode withoutNull(JsonNode type) {
    return type instanceof ArrayNode types
            && types.size() == 2
            && "null".equals(types.get(1).asString())
        ? types.get(0)
        : type;
  }
}
