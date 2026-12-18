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
package org.jwcarman.clew.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcMessage;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcRequest;
import org.jwcarman.clew.model.ProtocolVersion;
import org.springframework.http.HttpHeaders;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class HeaderValidatorTest {

  private final HeaderValidator validator = new HeaderValidator();
  private final JsonMapper json = JsonMapper.builder().build();

  private JsonRpcRequest request(String method, String params) {
    return new JsonRpcRequest(json.getNodeFactory().numberNode(1), method, json.readTree(params));
  }

  private JsonRpcRequest toolsCall(String metaVersion) {
    String meta =
        metaVersion == null
            ? ""
            : ",\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"" + metaVersion + "\"}";
    return request("tools/call", "{\"name\":\"greet\"" + meta + "}");
  }

  private HttpHeaders headers(String version, String method, String name) {
    HttpHeaders headers = new HttpHeaders();
    if (version != null) {
      headers.set("MCP-Protocol-Version", version);
    }
    if (method != null) {
      headers.set("Mcp-Method", method);
    }
    if (name != null) {
      headers.set("Mcp-Name", name);
    }
    return headers;
  }

  private void assertHeaderMismatch(HttpHeaders headers, JsonRpcMessage message) {
    assertThatThrownBy(() -> validator.validate(headers, message))
        .isInstanceOfSatisfying(
            JsonRpcException.ProtocolError.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCodes.HEADER_MISMATCH));
  }

  @Nested
  class Protocol_version {

    @Test
    void missing_header_is_header_mismatch() {
      assertHeaderMismatch(
          headers(null, "tools/call", "greet"), toolsCall(ProtocolVersion.CURRENT));
    }

    @Test
    void differing_from_body_meta_is_header_mismatch() {
      assertHeaderMismatch(
          headers("2025-11-25", "tools/call", "greet"), toolsCall(ProtocolVersion.CURRENT));
    }

    @Test
    void header_alone_is_enough_when_the_body_has_no_meta() {
      assertThatCode(() ->
              validator.validate(
                  headers(ProtocolVersion.CURRENT, "tools/call", "greet"), toolsCall(null)))
          .doesNotThrowAnyException();
    }
  }

  @Nested
  class Method_header {

    @Test
    void missing_is_header_mismatch() {
      assertHeaderMismatch(
          headers(ProtocolVersion.CURRENT, null, "greet"), toolsCall(ProtocolVersion.CURRENT));
    }

    @Test
    void must_match_body() {
      assertHeaderMismatch(
          headers(ProtocolVersion.CURRENT, "tools/list", "greet"),
          toolsCall(ProtocolVersion.CURRENT));
    }

    @Test
    void is_checked_on_notifications_too() {
      JsonNode params = json.readTree("{}");
      assertHeaderMismatch(
          headers(ProtocolVersion.CURRENT, "tools/call", null),
          new JsonRpcNotification("notifications/initialized", params));
    }
  }

  @Nested
  class Name_header {

    @Test
    void is_required_on_tools_call() {
      assertHeaderMismatch(
          headers(ProtocolVersion.CURRENT, "tools/call", null), toolsCall(ProtocolVersion.CURRENT));
    }

    @Test
    void must_match_the_tool_name() {
      assertHeaderMismatch(
          headers(ProtocolVersion.CURRENT, "tools/call", "other"),
          toolsCall(ProtocolVersion.CURRENT));
    }

    @Test
    void name_header_required_on_prompts_get() {
      assertHeaderMismatch(
          headers(ProtocolVersion.CURRENT, "prompts/get", null),
          request("prompts/get", "{\"name\":\"greeting\"}"));
    }

    @Test
    void must_match_the_prompt_name() {
      assertHeaderMismatch(
          headers(ProtocolVersion.CURRENT, "prompts/get", "other"),
          request("prompts/get", "{\"name\":\"greeting\"}"));
    }

    @Test
    void a_matching_prompt_name_passes() {
      assertThatCode(() ->
              validator.validate(
                  headers(ProtocolVersion.CURRENT, "prompts/get", "greeting"),
                  request("prompts/get", "{\"name\":\"greeting\"}")))
          .doesNotThrowAnyException();
    }

    @Test
    void name_header_required_on_resources_read() {
      assertHeaderMismatch(
          headers(ProtocolVersion.CURRENT, "resources/read", null),
          request("resources/read", "{\"uri\":\"test://doc\"}"));
    }

    @Test
    void must_match_the_resource_uri() {
      assertHeaderMismatch(
          headers(ProtocolVersion.CURRENT, "resources/read", "test://other"),
          request("resources/read", "{\"uri\":\"test://doc\"}"));
    }

    @Test
    void a_resource_name_instead_of_its_uri_is_header_mismatch() {
      assertHeaderMismatch(
          headers(ProtocolVersion.CURRENT, "resources/read", "doc"),
          request("resources/read", "{\"uri\":\"test://doc\",\"name\":\"doc\"}"));
    }

    @Test
    void a_matching_resource_uri_passes() {
      assertThatCode(() ->
              validator.validate(
                  headers(ProtocolVersion.CURRENT, "resources/read", "test://doc"),
                  request("resources/read", "{\"uri\":\"test://doc\"}")))
          .doesNotThrowAnyException();
    }

    @Test
    void is_ignored_on_other_methods() {
      assertThatCode(() ->
              validator.validate(
                  headers(ProtocolVersion.CURRENT, "tools/list", "anything"),
                  request("tools/list", "{}")))
          .doesNotThrowAnyException();
    }
  }

  @Test
  void valid_headers_pass() {
    assertThatCode(() ->
            validator.validate(
                headers(ProtocolVersion.CURRENT, "tools/call", "greet"),
                toolsCall(ProtocolVersion.CURRENT)))
        .doesNotThrowAnyException();
  }
}
