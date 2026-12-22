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

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcMessage;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcRequest;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResult;
import org.jwcarman.clew.model.server.ProtocolVersion;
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

  private void assertRepeated(HttpHeaders headers, String header) {
    JsonRpcRequest call = toolsCall(ProtocolVersion.CURRENT);
    assertThatThrownBy(() -> validator.validate(headers, call))
        .isInstanceOfSatisfying(
            JsonRpcException.ProtocolError.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCodes.HEADER_MISMATCH))
        .hasMessage(header + " header must be sent once");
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

    @Test
    void sent_more_than_once_is_header_mismatch() {
      HttpHeaders headers = headers(ProtocolVersion.CURRENT, "tools/call", "greet");
      headers.add("MCP-Protocol-Version", ProtocolVersion.CURRENT);

      assertRepeated(headers, "MCP-Protocol-Version");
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

    @Test
    void sent_more_than_once_is_header_mismatch() {
      HttpHeaders headers = headers(ProtocolVersion.CURRENT, "tools/call", "greet");
      headers.add("Mcp-Method", "tools/call");

      assertRepeated(headers, "Mcp-Method");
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
    void a_base64_name_is_decoded_before_comparing() {
      assertThatCode(() ->
              validator.validate(
                  headers(ProtocolVersion.CURRENT, "tools/call", "=?base64?Z3JlZXQ=?="),
                  toolsCall(ProtocolVersion.CURRENT)))
          .doesNotThrowAnyException();
    }

    @Test
    void a_non_ascii_uri_travels_as_base64() {
      assertThatCode(() ->
              validator.validate(
                  headers(ProtocolVersion.CURRENT, "resources/read", "=?base64?dGVzdDovL2NhZsOp?="),
                  request("resources/read", "{\"uri\":\"test://caf\u00e9\"}")))
          .doesNotThrowAnyException();
    }

    @Test
    void an_invalid_base64_name_is_header_mismatch() {
      assertHeaderMismatch(
          headers(ProtocolVersion.CURRENT, "tools/call", "=?base64?Z3JlZXQ?="),
          toolsCall(ProtocolVersion.CURRENT));
    }

    @Test
    void a_base64_name_of_another_tool_is_header_mismatch() {
      assertHeaderMismatch(
          headers(ProtocolVersion.CURRENT, "tools/call", "=?base64?b3RoZXI=?="),
          toolsCall(ProtocolVersion.CURRENT));
    }

    @Test
    void is_ignored_on_other_methods() {
      assertThatCode(() ->
              validator.validate(
                  headers(ProtocolVersion.CURRENT, "tools/list", "anything"),
                  request("tools/list", "{}")))
          .doesNotThrowAnyException();
    }

    @Test
    void sent_more_than_once_is_header_mismatch() {
      HttpHeaders headers = headers(ProtocolVersion.CURRENT, "tools/call", "greet");
      headers.add("Mcp-Name", "greet");

      assertRepeated(headers, "Mcp-Name");
    }

    @Test
    void sent_more_than_once_is_header_mismatch_even_where_it_is_ignored() {
      HttpHeaders headers = headers(ProtocolVersion.CURRENT, "tools/list", "anything");
      headers.add("Mcp-Name", "else");
      JsonRpcRequest list = request("tools/list", "{}");

      assertThatThrownBy(() -> validator.validate(headers, list))
          .isInstanceOfSatisfying(
              JsonRpcException.ProtocolError.class,
              e -> assertThat(e.code()).isEqualTo(ErrorCodes.HEADER_MISMATCH))
          .hasMessage("Mcp-Name header must be sent once");
    }
  }

  @Nested
  class Event_methods {

    private final JsonRpcRequest poll =
        request("events/poll", "{\"name\":\"incident_opened\",\"arguments\":{}}");

    @ParameterizedTest
    @ValueSource(
        strings = {"events/poll", "events/stream", "events/subscribe", "events/unsubscribe"})
    void a_method_that_names_an_event_needs_mcp_name_equal_to_params_name(String method) {
      JsonRpcRequest named = request(method, "{\"name\":\"incident_opened\"}");
      assertHeaderMismatch(headers(ProtocolVersion.CURRENT, method, null), named);
      assertHeaderMismatch(headers(ProtocolVersion.CURRENT, method, "order_shipped"), named);
      HttpHeaders matching = headers(ProtocolVersion.CURRENT, method, "incident_opened");
      assertThatCode(() -> validator.validate(matching, named)).doesNotThrowAnyException();
    }

    @Test
    void a_base64_encoded_mcp_name_is_decoded_before_comparing() {
      HttpHeaders same =
          headers(ProtocolVersion.CURRENT, "events/poll", "=?base64?aW5jaWRlbnRfb3BlbmVk?=");
      HttpHeaders other = headers(ProtocolVersion.CURRENT, "events/poll", "=?base64?b3RoZXI=?=");

      assertThatCode(() -> validator.validate(same, poll)).doesNotThrowAnyException();
      assertHeaderMismatch(other, poll);
    }

    @Test
    void events_list_needs_no_mcp_name() {
      HttpHeaders headers = headers(ProtocolVersion.CURRENT, "events/list", null);
      JsonRpcRequest list = request("events/list", "{}");

      assertThatCode(() -> validator.validate(headers, list)).doesNotThrowAnyException();
    }
  }

  @Nested
  class Task_methods {

    private static final String[] METHODS = {"tasks/get", "tasks/update", "tasks/cancel"};

    private JsonRpcRequest task(String method) {
      return request(method, "{\"taskId\":\"task-1\"}");
    }

    @Test
    void task_methods_need_mcp_name_matching_task_id() {
      for (String method : METHODS) {
        assertHeaderMismatch(headers(ProtocolVersion.CURRENT, method, null), task(method));
        assertHeaderMismatch(headers(ProtocolVersion.CURRENT, method, "task-2"), task(method));
        assertThatCode(() ->
                validator.validate(
                    headers(ProtocolVersion.CURRENT, method, "task-1"), task(method)))
            .doesNotThrowAnyException();
      }
    }

    @Test
    void a_task_id_header_is_compared_after_the_same_decoding_as_other_names() {
      for (String method : METHODS) {
        JsonRpcRequest request = request(method, "{\"taskId\":\"task-caf\u00e9\"}");
        assertThatCode(() ->
                validator.validate(
                    headers(ProtocolVersion.CURRENT, method, "=?base64?dGFzay1jYWbDqQ==?="),
                    request))
            .doesNotThrowAnyException();
        assertHeaderMismatch(
            headers(ProtocolVersion.CURRENT, method, "=?base64?b3RoZXI=?="), request);
      }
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

  @Nested
  class Param_headers {

    @Test
    void are_keyed_by_their_lower_cased_suffix_and_kept_encoded() {
      HttpHeaders headers = new HttpHeaders();
      headers.set("Mcp-Param-Region", "us-west1");
      headers.set("mcp-param-greeting", "=?base64?SGk=?=");

      assertThat(validator.paramHeaders(headers))
          .containsExactlyInAnyOrderEntriesOf(
              Map.of("region", "us-west1", "greeting", "=?base64?SGk=?="));
    }

    @Test
    void other_headers_and_a_bare_prefix_are_ignored() {
      HttpHeaders headers = headers(ProtocolVersion.CURRENT, "tools/call", "greet");
      headers.set("Mcp-Param-", "nothing");
      headers.set("X-Mcp-Param-Region", "elsewhere");

      assertThat(validator.paramHeaders(headers)).isEmpty();
    }

    @Test
    void a_repeated_param_header_is_header_mismatch() {
      HttpHeaders headers = new HttpHeaders();
      headers.add("Mcp-Param-Region", "us-west1");
      headers.add("MCP-PARAM-REGION", "eu-west1");

      assertThatThrownBy(() -> validator.paramHeaders(headers))
          .isInstanceOfSatisfying(
              JsonRpcException.ProtocolError.class,
              e -> assertThat(e.code()).isEqualTo(ErrorCodes.HEADER_MISMATCH))
          .hasMessageContaining("Mcp-Param-Region");
    }

    @Test
    void a_repeated_param_header_is_named_without_control_characters() {
      HttpHeaders headers = new HttpHeaders();
      headers.add("Mcp-Param-Re\u0007gion", "us-west1");
      headers.add("Mcp-Param-Re\u0007gion", "eu-west1");

      assertThatThrownBy(() -> validator.paramHeaders(headers))
          .isInstanceOf(JsonRpcException.ProtocolError.class)
          .hasMessage("Mcp-Param-Region header must be sent once");
    }
  }

  @Nested
  class Malformed_inputs {

    @Test
    void a_named_method_without_params_is_header_mismatch() {
      JsonRpcRequest bare =
          new JsonRpcRequest(json.getNodeFactory().numberNode(1), "tools/call", null);

      assertHeaderMismatch(headers(ProtocolVersion.CURRENT, "tools/call", "greet"), bare);
    }

    @Test
    void a_name_in_the_body_that_is_not_text_is_header_mismatch() {
      JsonRpcRequest numeric = request("tools/call", "{\"name\":5}");

      assertHeaderMismatch(headers(ProtocolVersion.CURRENT, "tools/call", "5"), numeric);
    }

    @Test
    void a_name_header_sent_with_no_value_counts_as_absent() {
      HttpHeaders headers = headers(ProtocolVersion.CURRENT, "tools/call", null);
      headers.put("Mcp-Name", List.of());

      assertHeaderMismatch(headers, toolsCall(ProtocolVersion.CURRENT));
    }

    @Test
    void a_response_is_refused() {
      JsonRpcResponse response =
          new JsonRpcResult(json.getNodeFactory().numberNode(1), json.createObjectNode());
      HttpHeaders headers = headers(ProtocolVersion.CURRENT, "tools/call", "greet");

      assertThatThrownBy(() -> validator.validate(headers, response))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("does not accept JSON-RPC responses");
    }
  }
}
