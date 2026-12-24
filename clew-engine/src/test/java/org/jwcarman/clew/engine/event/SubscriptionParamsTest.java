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
package org.jwcarman.clew.engine.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.model.event.StreamEventsParams;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** The members that a poll has too are covered by {@code HostedPollTest}. */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class SubscriptionParamsTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Test
  void every_member_is_read() {
    JsonNode sent =
        JSON.readTree(
            "{\"name\":\"a\",\"arguments\":{\"k\":1},\"cursor\":\"c\",\"maxAgeMs\":0,"
                + "\"heartbeatMs\":1,\"_meta\":{}}");

    assertThat(SubscriptionParams.stream(sent))
        .isEqualTo(
            new StreamEventsParams(
                "a", (ObjectNode) JSON.readTree("{\"k\":1}"), "c", 0L, 1L, null));
  }

  @Test
  void only_the_name_is_required_and_null_is_absent() {
    JsonNode sent = JSON.readTree("{\"name\":\"a\",\"cursor\":null,\"heartbeatMs\":null}");

    assertThat(SubscriptionParams.stream(sent))
        .isEqualTo(new StreamEventsParams("a", null, null, null, null, null));
  }

  @ParameterizedTest
  @ValueSource(strings = {"0", "-1", "1.5", "\"1000\"", "true"})
  void heartbeat_ms_must_be_a_positive_integer(String heartbeat) {
    JsonNode sent = JSON.readTree("{\"name\":\"a\",\"heartbeatMs\":" + heartbeat + "}");

    assertThatThrownBy(() -> SubscriptionParams.stream(sent))
        .isInstanceOf(JsonRpcException.InvalidParams.class)
        .hasMessage("events/stream heartbeatMs must be an integer of at least 1");
  }

  @Test
  void a_heartbeat_past_a_long_is_the_longest() {
    JsonNode sent = JSON.readTree("{\"name\":\"a\",\"heartbeatMs\":99999999999999999999}");

    assertThat(SubscriptionParams.stream(sent).heartbeatMs()).isEqualTo(Long.MAX_VALUE);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      quoteCharacter = '`',
      value = {
        "[] | events/stream params must be an object",
        "{} | events/stream name must be a non-empty string",
        "{\"name\":\"a\",\"cursor\":1} | events/stream cursor must be a string or null"
      })
  void a_message_names_the_method(String params, String message) {
    JsonNode sent = JSON.readTree(params);

    assertThatThrownBy(() -> SubscriptionParams.stream(sent)).hasMessage(message);
  }
}
