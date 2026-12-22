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

package org.jwcarman.clew.api.tool;

import java.util.Collections;
import java.util.LinkedHashMap;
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
 * <p>{@code T} may be anything a tool method may return as structured data: a record, a bean, a
 * collection, a map, a number, a {@code String} (sent as a JSON string, so {@code
 * ToolResult<String>} asks for structured data where a bare {@code String} is text) or a {@code
 * JsonNode}. A raw {@code ToolResult}, {@code ToolResult<?>}, {@code ToolResult<Object>} or {@code
 * ToolResult<JsonNode>} return has no output schema, as a method returning {@code Object} has none.
 * Startup fails for a {@code T} that is not structured data ({@code Void}, a {@code
 * CallToolResult}, a content block or a collection of them, another {@code ToolResult}), or that a
 * tool method may not return ({@code Optional}, a future, a reactive publisher).
 *
 * <p>With a text, the result's {@code content} is that text alone: the serialized JSON the spec
 * suggests sending beside structured content is left out on purpose, so the model reads the text
 * and a view reads the data.
 *
 * @param <T> the type of the structured value
 * @param value the structured value; never null
 * @param text the text shown to the model, or null to send the value's JSON
 * @param meta the result's {@code _meta}, an unmodifiable copy in the order given, or null for none
 */
public record ToolResult<T>(T value, String text, Map<String, Object> meta) {

  /**
   * Validates that the value is present and copies {@code meta}. Prefer {@link #of(Object)} and the
   * {@code with} methods: the canonical constructor grows with new fields, so code that calls it or
   * deconstructs the record with a pattern breaks when one is added.
   *
   * @throws NullPointerException if {@code value} is null, or {@code meta} has a null key or value
   */
  public ToolResult {
    Objects.requireNonNull(value, "value");
    meta = meta == null ? null : orderedCopy(meta);
  }

  /** An unmodifiable copy of {@code meta} that keeps its iteration order, so the wire does too. */
  private static Map<String, Object> orderedCopy(Map<String, Object> meta) {
    Map<String, Object> copy = new LinkedHashMap<>();
    meta.forEach((key, entry) ->
        copy.put(
            Objects.requireNonNull(key, "meta key"),
            Objects.requireNonNull(entry, () -> "meta value of '" + key + "'")));
    return Collections.unmodifiableMap(copy);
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
   * @param text the text shown to the model, or null to send the value's JSON again
   * @return the copy
   */
  public ToolResult<T> withText(String text) {
    return new ToolResult<>(value, text, meta);
  }

  /**
   * Returns a copy carrying an unmodifiable copy of {@code meta}, in its iteration order, as the
   * result's {@code _meta}; its values are written with the application's JSON mapper. A key whose
   * value would be null is better left out, so a null key or value is refused.
   *
   * @param meta the {@code _meta} entries, or null for none
   * @return the copy
   * @throws NullPointerException if {@code meta} has a null key or value
   */
  public ToolResult<T> withMeta(Map<String, Object> meta) {
    return new ToolResult<>(value, text, meta);
  }
}
