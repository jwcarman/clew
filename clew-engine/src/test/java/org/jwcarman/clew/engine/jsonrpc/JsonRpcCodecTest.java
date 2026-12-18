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
package org.jwcarman.clew.engine.jsonrpc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.jsonrpc.ClewException.InvalidRequest;
import org.jwcarman.clew.engine.jsonrpc.ClewException.ParseError;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class JsonRpcCodecTest {

  private final ObjectMapper mapper = JsonMapper.builder().build();
  private final JsonRpcCodec codec = new JsonRpcCodec(mapper);

  private JsonNode json(String text) {
    return mapper.readTree(text);
  }

  @Nested
  class When_parsing {

    @Test
    void parses_request_with_numeric_and_string_ids() {
      var numeric = codec.parse(json("{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"ping\"}"));
      var string = codec.parse(json("{\"jsonrpc\":\"2.0\",\"id\":\"abc\",\"method\":\"ping\"}"));

      assertThat(numeric).isInstanceOf(JsonRpcRequest.class);
      assertThat(((JsonRpcRequest) numeric).id().asInt()).isEqualTo(7);
      assertThat(((JsonRpcRequest) string).id().asString()).isEqualTo("abc");
      assertThat(((JsonRpcRequest) string).method()).isEqualTo("ping");
    }

    @Test
    void keeps_params_unbound() {
      var message =
          codec.parse(
              json("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"m\",\"params\":{\"a\":[1,2]}}"));

      assertThat(((JsonRpcRequest) message).params()).isEqualTo(json("{\"a\":[1,2]}"));
    }

    @Test
    void parses_notification_without_id() {
      var message = codec.parse(json("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/x\"}"));

      assertThat(message).isInstanceOf(JsonRpcNotification.class);
      assertThat(((JsonRpcNotification) message).method()).isEqualTo("notifications/x");
    }

    @Test
    void tolerates_unknown_extra_members() {
      var message =
          codec.parse(json("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\",\"extra\":true}"));

      assertThat(message).isInstanceOf(JsonRpcRequest.class);
    }

    @Test
    void rejects_array_body_as_invalid_request() {
      var body = json("[{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}]");

      assertThatThrownBy(() -> codec.parse(body)).isExactlyInstanceOf(InvalidRequest.class);
    }

    @Test
    void rejects_scalar_body_as_invalid_request() {
      var body = json("42");

      assertThatThrownBy(() -> codec.parse(body)).isExactlyInstanceOf(InvalidRequest.class);
    }

    @Test
    void rejects_missing_jsonrpc_version() {
      var body = json("{\"id\":1,\"method\":\"ping\"}");

      assertThatThrownBy(() -> codec.parse(body)).isExactlyInstanceOf(InvalidRequest.class);
    }

    @Test
    void rejects_wrong_jsonrpc_version() {
      var body = json("{\"jsonrpc\":\"1.0\",\"id\":1,\"method\":\"ping\"}");

      assertThatThrownBy(() -> codec.parse(body)).isExactlyInstanceOf(InvalidRequest.class);
    }

    @Test
    void rejects_non_string_method() {
      var body = json("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":5}");

      assertThatThrownBy(() -> codec.parse(body)).isExactlyInstanceOf(InvalidRequest.class);
    }

    @Test
    void rejects_missing_method() {
      var body = json("{\"jsonrpc\":\"2.0\",\"id\":1}");

      assertThatThrownBy(() -> codec.parse(body)).isExactlyInstanceOf(InvalidRequest.class);
    }

    @Test
    void rejects_null_id() {
      var body = json("{\"jsonrpc\":\"2.0\",\"id\":null,\"method\":\"ping\"}");

      assertThatThrownBy(() -> codec.parse(body)).isExactlyInstanceOf(InvalidRequest.class);
    }

    @Test
    void rejects_object_id() {
      var body = json("{\"jsonrpc\":\"2.0\",\"id\":{},\"method\":\"ping\"}");

      assertThatThrownBy(() -> codec.parse(body)).isExactlyInstanceOf(InvalidRequest.class);
    }

    @Test
    void rejects_response_shaped_message() {
      var body = json("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}");

      assertThatThrownBy(() -> codec.parse(body)).isExactlyInstanceOf(InvalidRequest.class);
    }

    @Test
    void parses_body_with_method_and_result_as_request() {
      var message =
          codec.parse(json("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\",\"result\":{}}"));

      assertThat(message).isInstanceOf(JsonRpcRequest.class);
    }

    @Test
    void accepts_zero_empty_string_and_fractional_ids() {
      var zero = codec.parse(json("{\"jsonrpc\":\"2.0\",\"id\":0,\"method\":\"p\"}"));
      var empty = codec.parse(json("{\"jsonrpc\":\"2.0\",\"id\":\"\",\"method\":\"p\"}"));
      var fraction = codec.parse(json("{\"jsonrpc\":\"2.0\",\"id\":1.5,\"method\":\"p\"}"));

      assertThat(zero).isInstanceOf(JsonRpcRequest.class);
      assertThat(empty).isInstanceOf(JsonRpcRequest.class);
      assertThat(fraction).isInstanceOf(JsonRpcRequest.class);
    }

    @Test
    void leaves_absent_params_as_java_null() {
      var message = codec.parse(json("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"p\"}"));

      assertThat(((JsonRpcRequest) message).params()).isNull();
    }

    @Test
    void rejects_null_params() {
      var body = json("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"p\",\"params\":null}");

      assertThatThrownBy(() -> codec.parse(body)).isExactlyInstanceOf(InvalidRequest.class);
    }

    @Test
    void rejects_array_params() {
      var body = json("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"p\",\"params\":[1]}");

      assertThatThrownBy(() -> codec.parse(body)).isExactlyInstanceOf(InvalidRequest.class);
    }

    @Test
    void rejects_scalar_params() {
      var body = json("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"p\",\"params\":5}");

      assertThatThrownBy(() -> codec.parse(body)).isExactlyInstanceOf(InvalidRequest.class);
    }
  }

  @Nested
  class When_writing {

    @Test
    void echoes_zero_empty_string_and_fractional_ids_unchanged() {
      var zero = codec.write(new JsonRpcResult(json("0"), json("{}")));
      var empty = codec.write(new JsonRpcResult(json("\"\""), json("{}")));
      var fraction = codec.write(new JsonRpcResult(json("1.5"), json("{}")));

      assertThat(zero.get("id")).isEqualTo(json("0"));
      assertThat(empty.get("id")).isEqualTo(json("\"\""));
      assertThat(fraction.get("id")).isEqualTo(json("1.5"));
    }

    @Test
    void writes_result_with_jsonrpc_20() {
      var response = new JsonRpcResult(json("5"), json("{\"ok\":true}"));

      var out = codec.write(response);

      assertThat(out).isEqualTo(json("{\"jsonrpc\":\"2.0\",\"id\":5,\"result\":{\"ok\":true}}"));
    }

    @Test
    void echoes_string_id_unchanged() {
      var response = new JsonRpcResult(json("\"abc\""), json("{}"));

      var out = codec.write(response);

      assertThat(out.get("id").asString()).isEqualTo("abc");
      assertThat(out.get("id").isString()).isTrue();
    }

    @Test
    void echoes_numeric_id_unchanged() {
      var response = new JsonRpcResult(json("12"), json("{}"));

      var out = codec.write(response);

      assertThat(out.get("id").isNumber()).isTrue();
      assertThat(out.get("id").asInt()).isEqualTo(12);
    }

    @Test
    void writes_error_with_null_id_when_unknown() {
      var response = new JsonRpcError(null, -32700, "Parse error", null);

      var out = codec.write(response);

      assertThat(out.toString()).contains("\"id\":null");
      assertThat(out.get("error").get("code").asInt()).isEqualTo(-32700);
      assertThat(out.get("error").get("message").asString()).isEqualTo("Parse error");
    }

    @Test
    void omits_error_data_when_null() {
      var response = new JsonRpcError(json("1"), -32601, "Method not found", null);

      var out = codec.write(response);

      assertThat(out.get("error").has("data")).isFalse();
    }

    @Test
    void includes_error_data_when_present() {
      var response = new JsonRpcError(json("1"), -32602, "Invalid params", json("{\"x\":1}"));

      var out = codec.write(response);

      assertThat(out.get("error").get("data")).isEqualTo(json("{\"x\":1}"));
    }

    @Test
    void writes_notification_without_id() {
      var notification = new JsonRpcNotification("notifications/progress", json("{\"p\":1}"));

      var out = codec.write(notification);

      assertThat(out)
          .isEqualTo(
              json(
                  "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\",\"params\":{\"p\":1}}"));
    }

    @Test
    void omits_notification_params_when_null() {
      var notification = new JsonRpcNotification("notifications/x", null);

      var out = codec.write(notification);

      assertThat(out.has("params")).isFalse();
    }
  }

  @Nested
  class When_reading_raw_bytes {

    @Test
    void reads_valid_json() {
      var node = codec.readTree("{\"a\":1}".getBytes(StandardCharsets.UTF_8));

      assertThat(node.get("a").asInt()).isEqualTo(1);
    }

    @Test
    void throws_parse_error_for_malformed_json() {
      var bytes = "{not json".getBytes(StandardCharsets.UTF_8);

      assertThatThrownBy(() -> codec.readTree(bytes))
          .isExactlyInstanceOf(ParseError.class)
          .hasMessage("Parse error");
    }

    @Test
    void throws_parse_error_for_empty_body() {
      var bytes = new byte[0];

      assertThatThrownBy(() -> codec.readTree(bytes)).isExactlyInstanceOf(ParseError.class);
    }

    @Test
    void throws_parse_error_for_truncated_json_without_cause() {
      var bytes = "{\"jsonrpc\":\"2.0\",".getBytes(StandardCharsets.UTF_8);

      assertThatThrownBy(() -> codec.readTree(bytes))
          .isExactlyInstanceOf(ParseError.class)
          .hasMessage("Parse error")
          .hasNoCause();
    }

    @Test
    void throws_parse_error_for_trailing_garbage() {
      var bytes = "{} garbage".getBytes(StandardCharsets.UTF_8);

      assertThatThrownBy(() -> codec.readTree(bytes)).isExactlyInstanceOf(ParseError.class);
    }

    @Test
    void throws_parse_error_for_two_root_values() {
      var bytes = "{}{}".getBytes(StandardCharsets.UTF_8);

      assertThatThrownBy(() -> codec.readTree(bytes)).isExactlyInstanceOf(ParseError.class);
    }

    @Test
    void throws_parse_error_for_duplicate_top_level_keys() {
      var bytes = "{\"a\":1,\"a\":2}".getBytes(StandardCharsets.UTF_8);

      assertThatThrownBy(() -> codec.readTree(bytes)).isExactlyInstanceOf(ParseError.class);
    }

    @Test
    void throws_parse_error_for_duplicate_nested_keys() {
      var bytes = "{\"o\":{\"b\":1,\"b\":2}}".getBytes(StandardCharsets.UTF_8);

      assertThatThrownBy(() -> codec.readTree(bytes)).isExactlyInstanceOf(ParseError.class);
    }
  }
}
