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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.model.GetPromptResult;
import org.jwcarman.clew.model.ImageContent;
import org.jwcarman.clew.model.PromptMessage;
import org.jwcarman.clew.model.ResultType;
import org.jwcarman.clew.model.Role;
import org.jwcarman.clew.model.TextContent;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class PromptResultMapperTest {

  private static final String DESCRIPTION = "Reviews code";

  private final PromptResultMapper mapper = new PromptResultMapper();

  @Nested
  class A_get_prompt_result {

    @Test
    void passes_through_as_it_is() {
      GetPromptResult result =
          GetPromptResult.of(PromptMessage.of(Role.ASSISTANT, TextContent.of("hi")))
              .withDescription("own")
              .withMeta(Map.of("k", "v"));

      assertThat(mapper.map(result, DESCRIPTION)).isSameAs(result);
    }

    @Test
    void with_a_null_result_type_becomes_complete() {
      List<PromptMessage> messages = List.of(PromptMessage.of(Role.USER, TextContent.of("hi")));
      GetPromptResult result = new GetPromptResult(null, null, "own", messages);

      assertThat(mapper.map(result, DESCRIPTION))
          .isEqualTo(new GetPromptResult(null, ResultType.COMPLETE, "own", messages));
    }
  }

  @Nested
  class A_clew_built_result {

    @Test
    void wraps_a_list_of_messages_with_the_description() {
      List<PromptMessage> messages =
          List.of(
              PromptMessage.of(Role.USER, TextContent.of("a")),
              PromptMessage.of(Role.ASSISTANT, TextContent.of("b")));

      assertThat(mapper.map(messages, DESCRIPTION))
          .isEqualTo(new GetPromptResult(null, ResultType.COMPLETE, DESCRIPTION, messages));
    }

    @Test
    void wraps_one_message() {
      PromptMessage message = PromptMessage.of(Role.ASSISTANT, TextContent.of("a"));

      assertThat(mapper.map(message, DESCRIPTION))
          .isEqualTo(new GetPromptResult(null, ResultType.COMPLETE, DESCRIPTION, List.of(message)));
    }

    @Test
    void makes_a_string_one_user_text_message() {
      assertThat(mapper.map("Review this", DESCRIPTION).messages())
          .containsExactly(PromptMessage.of(Role.USER, TextContent.of("Review this")));
    }

    @Test
    void makes_a_content_block_one_user_message() {
      ImageContent image = ImageContent.of("AAAA", "image/png");

      assertThat(mapper.map(image, DESCRIPTION).messages())
          .containsExactly(PromptMessage.of(Role.USER, image));
    }

    @Test
    void has_no_description_when_the_prompt_has_none() {
      assertThat(mapper.map("text", null).description()).isNull();
    }
  }

  @Test
  void an_unsupported_value_is_rejected() {
    Integer value = 42;

    assertThatThrownBy(() -> mapper.map(value, DESCRIPTION))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining(Integer.class.getName());
  }
}
