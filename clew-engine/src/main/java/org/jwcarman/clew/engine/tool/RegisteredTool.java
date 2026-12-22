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

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jwcarman.clew.api.tool.ClewTask;
import org.jwcarman.clew.engine.access.HandlerGate;
import org.jwcarman.clew.engine.handler.HandlerInvoker;
import org.jwcarman.clew.engine.handler.HandlerParameter;
import org.jwcarman.clew.engine.handler.internal.BindingIntrospection;
import org.jwcarman.specular.TypeRef;
import tools.jackson.databind.ObjectMapper;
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
   * @param customInputSchema true when the author owns the input schema, so record arguments are
   *     not checked
   * @throws IllegalArgumentException if {@code bean} is not an instance of the signature's bean
   *     class
   * @throws IllegalStateException if a record argument has a component that {@code binding} does
   *     not supply from the arguments
   */
  public static RegisteredTool of(
      ToolSignature signature,
      ToolSchemaGenerator schemas,
      Object bean,
      ObjectMapper binding,
      boolean customInputSchema) {
    return of(signature, schemas, bean, binding, customInputSchema, false);
  }

  /**
   * Builds a tool as {@link #of(ToolSignature, ToolSchemaGenerator, Object, ObjectMapper, boolean)}
   * does, except that when {@code customOutputSchema} is true no output schema is generated: the
   * author supplies one with {@link #withOutputSchema}, so a result type the generator cannot
   * describe is accepted. The result type is still checked as for a generated schema (the {@code
   * ToolResult} rules).
   *
   * @param customInputSchema true when the author owns the input schema, so record arguments are
   *     not checked
   * @param customOutputSchema true when the author owns the output schema, so none is generated
   * @throws IllegalArgumentException if {@code bean} is not an instance of the signature's bean
   *     class
   * @throws IllegalStateException if a record argument has a component that {@code binding} does
   *     not supply from the arguments, or the result type is one a tool may not return
   */
  public static RegisteredTool of(
      ToolSignature signature,
      ToolSchemaGenerator schemas,
      Object bean,
      ObjectMapper binding,
      boolean customInputSchema,
      boolean customOutputSchema) {
    if (!customInputSchema) {
      requireCanonicalRecords(signature, binding);
    }
    ObjectNode outputSchema;
    if (customOutputSchema) {
      schemas.checkOutputType(signature);
      outputSchema = null;
    } else {
      outputSchema = schemas.outputSchema(signature).orElse(null);
    }
    return new RegisteredTool(
        signature,
        schemas.inputSchema(signature),
        outputSchema,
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
    CustomInputSchema.require(signature, schema);
    return new RegisteredTool(signature, schema.deepCopy(), outputSchema, invoker, task);
  }

  /**
   * Returns a copy that advertises {@code schema}, a user-supplied output schema, instead of the
   * generated one (or instead of none); output validation, when on, checks results against it. Any
   * JSON Schema is accepted, whatever the {@code type} of its root.
   *
   * @throws IllegalStateException naming the tool, if its declared result has no structured
   *     content: {@code void}, a {@code CharSequence}, or content blocks (one, or a collection,
   *     array, stream or iterator of them)
   */
  public RegisteredTool withOutputSchema(ObjectNode schema) {
    if (!ResultShape.of(signature).structured()) {
      throw new IllegalStateException(
          ("Tool '%s' (%s) has @ClewTool(outputSchema), but returns %s, which has no structured"
                  + " content to describe; remove outputSchema, or return the structured value")
              .formatted(
                  signature.name(),
                  signature.subject(),
                  signature.handler().resultType().type().getTypeName()));
    }
    return new RegisteredTool(signature, inputSchema, schema.deepCopy(), invoker, task);
  }
}
