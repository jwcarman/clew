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
package org.jwcarman.clew.engine.handler;

import java.util.Optional;

/** Checks whether a value can travel in an HTTP header unchanged. */
public final class HeaderSafe {

  private HeaderSafe() {}

  /**
   * Requires that the handler {@code name} can travel in the {@code Mcp-Name} header, since a
   * client could never call it otherwise.
   *
   * @param subject names the handler method, as {@link HandlerMethod#describe} does
   * @throws IllegalStateException if it cannot, naming the subject and the problem
   */
  public static void requireName(String subject, String name) {
    require(subject, "name", name, "call");
  }

  /**
   * Requires that the resource {@code uri} can travel in the {@code Mcp-Name} header of {@code
   * resources/read}, since a client could never read it otherwise.
   *
   * @param subject names the handler method, as {@link HandlerMethod#describe} does
   * @throws IllegalStateException if it cannot, naming the subject and the problem
   */
  public static void requireUri(String subject, String uri) {
    require(subject, "URI", uri, "read");
  }

  private static void require(String subject, String what, String value, String verb) {
    problem(value)
        .ifPresent(problem -> {
          throw new IllegalStateException(
              ("%s has the %s '%s', which cannot travel in the Mcp-Name header, so clients could"
                      + " never %s it: %s")
                  .formatted(subject, what, value.replaceAll("\\p{Cntrl}", "?"), verb, problem));
        });
  }

  /**
   * Returns why {@code value} cannot travel in an HTTP header unchanged, or empty if it can: a
   * header value must be printable ASCII, and the container trims leading and trailing whitespace.
   */
  public static Optional<String> problem(String value) {
    if (!value.equals(value.strip())) {
      return Optional.of(
          "it has leading or trailing whitespace, which is trimmed from a header value");
    }
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      if (c < 0x20 || c > 0x7E) {
        return Optional.of(
            ("it has a control or non-ASCII character at index %d; a header value must be"
                    + " printable ASCII")
                .formatted(i));
      }
    }
    return Optional.empty();
  }
}
