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
package org.jwcarman.clew.api.completion;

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
import org.jwcarman.clew.api.prompt.ClewPrompt;
import org.jwcarman.clew.api.resource.ClewResource;
import org.jwcarman.clew.api.resource.ClewResourceTemplate;

/**
 * Marks a bean method as the completer of one argument of a {@link ClewPrompt} or one variable of a
 * {@link ClewResourceTemplate}, answering {@code completion/complete}. Annotate the concrete
 * method: an annotation on an interface method alone is not seen, and the scanner warns about it at
 * startup.
 *
 * <p>The method must be a public instance method, and not {@code final} on a proxied bean;
 * otherwise startup fails. Completers are registered only from singleton beans declared directly,
 * as tools are. A method carries only one clew handler annotation: a completer cannot also be the
 * prompt or template it completes.
 *
 * <p><strong>Target.</strong> Set exactly one of {@link #prompt()} (a prompt name) and {@link
 * #resourceTemplate()} (a URI template exactly as written on its {@code @ClewResourceTemplate}),
 * and set {@link #argument()} to one of that prompt's arguments or that template's variables.
 * Startup fails if both or neither are set, if the prompt or template does not exist, if the
 * argument is not one of its arguments, or if another completer already completes the same argument
 * (naming both beans). The {@code completions} capability and {@code completion/complete} exist
 * only when at least one completer does. A request for an argument the prompt or template has but
 * no completer completes gets an empty list; an unknown prompt, template or argument gets invalid
 * params, as does a {@code ref/resource} naming a static {@link ClewResource}, which has no
 * arguments to complete.
 *
 * <p><strong>Parameters.</strong> Each parameter, other than a {@link ClewCompletionContext}, names
 * one of the prompt's arguments or the template's variables ({@link ClewParam#name()} renames one),
 * or startup fails. The parameter named {@link #argument()} receives the partial value the user has
 * typed so far; the others receive the values the client already resolved ({@code
 * context.arguments}). Values arrive as strings and are converted as prompt arguments are: {@code
 * String}, a primitive or its wrapper, an enum, {@code UUID}, {@code URI}, {@code BigInteger},
 * {@code BigDecimal}, a {@code java.time} value type or an {@code Optional} of one, and under
 * Spring Boot any type with a {@code Converter} or {@code Formatter} bean. A parameter type that
 * cannot be converted fails startup. A client need not send context arguments, so every parameter
 * other than the completed argument (and a {@code ClewCompletionContext}) must be an {@code
 * Optional} or carry a known {@code @Nullable} on a reference type, or startup fails naming it; a
 * primitive fails too, since its absent value could not be told from a sent one. A value that fails
 * to convert gets invalid params naming it.
 *
 * <p><strong>Results.</strong> The method returns a {@code List<String>} or a whole {@code
 * CompleteResult} (its {@code total}, {@code hasMore} and {@code _meta} are kept; a null {@code
 * resultType} becomes {@code complete}). Any other return type fails startup. The spec allows at
 * most 100 values: clew sends the first 100 of a longer list, with {@code hasMore} true and {@code
 * total} the number of values there were (or the result's own larger {@code total}). Returning
 * {@code null}, or a list holding {@code null}, is a failure: the client gets an internal error and
 * the server logs a warning.
 *
 * <p><strong>Errors.</strong> To fail the request with a JSON-RPC error the client sees, throw
 * {@link ClewProtocolException}, or register a {@link ClewExceptionTranslator} that returns a
 * {@link ProtocolError}. Any other exception, a {@link ClewToolException} included, is logged and
 * the client gets only "Internal error".
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface ClewCompletion {

  /** The name of the prompt whose argument this completes; empty when completing a template. */
  String prompt() default "";

  /**
   * The URI template, exactly as written, whose variable this completes; empty when completing a
   * prompt.
   */
  String resourceTemplate() default "";

  /** The prompt argument or template variable this completes. */
  String argument();
}
