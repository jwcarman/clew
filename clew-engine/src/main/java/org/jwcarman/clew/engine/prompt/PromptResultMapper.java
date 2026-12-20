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
package org.jwcarman.clew.engine.prompt;

import java.util.List;
import org.jwcarman.clew.engine.handler.internal.UserValues;
import org.jwcarman.clew.model.ResultType;
import org.jwcarman.clew.model.Role;
import org.jwcarman.clew.model.content.ContentBlock;
import org.jwcarman.clew.model.content.TextContent;
import org.jwcarman.clew.model.prompt.GetPromptResult;
import org.jwcarman.clew.model.prompt.PromptMessage;
import tools.jackson.databind.ObjectMapper;

/**
 * Turns what a prompt method returned into its {@code prompts/get} result. A {@link
 * GetPromptResult} is sent as it is (a null {@code resultType} becomes {@code complete}); anything
 * else is wrapped in a result that carries the prompt's description. The user's values inside
 * (every {@code _meta} value, in the result, its content blocks and embedded contents) are written
 * to JSON trees by the binding mapper.
 */
public final class PromptResultMapper {

  private final UserValues values;

  /** Creates a mapper whose user values inside the result are written by {@code binding}. */
  public PromptResultMapper(ObjectMapper binding) {
    this.values = new UserValues(binding);
  }

  /**
   * Maps a prompt's non-null return value.
   *
   * @param description the prompt's description, or null for none
   * @throws IllegalArgumentException if the value is not of a type a prompt may return
   */
  public GetPromptResult map(Object value, String description) {
    return normalised(mapped(value, description));
  }

  private GetPromptResult mapped(Object value, String description) {
    return switch (value) {
      case GetPromptResult result when result.resultType() == null ->
          new GetPromptResult(
              result.meta(), ResultType.COMPLETE, result.description(), result.messages());
      case GetPromptResult result -> result;
      case List<?> messages ->
          built(messages.stream().map(PromptMessage.class::cast).toList(), description);
      case PromptMessage message -> built(List.of(message), description);
      case String text ->
          built(List.of(PromptMessage.of(Role.USER, TextContent.of(text))), description);
      case ContentBlock content ->
          built(List.of(PromptMessage.of(Role.USER, content)), description);
      default ->
          throw new IllegalArgumentException(
              "A prompt cannot return a " + value.getClass().getName());
    };
  }

  /** The result with its {@code _meta} and each message's content written by the binding mapper. */
  private GetPromptResult normalised(GetPromptResult result) {
    List<PromptMessage> messages =
        result.messages() == null
            ? null
            : result.messages().stream().map(this::normalisedMessage).toList();
    return new GetPromptResult(
        values.meta(result.meta()), result.resultType(), result.description(), messages);
  }

  /** The message (null stays null, for the result check to reject) with its content normalised. */
  private PromptMessage normalisedMessage(PromptMessage message) {
    return message == null
        ? null
        : PromptMessage.of(message.role(), values.content(message.content()));
  }

  private static GetPromptResult built(List<PromptMessage> messages, String description) {
    return GetPromptResult.of(messages).withDescription(description);
  }
}
