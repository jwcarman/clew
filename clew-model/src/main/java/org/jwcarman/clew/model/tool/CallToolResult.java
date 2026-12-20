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
package org.jwcarman.clew.model.tool;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.Map;
import org.jwcarman.clew.model.ResultType;
import org.jwcarman.clew.model.content.ContentBlock;

/**
 * Spec type {@code CallToolResult}: the result of {@code tools/call}.
 *
 * <p>Build one with {@link #of} or {@link #error}, which set {@code resultType} to {@link
 * ResultType#COMPLETE}, and add the optional fields with the {@code with} methods, which return a
 * copy. The canonical constructor gains a parameter whenever the spec adds a field.
 */
@JsonInclude(Include.NON_NULL)
public record CallToolResult(
    @JsonProperty("_meta") Map<String, Object> meta,
    String resultType,
    List<ContentBlock> content,
    Object structuredContent,
    Boolean isError) {

  /** Returns a complete, successful result with the given content. */
  public static CallToolResult of(ContentBlock... content) {
    return of(List.of(content));
  }

  /** Returns a complete, successful result with the given content. */
  public static CallToolResult of(List<? extends ContentBlock> content) {
    return new CallToolResult(null, ResultType.COMPLETE, List.copyOf(content), null, null);
  }

  /**
   * Returns a complete result flagged as a tool error ({@code isError}), with the given content.
   */
  public static CallToolResult error(ContentBlock... content) {
    return error(List.of(content));
  }

  /**
   * Returns a complete result flagged as a tool error ({@code isError}), with the given content.
   */
  public static CallToolResult error(List<? extends ContentBlock> content) {
    return new CallToolResult(null, ResultType.COMPLETE, List.copyOf(content), null, true);
  }

  /** Returns a copy with the given structured content, which should match the output schema. */
  public CallToolResult withStructuredContent(Object structuredContent) {
    return new CallToolResult(meta, resultType, content, structuredContent, isError);
  }

  /** Returns a copy with the given {@code _meta}. */
  public CallToolResult withMeta(Map<String, Object> meta) {
    return new CallToolResult(meta, resultType, content, structuredContent, isError);
  }
}
