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

import java.util.Map;
import java.util.Objects;

/**
 * A tool's result with its structured value kept apart from the text the model reads. Return one
 * instead of the bare value when the text the model sees should differ from the data a view
 * renders:
 *
 * <pre>{@code
 * return ToolResult.of(new MapView(room, exits)).withText("You are in the Hall.");
 * }</pre>
 *
 * <p>The {@code value} becomes the result's {@code structuredContent}, and the tool's output schema
 * is the schema of {@code T}, exactly as if the method returned {@code T}. The {@code text}
 * replaces the JSON text that would otherwise fill {@code content}; without it the JSON is sent.
 * The {@code meta} becomes the result's {@code _meta}.
 *
 * <p>A raw {@code ToolResult}, {@code ToolResult<?>} or {@code ToolResult<Object>} return has no
 * output schema, as a method returning {@code Object} has none.
 *
 * @param <T> the type of the structured value
 * @param value the structured value; never null
 * @param text the text shown to the model, or null to send the value's JSON
 * @param meta the result's {@code _meta}, or null for none
 */
public record ToolResult<T>(T value, String text, Map<String, Object> meta) {

  /**
   * Validates that the value is present. Prefer {@link #of(Object)} and the {@code with} methods.
   */
  public ToolResult {
    Objects.requireNonNull(value, "value");
  }

  /**
   * Returns a result carrying {@code value} as its structured content.
   *
   * @param value the structured value; never null
   * @param <T> the type of the value
   * @return a result with no text override and no {@code _meta}
   * @throws NullPointerException if {@code value} is null
   */
  public static <T> ToolResult<T> of(T value) {
    return new ToolResult<>(value, null, null);
  }

  /**
   * Returns a copy whose {@code content} is {@code text} instead of the value's JSON.
   *
   * @param text the text shown to the model
   * @return the copy
   */
  public ToolResult<T> withText(String text) {
    return new ToolResult<>(value, text, meta);
  }

  /**
   * Returns a copy carrying {@code meta} as the result's {@code _meta}; its values are written with
   * the application's JSON mapper.
   *
   * @param meta the {@code _meta} entries
   * @return the copy
   */
  public ToolResult<T> withMeta(Map<String, Object> meta) {
    return new ToolResult<>(value, text, meta);
  }
}
