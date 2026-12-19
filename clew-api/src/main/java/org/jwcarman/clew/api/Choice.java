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

import java.util.List;
import java.util.Objects;

/**
 * One option a user picks from in an elicitation form: the value the handler receives, and the
 * title the form shows for it. Pass a list of choices to {@link ElicitOptions#choices(String,
 * List)}.
 *
 * <pre>{@code
 * Choice cleveland = Choice.of("cle", "Cleveland");
 * Choice plain = Choice.of("Columbus"); // shown as "Columbus"
 * }</pre>
 *
 * @param value the value the answer carries and the record receives; not null
 * @param title the text the form shows; not null
 */
public record Choice(String value, String title) {

  /** Checks that neither part is null. */
  public Choice {
    Objects.requireNonNull(value, "value");
    Objects.requireNonNull(title, "title");
  }

  /**
   * Returns a choice whose value is {@code value} and whose form title is {@code title}.
   *
   * <pre>{@code
   * Choice.of("cle", "Cleveland")
   * }</pre>
   *
   * @param value the value the record receives
   * @param title the text the form shows
   * @return the choice
   */
  public static Choice of(String value, String title) {
    return new Choice(value, title);
  }

  /**
   * Returns a choice shown with its own value as the title.
   *
   * <pre>{@code
   * Choice.of("Columbus")
   * }</pre>
   *
   * @param value the value the record receives, also shown on the form
   * @return the choice
   */
  public static Choice of(String value) {
    return new Choice(value, value);
  }
}
