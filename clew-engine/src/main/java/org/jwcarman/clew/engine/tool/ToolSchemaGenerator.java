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
import com.github.victools.jsonschema.generator.MethodScope;
import com.github.victools.jsonschema.generator.OptionPreset;
import com.github.victools.jsonschema.generator.SchemaBuilder;
import com.github.victools.jsonschema.generator.SchemaGenerator;
import com.github.victools.jsonschema.generator.SchemaGeneratorConfigBuilder;
import com.github.victools.jsonschema.generator.SchemaVersion;
import com.github.victools.jsonschema.module.jackson.JacksonOption;
import com.github.victools.jsonschema.module.jackson.JacksonSchemaModule;
import java.lang.annotation.Annotation;
import java.lang.reflect.Type;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Predicate;
import org.jwcarman.clew.engine.handler.HandlerParameter;
import org.jwcarman.clew.engine.handler.internal.BindingIntrospection;
import org.jwcarman.clew.model.CallToolResult;
import org.jwcarman.clew.model.ContentBlock;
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
 * <p>Known gaps, where the schema can disagree with binding: a custom serializer or deserializer
 * registered on the mapper is invisible to the generator, which still describes the Java type's
 * members; names come from the mapper's serialization introspection, so a property named
 * differently for reading than for writing (asymmetric {@code @JsonProperty} on a setter and a
 * getter, say) is advertised by its written name; and enum constants follow only their
 * {@code @JsonProperty} or {@code @JsonValue}, not {@code @EnumNaming} or a mapper-wide enum
 * feature such as writing enums with {@code toString()}. In each case annotate the type to match,
 * or supply the schema with {@code @ClewTool(inputSchema)}.
 */
public final class ToolSchemaGenerator {

  private static final String DEFS = "$defs";
  private static final String REF = "$ref";
  private static final String TYPE = "type";

  /** The property name SEP-2243 uses to mirror an argument into an {@code Mcp-Param-*} header. */
  public static final String X_MCP_HEADER = "x-mcp-header";

  /** The schema types SEP-2243 allows an {@code x-mcp-header} argument to have. */
  static final Set<String> HEADER_TYPES = Set.of("string", "integer", "boolean");

  private final ObjectMapper mapper;

  /** Describes what the binding mapper reads: tool arguments. */
  private final SchemaGenerator inputGenerator;

  /** Describes what the binding mapper writes: structured results. */
  private final SchemaGenerator outputGenerator;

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
    this.mapper = binding;
    this.inputGenerator =
        generator(
            binding,
            field ->
                readNames
                    .computeIfAbsent(
                        describedType(field),
                        t ->
                            names(
                                BindingIntrospection.forDeserialization(binding, t),
                                BeanPropertyDefinition::couldDeserialize))
                    .get(field.getDeclaredName()),
            field ->
                droppedOnRead
                    .computeIfAbsent(
                        describedType(field), t -> BindingIntrospection.droppedOnRead(binding, t))
                    .contains(field.getDeclaredName()));
    this.outputGenerator =
        generator(
            binding,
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
                    .contains(field.getDeclaredName()));
  }

  /**
   * A generator that leaves out the fields {@code dropped} names. The Jackson module's own checks
   * miss the ignorals and inclusions Jackson applies only when it builds a (de)serializer
   * (class-level {@code @JsonIgnoreProperties} under a naming strategy,
   * {@code @JsonIncludeProperties}, config overrides), so the binding mapper's own view is added.
   */
  private static SchemaGenerator generator(
      ObjectMapper binding, Function<FieldScope, String> name, Predicate<FieldScope> dropped) {
    SchemaGeneratorConfigBuilder config =
        new SchemaGeneratorConfigBuilder(
            binding, SchemaVersion.DRAFT_2020_12, OptionPreset.PLAIN_JSON);
    // Registered before the Jackson module so it wins: victools takes the first name it is given.
    // A known name is returned even when it equals the declared one, so a mixin that undoes a
    // @JsonProperty rename wins over the Jackson module's direct reading of the annotation, as it
    // does in binding; null leaves an unknown field to the module.
    config.forFields().withPropertyNameOverrideResolver(name::apply);
    config.forFields().withIgnoreCheck(dropped);
    config.forFields().withRequiredCheck(ToolSchemaGenerator::isRequired);
    return new SchemaGenerator(
        config
            .with(
                new JacksonSchemaModule(
                    JacksonOption.FLATTENED_ENUMS_FROM_JSONVALUE,
                    JacksonOption.FLATTENED_ENUMS_FROM_JSONPROPERTY))
            .build());
  }

  /**
   * Whether the field is required: at every depth, as a top-level parameter is. A field is optional
   * when it is an {@code Optional} or carries a {@code @Nullable} (JSpecify, Jakarta or Spring,
   * matched by simple name so that no one of them is a dependency), whether as a declaration or
   * type-use annotation on the field or on its getter. An explicit {@code @JsonProperty(isRequired
   * = OptBoolean.FALSE)} makes it optional too; the default, a plain rename and the legacy {@code
   * required} flag do not. The schema names the field by the binding mapper's name for it, and a
   * field the mapper drops is never asked.
   */
  private static boolean isRequired(FieldScope field) {
    if (field.getType().getErasedType() == Optional.class) {
      return false;
    }
    if (nullable(field.getRawMember().getDeclaredAnnotations())
        || nullable(field.getRawMember().getAnnotatedType().getAnnotations())) {
      return false;
    }
    if (notRequiredByJson(field.getRawMember().getAnnotation(JsonProperty.class))) {
      return false;
    }
    MethodScope getter = field.findGetter();
    return getter == null
        || !(nullable(getter.getRawMember().getDeclaredAnnotations())
            || nullable(getter.getRawMember().getAnnotatedReturnType().getAnnotations())
            || notRequiredByJson(getter.getRawMember().getAnnotation(JsonProperty.class)));
  }

  /** Whether {@code @JsonProperty} states, explicitly, that the property is not required. */
  private static boolean notRequiredByJson(JsonProperty annotation) {
    return annotation != null && annotation.isRequired() == OptBoolean.FALSE;
  }

  private static boolean nullable(Annotation[] annotations) {
    return Arrays.stream(annotations)
        .anyMatch(a -> a.annotationType().getSimpleName().equals("Nullable"));
  }

  /**
   * The type whose schema the field is part of. For an inherited field that is the subclass, not
   * the class that declares the field, so the subclass's own naming, ignorals and inclusions apply.
   */
  private static Class<?> describedType(FieldScope field) {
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
   * ClewContext} parameter is not one), the required arguments, and {@code $defs} when any type is
   * shared. The property of an argument with a {@code @ClewParam(header)} carries {@code
   * x-mcp-header} and states its type in place, never through {@code $ref}.
   *
   * @throws IllegalStateException if an argument with a header is not described as a {@code
   *     string}, {@code integer} or {@code boolean}, the only types SEP-2243 allows
   */
  public ObjectNode inputSchema(ToolSignature sig) {
    SchemaBuilder builder = inputGenerator.buildMultipleSchemaDefinitions();
    Map<HandlerParameter, ObjectNode> references = new LinkedHashMap<>();
    for (HandlerParameter parameter : sig.parameters()) {
      if (parameter.isContext()) {
        continue;
      }
      references.put(parameter, builder.createSchemaReference(schemaType(parameter.type())));
    }
    ObjectNode defs = builder.collectDefinitions(DEFS);

    ObjectNode schema = mapper.createObjectNode();
    schema.put(TYPE, "object");
    ObjectNode properties = schema.putObject("properties");
    ArrayNode required = mapper.createArrayNode();
    references.forEach((parameter, reference) -> {
      ObjectNode property =
          parameter.header() == null ? reference : headerProperty(sig, parameter, reference, defs);
      if (parameter.description() != null) {
        property.put("description", parameter.description());
      }
      properties.set(parameter.name(), property);
      if (parameter.required()) {
        required.add(parameter.name());
      }
    });
    if (!required.isEmpty()) {
      schema.set("required", required);
    }
    if (!defs.isEmpty()) {
      schema.set(DEFS, defs);
    }
    return schema;
  }

  /**
   * Returns the {@code outputSchema} for the tool's result, or empty when the result is not
   * structured: {@code void}, text, content blocks, a {@code CallToolResult}, {@code Object} or a
   * raw {@code JsonNode}.
   */
  public Optional<ObjectNode> outputSchema(ToolSignature sig) {
    if (!isStructured(sig.handler().resultType())) {
      return Optional.empty();
    }
    SchemaBuilder builder = outputGenerator.buildMultipleSchemaDefinitions();
    ObjectNode schema = builder.createSchemaReference(sig.handler().resultType().type());
    ObjectNode defs = builder.collectDefinitions(DEFS);
    if (!defs.isEmpty()) {
      schema.set(DEFS, defs);
    }
    return Optional.of(schema);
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

  private static boolean isStructured(TypeRef<?> type) {
    Class<?> erasure = type.erasure();
    return erasure != void.class
        && erasure != Object.class
        && !CharSequence.class.isAssignableFrom(erasure)
        && !ContentBlock.class.isAssignableFrom(erasure)
        && !CallToolResult.class.isAssignableFrom(erasure)
        && !JsonNode.class.isAssignableFrom(erasure);
  }

  /** An {@code Optional<T>} argument is described as its {@code T}, since absence is allowed. */
  private static Type schemaType(TypeRef<?> type) {
    if (type.erasure() == Optional.class) {
      return type.typeArgument(Optional.class, 0).map(TypeRef::type).orElse(Object.class);
    }
    return type.type();
  }
}
