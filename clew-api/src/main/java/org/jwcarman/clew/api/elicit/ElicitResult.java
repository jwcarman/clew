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
package org.jwcarman.clew.api.elicit;

import java.util.Objects;
import java.util.Optional;

/**
 * The user's answer to an elicitation: accepted with a value, declined, or cancelled.
 *
 * <p>The interface is sealed, so a switch over the three results needs no default branch.
 *
 * @param <T> the type the accepted content is bound to
 */
public sealed interface ElicitResult<T>
    permits ElicitResult.Accepted, ElicitResult.Declined, ElicitResult.Cancelled {

  /**
   * The accepted value, or empty when the user declined or cancelled.
   *
   * @return the value of an {@link Accepted}, otherwise empty
   */
  default Optional<T> accepted() {
    return this instanceof Accepted<T>(T value) ? Optional.of(value) : Optional.empty();
  }

  /**
   * The accepted value, or a {@link ClewElicitationDeclinedException} when the user declined or
   * cancelled.
   *
   * <p>In a tool the exception is a tool error the model sees; in a prompt or resource the client
   * gets an internal error, and the server logs it at DEBUG, since a user's decline is not a server
   * fault.
   *
   * <pre>{@code
   * Confirm confirm = ctx.elicit("confirm", "Book it?", Confirm.class).orElseThrow();
   * }</pre>
   *
   * @return the value of an {@link Accepted}
   * @throws ClewElicitationDeclinedException {@link ClewElicitationDeclinedException#declined()}
   *     for a {@link Declined}, {@link ClewElicitationDeclinedException#cancelled()} for a {@link
   *     Cancelled}
   */
  default T orElseThrow() {
    return switch (this) {
      case Accepted<T>(T value) -> value;
      case Declined<T> _ -> throw ClewElicitationDeclinedException.declined();
      case Cancelled<T> _ -> throw ClewElicitationDeclinedException.cancelled();
    };
  }

  /**
   * The user accepted and supplied a value.
   *
   * @param value the bound content; never null
   * @param <T> the type the content is bound to
   */
  record Accepted<T>(T value) implements ElicitResult<T> {

    /** Validates that the value is present. */
    public Accepted {
      Objects.requireNonNull(value, "value");
    }
  }

  /**
   * The user explicitly declined.
   *
   * @param <T> the type the content would have been bound to
   */
  record Declined<T>() implements ElicitResult<T> {}

  /**
   * The user dismissed the request without choosing.
   *
   * @param <T> the type the content would have been bound to
   */
  record Cancelled<T>() implements ElicitResult<T> {}
}
