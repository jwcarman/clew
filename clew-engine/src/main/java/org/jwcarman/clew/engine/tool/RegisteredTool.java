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

import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import org.jwcarman.clew.engine.handler.HandlerInvoker;
import org.jwcarman.clew.engine.handler.HandlerParameter;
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
 */
public record RegisteredTool(
    ToolSignature signature,
    ObjectNode inputSchema,
    ObjectNode outputSchema,
    HandlerInvoker invoker) {

  /** Requires everything except the output schema. */
  public RegisteredTool {
    Objects.requireNonNull(signature, "signature");
    Objects.requireNonNull(inputSchema, "inputSchema");
    Objects.requireNonNull(invoker, "invoker");
  }

  /**
   * Builds a tool whose schemas and invoker all derive from {@code signature}, so they cannot
   * disagree about the method's parameters.
   *
   * @throws IllegalArgumentException if {@code bean} is not an instance of the signature's bean
   *     class
   */
  public static RegisteredTool of(
      ToolSignature signature, ToolSchemaGenerator schemas, Object bean, ObjectMapper json) {
    return new RegisteredTool(
        signature,
        schemas.inputSchema(signature),
        schemas.outputSchema(signature).orElse(null),
        new HandlerInvoker(signature.handler(), bean, json));
  }

  /**
   * Returns a copy that advertises {@code schema}, a user-supplied input schema, instead of the
   * generated one; binding still follows the signature.
   *
   * <p>The schema must agree with the signature by name only: its root is {@code "type": "object"},
   * its {@code properties} name exactly the tool's arguments, its top-level {@code required} lists
   * every required argument (it may list optional ones too), and a property has {@code
   * x-mcp-header} exactly when its argument has a {@code @ClewParam(header)}, with the same value.
   * Property types are not cross-checked.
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
    if (!(schema.get("properties") instanceof ObjectNode properties)) {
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
    requireTopLevelHeaders(subject, schema, "", true);
    for (String property : properties.propertyNames()) {
      if (!arguments.contains(property)) {
        throw new IllegalStateException(
            ("%s: its input schema has the property '%s', but the method has no parameter of that"
                    + " name, so the argument would be ignored")
                .formatted(subject, property));
      }
    }
    return new RegisteredTool(signature, schema.deepCopy(), outputSchema, invoker);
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
    if (parameter.header() == null && header != null) {
      throw new IllegalStateException(
          ("%s: the input schema property '%s' has \"x-mcp-header\", but its parameter has no"
                  + " @ClewParam(header = ...), so clew would not check the header")
              .formatted(subject, name));
    }
  }

  /**
   * SEP-2243 allows {@code x-mcp-header} only on properties reached from the root by {@code
   * properties} keys alone; clew mirrors top-level arguments only, so any other place fails.
   */
  private static void requireTopLevelHeaders(
      String subject, JsonNode node, String pointer, boolean root) {
    if (node instanceof ArrayNode array) {
      for (int i = 0; i < array.size(); i++) {
        requireTopLevelHeaders(subject, array.get(i), pointer + "/" + i, false);
      }
      return;
    }
    if (!(node instanceof ObjectNode object)) {
      return;
    }
    for (String key : object.propertyNames()) {
      JsonNode value = object.get(key);
      String at = pointer + "/" + key;
      if (key.equals(ToolSchemaGenerator.X_MCP_HEADER)) {
        throw new IllegalStateException(
            ("%s: its input schema has \"x-mcp-header\" at %s; clew mirrors only top-level"
                    + " arguments, so it belongs directly on a top-level property")
                .formatted(subject, at.isEmpty() ? "/" : at));
      }
      if (root && key.equals("properties") && value instanceof ObjectNode arguments) {
        for (String argument : arguments.propertyNames()) {
          requireNestedHeaderFree(subject, arguments.get(argument), at + "/" + argument);
        }
      } else {
        requireTopLevelHeaders(subject, value, at, false);
      }
    }
  }

  /** A top-level property may carry {@code x-mcp-header} itself, but nothing beneath it may. */
  private static void requireNestedHeaderFree(String subject, JsonNode property, String pointer) {
    if (property instanceof ObjectNode object) {
      for (String key : object.propertyNames()) {
        if (!key.equals(ToolSchemaGenerator.X_MCP_HEADER)) {
          requireTopLevelHeaders(subject, object.get(key), pointer + "/" + key, false);
        }
      }
    }
  }
}
