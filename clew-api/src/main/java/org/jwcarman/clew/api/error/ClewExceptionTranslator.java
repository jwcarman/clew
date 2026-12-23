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
package org.jwcarman.clew.api.error;

import java.util.Objects;
import java.util.function.Function;

/**
 * Turns an exception a handler throws into an error the client may see.
 *
 * <p>Return a {@link ToolError} to give a tool an error result the model sees, or a {@link
 * ProtocolError} to fail the request with that JSON-RPC error. Only a {@code ProtocolError} means
 * something outside tools (prompts, resources, completions): there a {@code ToolError} is logged
 * and the client gets only an internal error.
 *
 * <p>Declare the exception type explicitly, because a lambda loses its generic type. The most
 * specific type wins: the translator for the nearest superclass of the thrown exception is used.
 * Translators for the same type are ordered by Spring {@code @Order}, which is the list order the
 * engine is given; the first wins.
 *
 * <p>An {@link Error}, such as an {@code AssertionError}, is never translated, so no translator can
 * be declared for one: it ends the request.
 *
 * @param <E> the exception type handled
 */
public interface ClewExceptionTranslator<E extends Exception> {

  /** Returns the exception type this translator handles, including its subclasses. */
  Class<E> exceptionType();

  /** Translates the exception into the error to send to the client. */
  TranslatedError translate(E exception);

  /** Creates a translator for {@code type} from a function. */
  static <E extends Exception> ClewExceptionTranslator<E> of(
      Class<E> type, Function<? super E, ? extends TranslatedError> fn) {
    Objects.requireNonNull(type, "type");
    Objects.requireNonNull(fn, "fn");
    return new ClewExceptionTranslator<>() {
      @Override
      public Class<E> exceptionType() {
        return type;
      }

      @Override
      public TranslatedError translate(E exception) {
        return fn.apply(exception);
      }
    };
  }
}
