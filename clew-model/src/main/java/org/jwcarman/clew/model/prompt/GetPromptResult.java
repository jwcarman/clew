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
package org.jwcarman.clew.model.prompt;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.Map;
import org.jwcarman.clew.model.ResultType;

/**
 * Spec type {@code GetPromptResult}: the result of {@code prompts/get}.
 *
 * <p>Build one with {@link #of}, which sets {@code resultType} to {@link ResultType#COMPLETE}, and
 * add the optional fields with the {@code with} methods, which return a copy. The canonical
 * constructor gains a parameter whenever the spec adds a field.
 */
@JsonInclude(Include.NON_NULL)
public record GetPromptResult(
    @JsonProperty("_meta") Map<String, Object> meta,
    String resultType,
    String description,
    List<PromptMessage> messages) {

  /** Returns a complete result with the given messages. */
  public static GetPromptResult of(PromptMessage... messages) {
    return of(List.of(messages));
  }

  /** Returns a complete result with the given messages. */
  public static GetPromptResult of(List<PromptMessage> messages) {
    return new GetPromptResult(null, ResultType.COMPLETE, null, List.copyOf(messages));
  }

  /** Returns a copy with the given description of the prompt. */
  public GetPromptResult withDescription(String description) {
    return new GetPromptResult(meta, resultType, description, messages);
  }

  /** Returns a copy with the given {@code _meta}. */
  public GetPromptResult withMeta(Map<String, Object> meta) {
    return new GetPromptResult(meta, resultType, description, messages);
  }
}
