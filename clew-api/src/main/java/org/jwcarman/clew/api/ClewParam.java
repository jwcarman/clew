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
package org.jwcarman.clew.api;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Describes one argument of a {@link ClewTool} or {@link ClewPrompt} method, or names the variable
 * a {@link ClewResourceTemplate} method parameter binds, or the prompt argument or template
 * variable a {@link ClewCompletion} method parameter receives.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.PARAMETER)
public @interface ClewParam {

  /**
   * The argument name; empty means the Java parameter name, which needs the {@code -parameters}
   * compiler flag.
   */
  String name() default "";

  /** A description of the argument, for the model; empty means none. */
  String description() default "";

  /**
   * A short title for the field, shown by the client's form when the record that declares it is
   * elicited with {@code ctx.elicit}: put {@code @ClewParam(title = "Email address")} on the record
   * component. Empty means the form shows the property name. The description given here is shown
   * under the title.
   */
  String title() default "";

  /**
   * Whether the argument must be supplied. A parameter that is an {@code Optional}, {@code
   * OptionalInt}, {@code OptionalLong} or {@code OptionalDouble}, or that is not a primitive and
   * carries a known {@code @Nullable} (JSpecify, Jakarta, JSR-305, Spring, JetBrains, Checker
   * Framework, AndroidX or SpotBugs, matched by type), never is: left out or sent as null, it
   * receives the empty {@code Optional} or null, whatever {@code required} says: {@code true} is
   * the default, so it cannot override that.
   */
  boolean required() default true;

  /**
   * Mirrors a tool argument into the {@code Mcp-Param-<header>} HTTP request header (SEP-2243),
   * where a load balancer or gateway can route on it; empty means no header.
   *
   * <p>The argument's schema property gets {@code "x-mcp-header": "<header>"}, so HTTP clients send
   * the header with every call that has a value for the argument. The value is letters, digits and
   * {@code -} only, and unique within the tool ignoring case. The argument's schema type must be
   * {@code string}, {@code integer} or {@code boolean} (a {@code String}, an enum, an integral
   * number or a {@code boolean}, or an {@code Optional} of one); otherwise startup fails.
   *
   * <p>clew rejects a call whose header is missing while the argument has a value, is present while
   * the argument has none, is not valid (a malformed {@code =?base64?...?=} value, or a literal
   * value with a character other than visible ASCII, space and tab), or does not match the
   * argument, with JSON-RPC error -32020 (HTTP 400). Matching follows the type the schema
   * advertises: a {@code string} argument must be a JSON string equal to the decoded header; a
   * {@code boolean} must be a JSON boolean and the header exactly {@code true} or {@code false}; an
   * {@code integer} must be a JSON number with an integral value within -(2^53-1) to 2^53-1, and
   * the header a plain decimal of the same value ({@code 42} or {@code 42.0}; no exponent, no
   * {@code +}, no leading zeros). Any other JSON value is a mismatch. Any routing header sent more
   * than once is rejected: an {@code Mcp-Param-*}, {@code MCP-Protocol-Version}, {@code Mcp-Method}
   * or {@code Mcp-Name} header repeated on any request or notification is -32020, which is stricter
   * than the spec.
   *
   * <p>Only tool parameters may set this: on a prompt, resource template or completer parameter it
   * fails startup.
   */
  String header() default "";
}
