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

package org.jwcarman.clew.engine.tool;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jwcarman.clew.api.ToolError;
import org.jwcarman.clew.model.CallToolResult;
import org.jwcarman.clew.model.ContentBlock;
import org.jwcarman.clew.model.TextContent;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Maps a tool's return value to a {@link CallToolResult}; the one place that mapping lives.
 *
 * <p>Rules, in order: a {@code CallToolResult} passes through unchanged (even if its {@code
 * resultType} is missing); a {@code String} becomes one text block; a {@code ContentBlock} becomes
 * a one-block list; {@code null} (a {@code void} tool included) becomes empty content; anything
 * else becomes {@code structuredContent} plus one text block holding the same JSON. Every result
 * clew builds has {@code resultType} {@code "complete"}.
 */
public final class ToolResultMapper {

  private static final String COMPLETE = "complete";

  /** The {@code _meta} key under which an error's code and details are sent. */
  static final String ERROR_META_KEY = "org.jwcarman.clew/error";

  private final ObjectMapper json;

  /** Creates a mapper that serializes structured results with {@code json}. */
  public ToolResultMapper(ObjectMapper json) {
    this.json = Objects.requireNonNull(json, "json");
  }

  /** Maps the value a tool returned (null for none). */
  public CallToolResult map(Object returnValue) {
    return switch (returnValue) {
      case null -> result(List.of(), null);
      case CallToolResult passthrough -> passthrough;
      case String text -> result(List.of(text(text)), null);
      case ContentBlock block -> result(List.of(block), null);
      default -> structured(returnValue);
    };
  }

  /** Builds an {@code isError} result with one text block. */
  public static CallToolResult error(String message) {
    return new CallToolResult(null, COMPLETE, List.of(text(message)), null, true);
  }

  /**
   * Builds an {@code isError} result from a {@link ToolError}: one text block with the message and,
   * when the error has a code or details, {@code {"code": ..., "details": ...}} (nulls omitted)
   * under {@code _meta}. It never uses {@code structuredContent}, which must match the tool's
   * output schema.
   */
  public static CallToolResult error(ToolError error) {
    Map<String, Object> meta = null;
    if (error.code() != null || error.details() != null) {
      Map<String, Object> body = new LinkedHashMap<>();
      if (error.code() != null) {
        body.put("code", error.code());
      }
      if (error.details() != null) {
        body.put("details", error.details());
      }
      meta = Map.of(ERROR_META_KEY, body);
    }
    return new CallToolResult(meta, COMPLETE, List.of(text(error.message())), null, true);
  }

  private CallToolResult structured(Object value) {
    JsonNode tree = json.valueToTree(value);
    return result(List.of(text(json.writeValueAsString(tree))), tree);
  }

  private static CallToolResult result(List<ContentBlock> content, Object structured) {
    return new CallToolResult(null, COMPLETE, content, structured, null);
  }

  private static TextContent text(String text) {
    return new TextContent(text, null, null);
  }
}
