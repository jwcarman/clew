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
package org.jwcarman.clew.api.resource;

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
 * Marks a bean method as an MCP resource template: a family of resources whose URIs match an RFC
 * 6570 URI template. Annotate the concrete method: an annotation on an interface method alone is
 * not seen, and the scanner warns about it at startup.
 *
 * <p>The method must be a public instance method, and not {@code final} on a proxied bean;
 * otherwise startup fails. Templates are registered only from singleton beans declared directly, as
 * tools are. A method carries only one clew handler annotation.
 *
 * <p><strong>Template.</strong> {@link #uriTemplate()} starts with a scheme (such as {@code
 * docs://}) and is printable ASCII. It may use two kinds of expression: {@code {name}}, which
 * matches one or more characters other than {@code /}, {@code ?} and {@code #} (one path segment),
 * and {@code {+name}}, which also matches {@code /} (a multi-segment path) but never {@code ?} or
 * {@code #}. For example {@code files://{bucket}/{+path}} reads {@code
 * files://docs/guides/install.md} with {@code bucket} = {@code docs} and {@code path} = {@code
 * guides/install.md}. Any other operator ({@code {#x}}, {@code {?x}}, ...), a modifier ({@code
 * {x*}}, {@code {x:3}}) or a list ({@code {x,y}}) fails startup, as does a variable used twice, two
 * expressions with no literal text between them ({@code {a}{b}}), more than one {@code {+name}}, a
 * literal starting with {@code %} right after a {@code {name}} (that variable could then never hold
 * a percent-escape), or a template with no variable (use {@link ClewResource} for a fixed URI). A
 * {@code {name}} value cannot contain the first character of the literal that follows it: in {@code
 * dates://{y}-{m}}, {@code y} cannot contain {@code -}, so a client percent-encodes it ({@code
 * %2D}), as it does {@code /}. A requested URI longer than 2048 characters matches no template. A
 * variable's value is percent-decoded ({@code a%2Fb} is {@code a/b}; {@code +} stays a plus); a URI
 * with a malformed escape matches nothing.
 *
 * <p><strong>Which handler reads a URI.</strong> A static {@link ClewResource} at exactly the URI
 * wins. Otherwise the templates are tried by most literal characters (everything outside the
 * expressions), then by fewer {@code {+name}} variables, then in registration order; the first
 * match reads it. Two templates that differ only in their variable names would match the same URIs
 * and fail startup naming both. A URI no handler matches gets invalid params, "Resource not found",
 * with the URI as data.
 *
 * <p><strong>Parameters.</strong> Each variable binds the parameter of the same name ({@link
 * ClewParam#name()} renames one); the parameters must be exactly the template's variables, plus an
 * optional {@link ClewResourceContext}, or startup fails naming the variable or parameter. The
 * value arrives as a string and is converted to the parameter's type: {@code String}, a primitive
 * or its wrapper, an enum (by constant name), {@code UUID}, {@code URI}, {@code BigInteger}, {@code
 * BigDecimal}, a {@code java.time} value type (ISO-8601) or an {@code Optional} of one. Under
 * Spring Boot the conversion is Spring's ({@code ApplicationConversionService}) with the
 * application's {@code Converter}, {@code GenericConverter} and {@code Formatter} beans added, so
 * an application type with a converter works as it does for a {@code @PathVariable}. Spring's
 * conversion is used as it is, so it is looser than clew's own default: a {@code boolean} also
 * accepts {@code yes}, {@code on} or {@code 1}, values are trimmed, and a comma-separated value
 * converts to a collection. A parameter type that cannot be converted fails startup naming the
 * parameter; a value that fails to convert fails the request with invalid params naming the
 * variable.
 *
 * <p><strong>Results.</strong> As for {@link ClewResource}: a {@code String}, a {@code byte[]}, any
 * {@code ResourceContents}, a {@code List} of them, a whole {@code ReadResourceResult}, or a Spring
 * {@code org.springframework.core.io.Resource}. Check a variable before building a file path from
 * it: the client chooses its value, which may hold {@code ../}. Contents built from a {@code
 * String} or {@code byte[]} carry the requested URI and {@link #mimeType()}. Returning {@code null}
 * means that resource does not exist: the client gets "Resource not found" with the URI as data.
 *
 * <p><strong>Errors.</strong> To fail the request with a JSON-RPC error the client sees, throw
 * {@link ClewProtocolException}, or register a {@link ClewExceptionTranslator} that returns a
 * {@link ProtocolError}. Any other exception, a {@link ClewToolException} included, is logged and
 * the client gets only "Internal error".
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface ClewResourceTemplate {

  /** The RFC 6570 URI template, with a scheme, printable ASCII only. */
  String uriTemplate();

  /** The template name; empty means the method name in snake_case. */
  String name() default "";

  /** A human-readable title; empty means none. */
  String title() default "";

  /**
   * The resources the template reads. Required: blank (after {@code ${...}} resolution) fails
   * startup. Each variable's parameter needs a Swagger {@code @Schema(description)} too.
   */
  String description() default "";

  /** The MIME type of every matching resource's contents; empty means none. */
  String mimeType() default "";
}
