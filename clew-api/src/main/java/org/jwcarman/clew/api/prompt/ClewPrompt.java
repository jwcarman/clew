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
package org.jwcarman.clew.api.prompt;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.jwcarman.clew.api.ClewParam;
import org.jwcarman.clew.api.error.ClewExceptionTranslator;
import org.jwcarman.clew.api.error.ClewProtocolException;
import org.jwcarman.clew.api.error.ClewToolException;
import org.jwcarman.clew.api.error.ProtocolError;

/**
 * Marks a bean method as an MCP prompt. Annotate the concrete method: an annotation on an interface
 * method alone is not seen, and the scanner warns about it at startup.
 *
 * <p>The method must be a public instance method, and not {@code final} on a proxied bean;
 * otherwise startup fails. Prompts are registered only from singleton beans declared directly, as
 * tools are. The prompt name travels in the {@code Mcp-Name} HTTP header, so it must be printable
 * ASCII. A method carries only one clew handler annotation: a prompt method that is also annotated
 * as a tool (or any other handler) fails startup.
 *
 * <p><strong>Arguments.</strong> Each parameter is a prompt argument, named by the parameter (or
 * {@link ClewParam#name()}) and described by its Swagger {@code @Schema(description)}; a {@link
 * ClewPromptContext} parameter is not. Prompt arguments arrive as strings and are converted to the
 * parameter's type: {@code String}, a primitive or its wrapper, an enum (by constant name), {@code
 * UUID}, {@code URI}, {@code BigInteger}, {@code BigDecimal}, a {@code java.time} value type
 * (ISO-8601) or an {@code Optional} of one. Under Spring Boot the conversion is Spring's ({@code
 * ApplicationConversionService}) with the application's {@code Converter}, {@code GenericConverter}
 * and {@code Formatter} beans added, so an application type with a converter works as it does for a
 * {@code @PathVariable}. Spring's conversion is used as it is, so it is looser than clew's own
 * default: a {@code boolean} also accepts {@code yes}, {@code on} or {@code 1}, values are trimmed,
 * and a comma-separated value converts to a collection. A parameter type that cannot be converted
 * fails startup naming the parameter. An {@code Optional} parameter, or a non-primitive one with a
 * known {@code @Nullable}, is an optional argument. A missing required argument, or a value that
 * fails to convert, fails the request with invalid params naming the argument. Every argument value
 * the client sends must be a JSON string, whether the method declares it or not: any other value,
 * {@code null} included, fails the request with invalid params naming the argument. String
 * arguments the method does not declare are ignored.
 *
 * <p><strong>Results.</strong> The method returns a {@code String} (one user text message), any
 * content block such as {@code TextContent} or {@code ImageContent} (one user message), a {@code
 * PromptMessage}, a {@code List<PromptMessage>} (or a subtype, or {@code List<? extends
 * PromptMessage>}), or a whole {@code GetPromptResult}, which is sent as it is. Any other return
 * type, {@code void} included, fails startup. Returning {@code null}, or a list holding {@code
 * null}, is a failure: the client gets an internal error and the server logs a warning.
 *
 * <p><strong>Errors.</strong> To fail the request with a JSON-RPC error the client sees, throw
 * {@link ClewProtocolException}, or register a {@link ClewExceptionTranslator} that returns a
 * {@link ProtocolError}. Any other exception, a {@link ClewToolException} included (it means
 * nothing outside a tool), is logged and the client gets only "Internal error".
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface ClewPrompt {

  /** The prompt name, printable ASCII only; empty means the method name in snake_case. */
  String name() default "";

  /** A human-readable title; empty means none. */
  String title() default "";

  /**
   * What the prompt is for. Required: blank (after {@code ${...}} resolution) fails startup. Each
   * argument needs a Swagger {@code @Schema(description)} too.
   */
  String description() default "";
}
