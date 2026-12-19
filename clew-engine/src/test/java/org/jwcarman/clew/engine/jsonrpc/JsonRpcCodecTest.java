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
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.nio.charset.StandardCharsets;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException.InvalidRequest;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException.ParseError;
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

    static Stream<Arguments> invalid_messages() {
      return Stream.of(
          arguments(
              named(
                  "array_body_as_invalid_request",
                  "[{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}]")),
          arguments(named("scalar_body_as_invalid_request", "42")),
          arguments(named("missing_jsonrpc_version", "{\"id\":1,\"method\":\"ping\"}")),
          arguments(
              named("wrong_jsonrpc_version", "{\"jsonrpc\":\"1.0\",\"id\":1,\"method\":\"ping\"}")),
          arguments(named("non_string_method", "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":5}")),
          arguments(named("missing_method", "{\"jsonrpc\":\"2.0\",\"id\":1}")),
          arguments(named("null_id", "{\"jsonrpc\":\"2.0\",\"id\":null,\"method\":\"ping\"}")),
          arguments(named("object_id", "{\"jsonrpc\":\"2.0\",\"id\":{},\"method\":\"ping\"}")),
          arguments(
              named("response_shaped_message", "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}")),
          arguments(
              named(
                  "null_params",
                  "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"p\",\"params\":null}")),
          arguments(
              named(
                  "array_params",
                  "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"p\",\"params\":[1]}")),
          arguments(
              named(
                  "scalar_params",
                  "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"p\",\"params\":5}")));
    }

    @ParameterizedTest
    @MethodSource("invalid_messages")
    void rejects_an_invalid_message(String text) {
      var body = json(text);

      assertThatThrownBy(() -> codec.parse(body)).isExactlyInstanceOf(InvalidRequest.class);
    }
  }

  @Nested
  class The_wire_mapper {

    @Test
    void each_call_gives_a_new_default_mapper() {
      JsonMapper first = JsonRpcCodec.wireMapper();

      assertThat(first).isNotSameAs(JsonRpcCodec.wireMapper());
      assertThat(first.writeValueAsString(first.readTree("{\"b\":1.50,\"a\":2}")))
          .isEqualTo("{\"b\":1.5,\"a\":2}");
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
    void writes_an_absent_result_as_json_null() {
      var response = new JsonRpcResult(json("5"), null);

      var out = codec.write(response);

      assertThat(out).isEqualTo(json("{\"jsonrpc\":\"2.0\",\"id\":5,\"result\":null}"));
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
    void omits_the_error_id_when_unknown() {
      var response = new JsonRpcError(null, -32700, "Parse error", null);

      var out = codec.write(response);

      assertThat(out.has("id")).isFalse();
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

    static Stream<Arguments> unparseable_bodies() {
      return Stream.of(
          arguments(named("trailing_garbage", "{} garbage")),
          arguments(named("two_root_values", "{}{}")),
          arguments(named("duplicate_top_level_keys", "{\"a\":1,\"a\":2}")),
          arguments(named("duplicate_nested_keys", "{\"o\":{\"b\":1,\"b\":2}}")));
    }

    @ParameterizedTest
    @MethodSource("unparseable_bodies")
    void throws_parse_error_for_an_unparseable_body(String text) {
      var bytes = text.getBytes(StandardCharsets.UTF_8);

      assertThatThrownBy(() -> codec.readTree(bytes)).isExactlyInstanceOf(ParseError.class);
    }
  }
}
