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
import org.jwcarman.clew.api.error.ClewExceptionTranslator;
import org.jwcarman.clew.api.error.ClewProtocolException;
import org.jwcarman.clew.api.error.ClewToolException;
import org.jwcarman.clew.api.error.ProtocolError;

/**
 * Marks a bean method as an MCP resource at a fixed URI. Annotate the concrete method: an
 * annotation on an interface method alone is not seen, and the scanner warns about it at startup.
 *
 * <p>The method must be a public instance method, and not {@code final} on a proxied bean;
 * otherwise startup fails. Resources are registered only from singleton beans declared directly, as
 * tools are. A method carries only one clew handler annotation: a resource method that is also
 * annotated as a tool (or any other handler) fails startup.
 *
 * <p><strong>URI.</strong> {@link #uri()} must be an absolute URI (one with a scheme, such as
 * {@code docs://readme} or {@code file:///notes.txt}). It travels in the {@code Mcp-Name} HTTP
 * header of {@code resources/read}, so it must be printable ASCII; percent-encode anything else.
 * Two resources at the same URI fail startup naming both beans.
 *
 * <p><strong>Parameters.</strong> A resource has no arguments: the method declares no parameter, or
 * only a {@link ClewResourceContext}. Any other parameter fails startup naming it.
 *
 * <p><strong>Results.</strong> The method returns a {@code String} (text contents), a {@code
 * byte[]} (sent base64-encoded as blob contents), any {@code ResourceContents}, a {@code List} of
 * them (or {@code List<? extends ResourceContents>}), or a whole {@code ReadResourceResult}, which
 * is sent as it is. Text and blob contents built from a {@code String} or {@code byte[]} carry the
 * resource's URI and {@link #mimeType()}. In a Spring application it may also return a Spring
 * {@code org.springframework.core.io.Resource}: its bytes are sent as text if they are valid UTF-8
 * and as a base64 blob if not, its MIME type comes from its file name unless {@link #mimeType()} is
 * set, and one that does not exist is the same as {@code null}. Any other return type, {@code void}
 * included, fails startup. Returning {@code null} means the resource does not exist right now: the
 * client gets invalid params, "Resource not found", with the URI as data. A list holding {@code
 * null} is a failure: the client gets an internal error and the server logs a warning.
 *
 * <p><strong>Errors.</strong> To fail the request with a JSON-RPC error the client sees, throw
 * {@link ClewProtocolException}, or register a {@link ClewExceptionTranslator} that returns a
 * {@link ProtocolError}. Any other exception, a {@link ClewToolException} included (it means
 * nothing outside a tool), is logged and the client gets only "Internal error".
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface ClewResource {

  /** The resource's absolute URI, printable ASCII only. */
  String uri();

  /** The resource name; empty means the method name in snake_case. */
  String name() default "";

  /** A human-readable title; empty means none. */
  String title() default "";

  /** What the resource holds. Required: blank (after {@code ${...}} resolution) fails startup. */
  String description() default "";

  /** The MIME type of the resource's contents, such as {@code text/plain}; empty means none. */
  String mimeType() default "";
}
