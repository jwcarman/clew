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
package org.jwcarman.clew.engine.replay;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.replay.InputResponses.Answer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class InputResponsesTest {

  private static final JsonMapper WIRE = JsonMapper.builder().build();

  private static JsonNode json(String text) {
    return WIRE.readTree(text);
  }

  @Nested
  class Parsing {

    @Test
    void absent_input_responses_is_none() {
      InputResponses responses = InputResponses.parse(json("{\"name\":\"t\"}"));

      assertThat(responses.get("user_name")).isEmpty();
    }

    @Test
    void absent_params_is_none() {
      assertThat(InputResponses.parse(null).get("user_name")).isEmpty();
    }

    @Test
    void none_has_no_responses() {
      assertThat(InputResponses.none().get("user_name")).isEmpty();
    }

    @Test
    void null_input_responses_is_invalid_params() {
      JsonNode params = json("{\"inputResponses\":null}");

      assertThatThrownBy(() -> InputResponses.parse(params))
          .isExactlyInstanceOf(JsonRpcException.InvalidParams.class)
          .hasMessage("inputResponses must be an object")
          .extracting(e -> ((JsonRpcException) e).code())
          .isEqualTo(ErrorCodes.INVALID_PARAMS);
    }

    @ParameterizedTest
    @ValueSource(strings = {"[]", "\"x\"", "1", "true"})
    void non_object_input_responses_is_invalid_params(String value) {
      JsonNode params = json("{\"inputResponses\":" + value + "}");

      assertThatThrownBy(() -> InputResponses.parse(params))
          .isExactlyInstanceOf(JsonRpcException.InvalidParams.class)
          .hasMessage("inputResponses must be an object");
    }

    @Test
    void get_returns_the_response_for_a_key_and_ignores_others() {
      InputResponses responses =
          InputResponses.parse(
              json(
                  "{\"inputResponses\":{\"user_name\":{\"action\":\"cancel\"},"
                      + "\"other\":{\"action\":\"decline\"}}}"));

      assertThat(responses.get("user_name")).contains(json("{\"action\":\"cancel\"}"));
      assertThat(responses.get("missing")).isEmpty();
    }

    @Test
    void a_json_null_response_is_present() {
      InputResponses responses = InputResponses.parse(json("{\"inputResponses\":{\"k\":null}}"));

      assertThat(responses.get("k")).contains(json("null"));
    }
  }

  @Nested
  class Answers {

    private void assertInvalid(String key, JsonNode response) {
      assertThatThrownBy(() -> InputResponses.answer(key, response))
          .isExactlyInstanceOf(JsonRpcException.InvalidParams.class)
          .hasMessage("Invalid input response '" + key + "'");
    }

    @Test
    void number_response_is_invalid() {
      JsonNode responses = json("{\"user_name\": 12345}");

      assertInvalid("user_name", responses.get("user_name"));
    }

    @Test
    void null_response_is_invalid() {
      assertInvalid("user_name", json("null"));
    }

    @Test
    void missing_response_is_invalid() {
      assertInvalid("user_name", null);
    }

    @Test
    void unknown_action_is_invalid() {
      assertInvalid("user_name", json("{\"action\":\"maybe\"}"));
    }

    @Test
    void missing_action_is_invalid() {
      assertInvalid("user_name", json("{\"content\":{\"name\":\"Ada\"}}"));
    }

    @Test
    void non_string_action_is_invalid() {
      assertInvalid("user_name", json("{\"action\":[\"accept\"]}"));
    }

    @Test
    void action_is_case_sensitive() {
      assertInvalid("user_name", json("{\"action\":\"ACCEPT\",\"content\":{}}"));
    }

    @Test
    void accept_without_content_is_invalid() {
      assertInvalid("user_name", json("{\"action\":\"accept\"}"));
    }

    @Test
    void accept_with_non_object_content_is_invalid() {
      assertInvalid("user_name", json("{\"action\":\"accept\",\"content\":\"Ada\"}"));
    }

    @Test
    void accept_with_null_content_is_invalid() {
      assertInvalid("user_name", json("{\"action\":\"accept\",\"content\":null}"));
    }

    @Test
    void accept_carries_the_content() {
      Answer answer =
          InputResponses.answer(
              "user_name", json("{\"action\":\"accept\",\"content\":{\"name\":\"Ada\"}}"));

      assertThat(answer).isEqualTo(new Answer("accept", json("{\"name\":\"Ada\"}")));
    }

    @Test
    void decline_needs_no_content() {
      Answer answer = InputResponses.answer("user_name", json("{\"action\":\"decline\"}"));

      assertThat(answer).isEqualTo(new Answer("decline", null));
    }

    @Test
    void cancel_needs_no_content() {
      Answer answer = InputResponses.answer("user_name", json("{\"action\":\"cancel\"}"));

      assertThat(answer).isEqualTo(new Answer("cancel", null));
    }

    @Test
    void content_sent_with_a_decline_is_dropped() {
      Answer answer =
          InputResponses.answer(
              "user_name", json("{\"action\":\"decline\",\"content\":{\"name\":\"Ada\"}}"));

      assertThat(answer.content()).isNull();
    }

    @Test
    void key_is_log_safe_in_the_message() {
      JsonNode response = json("12345");

      assertThatThrownBy(() -> InputResponses.answer("user\nname\u0007", response))
          .isExactlyInstanceOf(JsonRpcException.InvalidParams.class)
          .hasMessage("Invalid input response 'username'");
    }

    @Test
    void long_key_is_truncated_in_the_message() {
      String key = "k".repeat(500);
      JsonNode response = json("12345");

      assertThatThrownBy(() -> InputResponses.answer(key, response))
          .isExactlyInstanceOf(JsonRpcException.InvalidParams.class)
          .hasMessage("Invalid input response '" + "k".repeat(100) + "...'");
    }
  }
}
