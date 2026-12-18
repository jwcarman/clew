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
package org.jwcarman.clew.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class RequestMetaTest {

  private static final JsonNodeFactory NODES = JsonNodeFactory.instance;
  private static final String VERSION =
      "\"io.modelcontextprotocol/protocolVersion\":\"2026-07-28\"";
  private static final String CAPABILITIES =
      "\"io.modelcontextprotocol/clientCapabilities\":{\"elicitation\":{}}";

  private final JsonMapper json = JsonMapper.builder().build();

  private JsonNode params(String meta) {
    return json.readTree("{\"name\":\"x\",\"_meta\":{" + meta + "}}");
  }

  @Nested
  class Parsing {

    @Test
    void parses_the_version_and_capabilities() {
      RequestMeta meta = RequestMeta.parse(params(VERSION + "," + CAPABILITIES));

      assertThat(meta.protocolVersion()).isEqualTo("2026-07-28");
      assertThat(meta.clientCapabilities()).isEqualTo(json.readTree("{\"elicitation\":{}}"));
      assertThat(meta.progressToken()).isNull();
    }

    @Test
    void parses_a_string_token() {
      RequestMeta meta =
          RequestMeta.parse(params(VERSION + "," + CAPABILITIES + ",\"progressToken\":\"abc\""));

      assertThat(meta.progressToken()).isEqualTo(NODES.stringNode("abc"));
    }

    @Test
    void parses_an_integer_token() {
      RequestMeta meta =
          RequestMeta.parse(params(VERSION + "," + CAPABILITIES + ",\"progressToken\":42"));

      assertThat(meta.progressToken()).isEqualTo(NODES.numberNode(42));
    }

    @Test
    void client_info_is_not_required() {
      RequestMeta meta =
          RequestMeta.parse(params(VERSION + ",\"io.modelcontextprotocol/clientCapabilities\":{}"));

      assertThat(meta.clientCapabilities()).isEqualTo(NODES.objectNode());
    }
  }

  @Nested
  class Failures {

    private void assertInvalid(JsonNode params, String message) {
      assertThatThrownBy(() -> RequestMeta.parse(params))
          .isInstanceOf(JsonRpcException.InvalidParams.class)
          .hasMessage(message)
          .extracting(e -> ((JsonRpcException) e).code())
          .isEqualTo(ErrorCodes.INVALID_PARAMS);
    }

    @Test
    void missing_params_is_missing_meta() {
      assertInvalid(null, "Missing _meta");
    }

    @Test
    void params_without_meta_is_missing_meta() {
      assertInvalid(json.readTree("{\"name\":\"x\"}"), "Missing _meta");
    }

    @Test
    void a_meta_that_is_not_an_object_is_missing_meta() {
      assertInvalid(json.readTree("{\"_meta\":7}"), "Missing _meta");
    }

    @Test
    void missing_version_is_missing_protocol_version() {
      assertInvalid(params(CAPABILITIES), "Missing protocol version");
    }

    @Test
    void a_non_string_version_is_missing_protocol_version() {
      assertInvalid(
          params("\"io.modelcontextprotocol/protocolVersion\":20260728," + CAPABILITIES),
          "Missing protocol version");
    }

    @Test
    void a_blank_version_is_missing_protocol_version() {
      assertInvalid(
          params("\"io.modelcontextprotocol/protocolVersion\":\"  \"," + CAPABILITIES),
          "Missing protocol version");
    }

    @Test
    void missing_capabilities_is_missing_client_capabilities() {
      assertInvalid(params(VERSION), "Missing client capabilities");
    }

    @Test
    void capabilities_that_are_not_an_object_are_missing_client_capabilities() {
      assertInvalid(
          params(VERSION + ",\"io.modelcontextprotocol/clientCapabilities\":[]"),
          "Missing client capabilities");
    }

    @Test
    void a_fractional_token_is_rejected() {
      assertInvalid(
          params(VERSION + "," + CAPABILITIES + ",\"progressToken\":1.5"),
          "progressToken must be a string or an integer");
    }

    @Test
    void an_explicit_null_token_is_rejected() {
      assertInvalid(
          params(VERSION + "," + CAPABILITIES + ",\"progressToken\":null"),
          "progressToken must be a string or an integer");
    }

    @Test
    void an_object_token_is_rejected() {
      assertInvalid(
          params(VERSION + "," + CAPABILITIES + ",\"progressToken\":{}"),
          "progressToken must be a string or an integer");
    }
  }

  @Nested
  class Protocol_version_reader {

    @Test
    void reads_the_version_from_params() {
      assertThat(RequestMeta.protocolVersionOf(params(VERSION))).isEqualTo("2026-07-28");
    }

    @Test
    void absent_params_meta_or_version_reads_as_null() {
      assertThat(RequestMeta.protocolVersionOf(null)).isNull();
      assertThat(RequestMeta.protocolVersionOf(json.readTree("{}"))).isNull();
      assertThat(RequestMeta.protocolVersionOf(params(CAPABILITIES))).isNull();
    }

    @Test
    void a_non_string_version_reads_as_null() {
      assertThat(
              RequestMeta.protocolVersionOf(
                  params("\"io.modelcontextprotocol/protocolVersion\":1")))
          .isNull();
    }
  }

  @Nested
  class Notifications {

    @Test
    void a_notification_meta_carries_the_version_only() {
      RequestMeta meta = RequestMeta.notification("2026-07-28");

      assertThat(meta.protocolVersion()).isEqualTo("2026-07-28");
      assertThat(meta.clientCapabilities()).isNull();
      assertThat(meta.progressToken()).isNull();
    }
  }
}
