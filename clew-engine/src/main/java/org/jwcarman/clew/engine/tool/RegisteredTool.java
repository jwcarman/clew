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

import java.lang.reflect.Type;
import java.math.BigInteger;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.jwcarman.clew.api.ClewTask;
import org.jwcarman.clew.engine.access.HandlerGate;
import org.jwcarman.clew.engine.handler.DefaultStringConverter;
import org.jwcarman.clew.engine.handler.HandlerInvoker;
import org.jwcarman.clew.engine.handler.HandlerParameter;
import org.jwcarman.clew.engine.handler.internal.BindingIntrospection;
import org.jwcarman.specular.TypeRef;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * A tool ready to serve: its signature, schemas (computed once) and invoker.
 *
 * @param signature the tool's derived signature
 * @param inputSchema the JSON Schema of the tool's arguments
 * @param outputSchema the JSON Schema of the tool's structured result, or null for none
 * @param invoker binds arguments and invokes the tool
 * @param task the tool's {@code @ClewTask} options, or null for a tool that never becomes a task
 */
public record RegisteredTool(
    ToolSignature signature,
    ObjectNode inputSchema,
    ObjectNode outputSchema,
    HandlerInvoker invoker,
    ClewTask task) {

  /**
   * Keywords whose values are JSON data, not schemas, so an {@code x-mcp-header} key there is data.
   */
  private static final Set<String> DATA_KEYWORDS = Set.of("default", "examples", "const", "enum");

  /** The keyword mapping an object schema's property names to their schemas. */
  private static final String PROPERTIES = "properties";

  /** Keywords whose values map names to schemas. */
  private static final Set<String> SCHEMA_MAPS =
      Set.of(PROPERTIES, "patternProperties", "$defs", "definitions", "dependentSchemas");

  /** The Java types an {@code "integer"} header suits. */
  private static final Set<Class<?>> INTEGRAL =
      Set.of(
          byte.class,
          short.class,
          int.class,
          long.class,
          Byte.class,
          Short.class,
          Integer.class,
          Long.class,
          BigInteger.class);

  /** The Java types a {@code "boolean"} header suits. */
  private static final Set<Class<?>> BOOLEAN = Set.of(boolean.class, Boolean.class);

  /** Decides which Java types a {@code "string"} header suits: those it converts from a string. */
  private static final DefaultStringConverter STRINGS = new DefaultStringConverter();

  /** Requires everything except the output schema and the task options. */
  public RegisteredTool {
    Objects.requireNonNull(signature, "signature");
    Objects.requireNonNull(inputSchema, "inputSchema");
    Objects.requireNonNull(invoker, "invoker");
  }

  /**
   * Builds a tool whose schemas and invoker all derive from {@code signature}, so they cannot
   * disagree about the method's parameters; {@code binding} reads the arguments, and should be the
   * mapper {@code schemas} was built from.
   *
   * @throws IllegalArgumentException if {@code bean} is not an instance of the signature's bean
   *     class
   * @throws IllegalStateException if a record argument has a component that {@code binding} does
   *     not supply from the arguments (see {@link #of(ToolSignature, ToolSchemaGenerator, Object,
   *     ObjectMapper, boolean)})
   */
  public static RegisteredTool of(
      ToolSignature signature, ToolSchemaGenerator schemas, Object bean, ObjectMapper binding) {
    return of(signature, schemas, bean, binding, false);
  }

  /**
   * As {@link #of(ToolSignature, ToolSchemaGenerator, Object, ObjectMapper)}; when {@code
   * customInputSchema} is true the author owns the input schema, so record arguments are not
   * checked.
   */
  public static RegisteredTool of(
      ToolSignature signature,
      ToolSchemaGenerator schemas,
      Object bean,
      ObjectMapper binding,
      boolean customInputSchema) {
    if (!customInputSchema) {
      requireCanonicalRecords(signature, binding);
    }
    return new RegisteredTool(
        signature,
        schemas.inputSchema(signature),
        schemas.outputSchema(signature).orElse(null),
        new HandlerInvoker(signature.handler(), bean, binding),
        null);
  }

  /**
   * Checks each argument that is itself a record, or an {@code Optional} of one (not records nested
   * inside other types): the binding mapper must supply every component by name from a creator
   * parameter, as it does through the canonical constructor. A creator that leaves a component out
   * would build the record with a value the client never sent.
   */
  private static void requireCanonicalRecords(ToolSignature signature, ObjectMapper binding) {
    for (HandlerParameter parameter : signature.parameters()) {
      requireCanonicalRecord(signature, parameter, binding);
    }
  }

  private static void requireCanonicalRecord(
      ToolSignature signature, HandlerParameter parameter, ObjectMapper binding) {
    if (parameter.isContext()) {
      return;
    }
    Class<?> type = argumentType(parameter.type());
    if (!type.isRecord()) {
      return;
    }
    List<String> outside = BindingIntrospection.outsideCanonicalConstructor(binding, type);
    if (!outside.isEmpty()) {
      throw new IllegalStateException(
          ("%s: parameter '%s' is the record %s, but its creator does not take %s; remove the"
                  + " extra creator, or make it take every component")
              .formatted(
                  signature.subject(),
                  parameter.name(),
                  type.getName(),
                  String.join(", ", outside)));
    }
  }

  /** The type an argument is bound as: an {@code Optional}'s element, otherwise the type. */
  private static Class<?> argumentType(TypeRef<?> type) {
    if (type.erasure() == Optional.class) {
      return type.typeArgument(Optional.class, 0).map(TypeRef::erasure).orElse(Object.class);
    }
    return type.erasure();
  }

  /** A tool that never becomes a task: every component except the output schema is required. */
  public RegisteredTool(
      ToolSignature signature,
      ObjectNode inputSchema,
      ObjectNode outputSchema,
      HandlerInvoker invoker) {
    this(signature, inputSchema, outputSchema, invoker, null);
  }

  /**
   * Returns a copy that is a task tool with the given options: a call from a client that declares
   * the tasks extension continues as a task from its first step.
   */
  public RegisteredTool withTask(ClewTask options) {
    return new RegisteredTool(
        signature, inputSchema, outputSchema, invoker, Objects.requireNonNull(options, "options"));
  }

  /**
   * Returns a copy whose invoker is held to {@code gate}; everything else is kept.
   *
   * @param gate who may use this handler
   */
  public RegisteredTool withGate(HandlerGate gate) {
    return new RegisteredTool(signature, inputSchema, outputSchema, invoker.withGate(gate), task);
  }

  /** The tool's {@code @ClewTask} options, if it is a task tool. */
  public Optional<ClewTask> taskOptions() {
    return Optional.ofNullable(task);
  }

  /**
   * Returns a copy that advertises {@code schema}, a user-supplied input schema, instead of the
   * generated one; binding still follows the signature.
   *
   * <p>The schema must agree with the signature by name only: its root is {@code "type": "object"},
   * its {@code properties} name exactly the tool's arguments, its top-level {@code required} lists
   * every required argument (it may list optional ones too), and a property has {@code
   * x-mcp-header} exactly when its argument has a {@code @ClewParam(header)}, with the same value.
   * The type of a header property must suit its parameter's Java type (an {@code Optional} is
   * judged by its element): {@code "string"} a {@code String}, {@code char}, enum or another type
   * converted from a string ({@code UUID}, {@code URI}, the {@code java.time} values); {@code
   * "integer"} an integral number ({@code byte} to {@code long}, their wrappers, {@code
   * BigInteger}); {@code "boolean"} a {@code boolean}. Other property types are not cross-checked.
   *
   * @throws IllegalStateException naming the tool and the disagreement
   */
  public RegisteredTool withInputSchema(ObjectNode schema) {
    String subject = "Tool '%s' (%s)".formatted(signature.name(), signature.subject());
    JsonNode type = schema.get("type");
    if (type == null || !type.isString() || !type.asString().equals("object")) {
      throw new IllegalStateException(
          subject + ": its input schema's root must be \"type\": \"object\"");
    }
    if (!(schema.get(PROPERTIES) instanceof ObjectNode properties)) {
      throw new IllegalStateException(
          subject + ": its input schema has no \"properties\" object naming its arguments");
    }
    Set<String> required = new HashSet<>();
    if (schema.get("required") instanceof ArrayNode list) {
      list.valueStream().filter(JsonNode::isString).map(JsonNode::asString).forEach(required::add);
    }
    Set<String> arguments = new HashSet<>();
    for (HandlerParameter parameter : signature.parameters()) {
      if (!parameter.isContext()) {
        arguments.add(parameter.name());
        requireAgreement(subject, parameter, properties.get(parameter.name()), required);
      }
    }
    requireTopLevelHeaders(subject, schema);
    for (String property : properties.propertyNames()) {
      if (!arguments.contains(property)) {
        throw new IllegalStateException(
            ("%s: its input schema has the property '%s', but the method has no parameter of that"
                    + " name, so the argument would be ignored")
                .formatted(subject, property));
      }
    }
    return new RegisteredTool(signature, schema.deepCopy(), outputSchema, invoker, task);
  }

  private static void requireAgreement(
      String subject, HandlerParameter parameter, JsonNode property, Set<String> required) {
    String name = parameter.name();
    if (property == null) {
      throw new IllegalStateException(
          "%s: its input schema's \"properties\" lacks the argument '%s'".formatted(subject, name));
    }
    if (parameter.required() && !required.contains(name)) {
      throw new IllegalStateException(
          ("%s: the argument '%s' is required (declare it Optional or @ClewParam(required = false)"
                  + " otherwise), but the input schema's top-level \"required\" does not list it")
              .formatted(subject, name));
    }
    JsonNode header = property.get(ToolSchemaGenerator.X_MCP_HEADER);
    if (parameter.header() != null
        && (header == null
            || !header.isString()
            || !header.asString().equals(parameter.header()))) {
      throw new IllegalStateException(
          ("%s: the argument '%s' has @ClewParam(header = \"%s\"), so its input schema property"
                  + " must have \"x-mcp-header\": \"%s\"")
              .formatted(subject, name, parameter.header(), parameter.header()));
    }
    JsonNode type = property.get("type");
    if (parameter.header() != null
        && (type == null
            || !type.isString()
            || !ToolSchemaGenerator.HEADER_TYPES.contains(type.asString()))) {
      throw new IllegalStateException(
          ("%s: the argument '%s' is mirrored into a header, so its input schema property must"
                  + " state \"type\" as string, integer or boolean (SEP-2243)")
              .formatted(subject, name));
    }
    if (parameter.header() != null && !suits(type.asString(), parameter.type())) {
      throw new IllegalStateException(
          ("%s: the argument '%s' is mirrored into a header, but its input schema property has"
                  + " \"type\": \"%s\", which does not suit its Java type %s; use \"string\" for a"
                  + " String, an enum or another string-convertible type, \"integer\" for an integral"
                  + " number and \"boolean\" for a boolean (or an Optional of one)")
              .formatted(subject, name, type.asString(), parameter.type().type().getTypeName()));
    }
    if (parameter.header() == null && header != null) {
      throw new IllegalStateException(
          ("%s: the input schema property '%s' has \"x-mcp-header\", but its parameter has no"
                  + " @ClewParam(header = ...), so clew would not check the header")
              .formatted(subject, name));
    }
  }

  /**
   * Whether a header property of schema type {@code schemaType} suits a parameter of {@code type},
   * so the header and the bound value cannot differ.
   */
  private static boolean suits(String schemaType, TypeRef<?> type) {
    Type element =
        type.erasure() == Optional.class
            ? type.typeArgument(Optional.class, 0).map(TypeRef::type).orElse(Object.class)
            : type.type();
    if (!(element instanceof Class<?> c)) {
      return false;
    }
    return switch (schemaType) {
      case "integer" -> INTEGRAL.contains(c);
      case "boolean" -> BOOLEAN.contains(c);
      case "string" ->
          !BOOLEAN.contains(c)
              && (c == char.class || !(c.isPrimitive() || Number.class.isAssignableFrom(c)))
              && STRINGS.canConvert(c);
      default -> false;
    };
  }

  /**
   * SEP-2243 allows {@code x-mcp-header} only on properties reached from the root by {@code
   * properties} keys alone; clew mirrors top-level arguments only, so any other place fails.
   */
  private static void requireTopLevelHeaders(String subject, ObjectNode root) {
    for (String key : root.propertyNames()) {
      JsonNode value = root.get(key);
      String at = "/" + key;
      if (key.equals(ToolSchemaGenerator.X_MCP_HEADER)) {
        throw misplacedHeader(subject, at);
      }
      if (key.equals(PROPERTIES) && value instanceof ObjectNode arguments) {
        for (String argument : arguments.propertyNames()) {
          requireNestedHeaderFree(subject, arguments.get(argument), at + "/" + argument);
        }
      } else {
        requireHeaderFreeKeyword(subject, key, value, at);
      }
    }
  }

  /** A top-level property may carry {@code x-mcp-header} itself, but nothing beneath it may. */
  private static void requireNestedHeaderFree(String subject, JsonNode property, String pointer) {
    if (property instanceof ObjectNode object) {
      for (String key : object.propertyNames()) {
        if (!key.equals(ToolSchemaGenerator.X_MCP_HEADER)) {
          requireHeaderFreeKeyword(subject, key, object.get(key), pointer + "/" + key);
        }
      }
    }
  }

  /**
   * Checks the value of the schema keyword {@code key}: a data keyword's value is JSON data, never
   * searched; a map of schemas and an array of schemas are searched entry by entry.
   */
  private static void requireHeaderFreeKeyword(
      String subject, String key, JsonNode value, String pointer) {
    if (DATA_KEYWORDS.contains(key)) {
      return;
    }
    if (SCHEMA_MAPS.contains(key) && value instanceof ObjectNode schemas) {
      for (String name : schemas.propertyNames()) {
        requireHeaderFreeSchema(subject, schemas.get(name), pointer + "/" + name);
      }
    } else if (value instanceof ArrayNode schemas) {
      for (int i = 0; i < schemas.size(); i++) {
        requireHeaderFreeSchema(subject, schemas.get(i), pointer + "/" + i);
      }
    } else {
      requireHeaderFreeSchema(subject, value, pointer);
    }
  }

  /** A schema below the top-level properties: it may carry {@code x-mcp-header} nowhere. */
  private static void requireHeaderFreeSchema(String subject, JsonNode schema, String pointer) {
    if (schema instanceof ObjectNode object) {
      for (String key : object.propertyNames()) {
        String at = pointer + "/" + key;
        if (key.equals(ToolSchemaGenerator.X_MCP_HEADER)) {
          throw misplacedHeader(subject, at);
        }
        requireHeaderFreeKeyword(subject, key, object.get(key), at);
      }
    }
  }

  private static IllegalStateException misplacedHeader(String subject, String pointer) {
    return new IllegalStateException(
        ("%s: its input schema has \"x-mcp-header\" at %s; clew mirrors only top-level"
                + " arguments, so it belongs directly on a top-level property")
            .formatted(subject, pointer));
  }
}
