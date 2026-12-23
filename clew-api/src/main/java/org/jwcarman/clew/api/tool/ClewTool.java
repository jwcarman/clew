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
package org.jwcarman.clew.api.tool;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.jwcarman.clew.api.ClewParam;
import org.jwcarman.clew.api.Progress;
import org.jwcarman.clew.api.error.ClewExceptionTranslator;
import org.jwcarman.clew.api.error.ClewProtocolException;
import org.jwcarman.clew.api.error.ClewToolException;
import org.jwcarman.clew.api.error.ProtocolError;
import org.jwcarman.clew.api.error.ToolError;
import org.jwcarman.clew.api.prompt.ClewPrompt;

/**
 * Marks a bean method as an MCP tool. Annotate the concrete method: an annotation on an interface
 * method alone is not seen, and the scanner warns about it at startup.
 *
 * <p>The method must be a public instance method, and not {@code final} on a proxied bean;
 * otherwise startup fails, as it does for a method that carries another clew handler annotation
 * (such as {@link ClewPrompt}) as well. Tools are registered only from singleton beans declared
 * directly: a prototype or scoped bean, or a {@code FactoryBean} product, with tool methods gets a
 * startup warning instead. The tool name travels in the {@code Mcp-Name} HTTP header, so it must be
 * printable ASCII.
 *
 * <p>Each parameter is an argument, except a {@link ClewToolContext} parameter, which receives the
 * running request (to report {@link Progress}, for example) and never appears in the input schema.
 *
 * <p>Failures are safe by default. A {@link ClewToolException} shows its message to the model, as
 * does an exception a registered {@link ClewExceptionTranslator} maps to a {@link ToolError}; both
 * reach the client as an error result. Any other exception is logged and the model sees only "Tool
 * execution failed". A bad or missing argument is an error result naming the argument.
 *
 * <p>A tool whose return type is structured (a record, a bean, a collection: anything but text,
 * content or {@code void}) advertises an output schema, so it must not return {@code null}; a
 * {@code null} is logged and reported to the model as "Tool execution failed".
 *
 * <p>To fail the request itself with a JSON-RPC error instead of an error result, throw {@link
 * ClewProtocolException}, or have a translator return a {@link ProtocolError}. Throwing
 * clew-engine's internal {@code JsonRpcException} (or any of its subclasses) from a tool is not
 * supported: it is not part of the API and its handling may change in any version.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface ClewTool {

  /** The tool name, printable ASCII only; empty means the method name in snake_case. */
  String name() default "";

  /** A human-readable title; empty means none. */
  String title() default "";

  /**
   * What the tool does, for the model, which reads it to decide when to call the tool. Required:
   * blank (after {@code ${...}} resolution) fails startup. Each argument needs a Swagger
   * {@code @Schema(description)} too, as does each component of a record the tool takes.
   */
  String description() default "";

  /**
   * Whether the tool changes nothing in its environment (the {@code readOnlyHint}); {@link
   * Hint#DEFAULT} states nothing, and the hint is then not sent.
   */
  Hint readOnly() default Hint.DEFAULT;

  /**
   * Whether the tool may destroy or overwrite data (the {@code destructiveHint}); only meaningful
   * when the tool is not read-only. {@link Hint#DEFAULT} states nothing.
   */
  Hint destructive() default Hint.DEFAULT;

  /**
   * Whether calling the tool again with the same arguments has no further effect (the {@code
   * idempotentHint}); only meaningful when the tool is not read-only. {@link Hint#DEFAULT} states
   * nothing.
   */
  Hint idempotent() default Hint.DEFAULT;

  /**
   * Whether the tool reaches beyond a closed set of things it controls, such as the open web (the
   * {@code openWorldHint}). {@link Hint#DEFAULT} states nothing.
   */
  Hint openWorld() default Hint.DEFAULT;

  /**
   * A classpath resource holding the tool's input schema, to advertise instead of the generated
   * one; empty means generate it from the method's parameters.
   *
   * <p>The path is resolved from the classpath root with the bean class's class loader, for example
   * {@code "schemas/register.json"} (no {@code classpath:} prefix). Use it for schema keywords no
   * Java signature produces, such as {@code allOf} or {@code if}/{@code then}. The resource is read
   * once at startup, which fails, naming the tool, if it is missing, is not valid JSON, or its root
   * is not {@code "type": "object"}.
   *
   * <p>Binding still follows the method signature, so the schema must agree with it: its {@code
   * properties} must name exactly the method's arguments (a {@link ClewToolContext} parameter is
   * not one), its top-level {@code required} must list every required argument, and its {@code
   * x-mcp-header} annotations must be exactly those of {@link ClewParam#header()}; otherwise
   * startup fails. A header property's {@code type} must suit its parameter's Java type, or startup
   * fails naming the parameter: {@code "string"} for a {@code String}, an enum or another type
   * converted from a string (such as {@code UUID}), {@code "integer"} for an integral number and
   * {@code "boolean"} for a boolean, or an {@code Optional} of one. Other property <em>types</em>
   * are not cross-checked: an argument whose value does not bind to its parameter's type is
   * reported to the model as a bad argument at call time, as usual.
   *
   * <p>The resource is read by the application's Jackson mapper, the one that binds the arguments.
   * Supply a schema here also when a custom serializer or deserializer changes a type's JSON shape:
   * the generated schema cannot see it.
   */
  String inputSchema() default "";

  /**
   * A classpath resource holding the tool's output schema, to advertise instead of the generated
   * one; empty means generate it from the method's return type.
   *
   * <p>The path is resolved from the classpath root with the bean class's class loader, for example
   * {@code "schemas/order-summary.json"} (no {@code classpath:} prefix). Use it when the generated
   * schema cannot describe what the tool sends: a custom serializer changes a type's JSON shape, or
   * the result needs keywords no Java type produces. The resource is read once at startup by the
   * application's Jackson mapper; startup fails, naming the tool, if it is missing, is not valid
   * JSON, or is not a JSON object. Any JSON Schema 2020-12 schema is allowed: its root may be of
   * any {@code type}, as {@code structuredContent} may be any JSON value.
   *
   * <p>It replaces the generated schema for any return type with structured content, including a
   * {@code CallToolResult} (whose {@code structuredContent} the tool then promises conforms) and a
   * {@code ToolResult}. A result must conform to the schema (the MCP specification requires it);
   * with output validation on, one that does not, or that carries no {@code structuredContent},
   * becomes an error result. Startup fails, naming the tool, for a return type that has no
   * structured content: {@code void}, a {@code CharSequence}, or content blocks (one, or a
   * collection, array or stream of them).
   */
  String outputSchema() default "";
}
