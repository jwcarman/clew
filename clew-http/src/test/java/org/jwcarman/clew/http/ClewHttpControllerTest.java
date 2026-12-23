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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxy;
import ch.qos.logback.core.AppenderBase;
import ch.qos.logback.core.read.ListAppender;
import com.networknt.schema.InputFormat;
import io.micrometer.context.ContextRegistry;
import io.micrometer.context.ThreadLocalAccessor;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewClaims;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResult;
import org.jwcarman.clew.engine.observe.ClewObservations;
import org.jwcarman.clew.model.SpecSchema;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockAsyncContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewHttpControllerTest {

  private static final String CAPABILITIES = "\"io.modelcontextprotocol/clientCapabilities\":{}";
  private static final String META = meta(ProtocolVersion.CURRENT);

  private final ClewEngine engine = TestEngines.create();
  private final JsonRpcCodec codec = new JsonRpcCodec(TestEngines.JSON);
  private final Logger controllerLogger =
      (Logger) LoggerFactory.getLogger(ClewHttpController.class);
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
  private Level originalLevel;
  private boolean originalAdditive;

  private static final int MAX_BYTES = TestEngines.SETTINGS.maxRequestBytes();
  private static final ClewHttpSettings DEFAULTS = TestEngines.SETTINGS;

  /** A result value that cannot be written: its one property fails to read. */
  public static class Unserializable {
    public String getValue() {
      throw new IllegalStateException("cannot read the value");
    }
  }

  /** A controller of the application's own, beside clew's. */
  @RestController
  static class PlainController {

    @GetMapping("/plain")
    String plain() {
      throw new IllegalStateException("not clew's");
    }
  }

  /** Set on the servlet thread; a request thread must not inherit it. */
  private static final InheritableThreadLocal<String> INHERITED = new InheritableThreadLocal<>();

  private static ClewHttpSettings withOrigins(String... origins) {
    return new ClewHttpSettings(List.of(origins), MAX_BYTES, Duration.ofMinutes(5));
  }

  private static ClewHttpController controller(ClewEngine engine, ClewHttpSettings settings) {
    return new ClewHttpController(
        engine,
        new JsonRpcCodec(TestEngines.JSON),
        settings,
        ClewIdentityResolver.fromUserPrincipal());
  }

  @BeforeEach
  void capture_controller_logs() {
    originalLevel = controllerLogger.getLevel();
    originalAdditive = controllerLogger.isAdditive();
    controllerLogger.setAdditive(false);
    logs.start();
    controllerLogger.addAppender(logs);
  }

  @AfterEach
  void restore_controller_logging() {
    controllerLogger.detachAppender(logs);
    controllerLogger.setLevel(originalLevel);
    controllerLogger.setAdditive(originalAdditive);
    logs.stop();
  }

  private MockMvc mvc(ClewHttpSettings settings) {
    return MockMvcBuilders.standaloneSetup(controller(engine, settings)).build();
  }

  private MockMvc mvc() {
    return mvc(DEFAULTS);
  }

  private static String meta(String version) {
    return "\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"%s\",%s}"
        .formatted(version, CAPABILITIES);
  }

  private static String requestBody(String method, String params) {
    return "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"%s\",\"params\":{%s}}"
        .formatted(method, params);
  }

  private static MockHttpServletRequestBuilder mcp(String method, String body) {
    return mcp(ProtocolVersion.CURRENT, method, body);
  }

  private static MockHttpServletRequestBuilder mcp(String version, String method, String body) {
    return post("/mcp")
        .contentType(MediaType.APPLICATION_JSON)
        .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
        .header("MCP-Protocol-Version", version)
        .header("Mcp-Method", method)
        .content(body);
  }

  private static MockHttpServletRequestBuilder greet() {
    return mcp(
            "tools/call",
            requestBody(
                "tools/call", "\"name\":\"greet\",\"arguments\":{\"name\":\"Ada\"}," + META))
        .header("Mcp-Name", "greet");
  }

  private static MockHttpServletRequestBuilder tool(String name) {
    return mcp("tools/call", requestBody("tools/call", "\"name\":\"%s\",%s".formatted(name, META)))
        .header("Mcp-Name", name);
  }

  private static MockHttpServletRequestBuilder call(String method) {
    return mcp(method, requestBody(method, META));
  }

  private MockHttpServletResponse exchange(MockMvc mvc, MockHttpServletRequestBuilder request)
      throws Exception {
    MvcResult result = mvc.perform(request).andReturn();
    // A request hands over a ResponseEntity first, then streams through its emitter: two cycles.
    while (result.getRequest().isAsyncStarted()) {
      result.getAsyncResult(TimeUnit.SECONDS.toMillis(5));
      result = mvc.perform(asyncDispatch(result)).andReturn();
    }
    return result.getResponse();
  }

  private MockHttpServletResponse exchange(MockHttpServletRequestBuilder request) throws Exception {
    return exchange(mvc(), request);
  }

  private static JsonNode body(MockHttpServletResponse response) throws Exception {
    return TestEngines.JSON.readTree(response.getContentAsString());
  }

  /** Asserts that {@code node} is valid against the spec schema's {@code $defs/<definition>}. */
  private static void assertValid(String definition, JsonNode node) {
    assertThat(SpecSchema.definition(definition).validate(node.toString(), InputFormat.JSON))
        .as(definition)
        .isEmpty();
  }

  @Nested
  class Responses {

    @Test
    void json_response_when_no_notifications() throws Exception {
      MockHttpServletResponse response = exchange(greet());

      assertThat(response.getStatus()).isEqualTo(200);
      assertThat(response.getContentType()).startsWith("application/json");
      assertThat(body(response).path("id").asInt()).isEqualTo(1);
      assertThat(body(response).path("result").toString()).contains("Hello, Ada");
    }

    @Test
    void sse_response_when_handler_notifies_first() throws Exception {
      MockHttpServletResponse response = exchange(call("test/notify"));

      assertThat(response.getStatus()).isEqualTo(200);
      assertThat(response.getContentType()).startsWith("text/event-stream");
      assertThat(response.getHeader("X-Accel-Buffering")).isEqualTo("no");
      List<String> events = List.of(response.getContentAsString().split("\n\n"));
      assertThat(events).hasSize(2).allMatch(e -> e.startsWith("event: message\ndata: {"));
      assertThat(events.get(0)).contains("notifications/progress");
      assertThat(events.get(1)).contains("\"result\"").contains("\"id\":1");
    }

    @Test
    void tool_progress_with_token_streams_events_before_the_result() throws Exception {
      String meta =
          "\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"%s\",%s,\"progressToken\":\"p1\"}"
              .formatted(ProtocolVersion.CURRENT, CAPABILITIES);
      MockHttpServletResponse response =
          exchange(
              mcp("tools/call", requestBody("tools/call", "\"name\":\"progress\"," + meta))
                  .header("Mcp-Name", "progress"));

      assertThat(response.getStatus()).isEqualTo(200);
      assertThat(response.getContentType()).startsWith("text/event-stream");
      List<String> events = List.of(response.getContentAsString().split("\n\n"));
      assertThat(events).hasSize(3).allMatch(e -> e.startsWith("event: message\ndata: {"));
      List<JsonNode> messages =
          events.stream()
              .map(e -> TestEngines.JSON.readTree(e.substring("event: message\ndata: ".length())))
              .toList();
      assertValid("ProgressNotification", messages.get(0));
      assertValid("ProgressNotification", messages.get(1));
      assertThat(messages.get(0).path("params"))
          .hasToString(
              "{\"progressToken\":\"p1\",\"progress\":1.0,\"total\":2.0,\"message\":\"half\"}");
      assertThat(messages.get(1).path("params"))
          .hasToString("{\"progressToken\":\"p1\",\"progress\":2.0,\"total\":2.0}");
      assertThat(messages.get(2).path("id").asInt()).isEqualTo(1);
      assertThat(messages.get(2).path("result").toString()).contains("progressed");
    }

    @Test
    void tool_progress_without_token_answers_plain_json() throws Exception {
      MockHttpServletResponse response = exchange(tool("progress"));

      assertThat(response.getStatus()).isEqualTo(200);
      assertThat(response.getContentType()).startsWith("application/json");
      assertThat(body(response).path("id").asInt()).isEqualTo(1);
      assertThat(body(response).path("result").toString()).contains("progressed");
    }

    @Test
    void a_notification_is_accepted_with_202() throws Exception {
      String body = "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}";

      controllerLogger.setLevel(Level.DEBUG);

      MockHttpServletResponse response = exchange(mcp("notifications/initialized", body));

      assertThat(response.getStatus()).isEqualTo(202);
      assertThat(response.getContentAsString()).isEmpty();
      assertThat(logs.list)
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.DEBUG);
            assertThat(event.getFormattedMessage())
                .isEqualTo("Ignoring notification notifications/initialized");
            assertThat(event.getThreadName()).isEqualTo(Thread.currentThread().getName());
          });
    }

    @Test
    void a_tool_that_throws_is_still_http_200() throws Exception {
      MockHttpServletResponse response =
          exchange(
              mcp("tools/call", requestBody("tools/call", "\"name\":\"boom\"," + META))
                  .header("Mcp-Name", "boom"));

      assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    void invalid_params_is_http_400_with_the_error_body() throws Exception {
      MockHttpServletResponse response = exchange(call("test/fail"));

      assertThat(response.getStatus()).isEqualTo(400);
      assertThat(body(response).path("error").path("code").asInt())
          .isEqualTo(ErrorCodes.INVALID_PARAMS);
    }

    @Test
    void unknown_method_is_404() throws Exception {
      MockHttpServletResponse response = exchange(call("no/such"));

      assertThat(response.getStatus()).isEqualTo(404);
      assertThat(body(response).path("error").path("code").asInt())
          .isEqualTo(ErrorCodes.METHOD_NOT_FOUND);
    }

    @Test
    void unsupported_protocol_version_is_400() throws Exception {
      String params = meta("1999-01-01");

      MockHttpServletResponse response =
          exchange(mcp("1999-01-01", "tools/list", requestBody("tools/list", params)));

      assertThat(response.getStatus()).isEqualTo(400);
      assertThat(body(response).path("error").path("code").asInt())
          .isEqualTo(ErrorCodes.UNSUPPORTED_PROTOCOL_VERSION);
    }

    @Test
    void session_id_header_is_ignored() throws Exception {
      MockHttpServletResponse response =
          exchange(greet().header("Mcp-Session-Id", "abc").header("Last-Event-ID", "7"));

      assertThat(response.getStatus()).isEqualTo(200);
      assertThat(response.getHeader("Mcp-Session-Id")).isNull();
    }
  }

  @Nested
  class Wire_body {

    private static final String EVENT_PREFIX = "event: message\ndata: ";

    /** Returns the codec's bytes for the result the response in {@code json} carries. */
    private byte[] resultAsCodecWritesIt(String json) {
      JsonNode tree = TestEngines.JSON.readTree(json);
      JsonRpcResult result = new JsonRpcResult(tree.get("id"), tree.get("result"));
      return codec.write(result).toString().getBytes(StandardCharsets.UTF_8);
    }

    /** Returns the codec's bytes for the notification in {@code json}. */
    private byte[] notificationAsCodecWritesIt(String json) {
      JsonRpcNotification notification =
          (JsonRpcNotification) codec.parse(codec.readTree(json.getBytes(StandardCharsets.UTF_8)));
      return codec.write(notification).toString().getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void wire_body_is_byte_identical_to_the_codec_output() throws Exception {
      byte[] json =
          exchange(
                  mcp(
                          "tools/call",
                          requestBody(
                              "tools/call",
                              "\"name\":\"greet\",\"arguments\":{\"name\":\"Zoë ✓\"}," + META))
                      .header("Mcp-Name", "greet"))
              .getContentAsByteArray();
      String sse = exchange(call("test/notify")).getContentAsString(StandardCharsets.UTF_8);

      // Non-ASCII text pins UTF-8 on the String converter path: a wrong charset would garble it.
      assertThat(new String(json, StandardCharsets.UTF_8)).contains("Hello, Zoë ✓");
      assertThat(json).isEqualTo(resultAsCodecWritesIt(new String(json, StandardCharsets.UTF_8)));
      assertThat(sse).contains("half – ½").endsWith("\n\n");
      List<String> events = List.of(sse.split("\n\n"));
      assertThat(events).hasSize(2).allMatch(event -> event.startsWith(EVENT_PREFIX));
      String notification = events.get(0).substring(EVENT_PREFIX.length());
      String result = events.get(1).substring(EVENT_PREFIX.length());
      assertThat(notification.getBytes(StandardCharsets.UTF_8))
          .isEqualTo(notificationAsCodecWritesIt(notification));
      assertThat(result.getBytes(StandardCharsets.UTF_8)).isEqualTo(resultAsCodecWritesIt(result));
    }
  }

  @Nested
  class ServerInfo {

    private static final String KEY = "io.modelcontextprotocol/serverInfo";
    private static final String EVENT_PREFIX = "event: message\ndata: ";

    private final JsonNode info = TestEngines.JSON.createObjectNode().put("name", "demo");

    private MockMvc stamping() {
      return MockMvcBuilders.standaloneSetup(controller(TestEngines.create(info), DEFAULTS))
          .build();
    }

    @Test
    void a_json_response_carries_server_info() throws Exception {
      MockHttpServletResponse response = exchange(stamping(), greet());

      assertThat(response.getContentType()).startsWith("application/json");
      assertThat(body(response).path("result").path("_meta").path(KEY)).isEqualTo(info);
    }

    private JsonNode stampedBy(MockHttpServletRequestBuilder request) throws Exception {
      return body(exchange(stamping(), request)).path("error").path("data").path("_meta").path(KEY);
    }

    @Test
    void a_parse_error_carries_server_info() throws Exception {
      assertThat(stampedBy(mcp("tools/list", "{not json"))).isEqualTo(info);
    }

    @Test
    void a_header_validation_error_carries_server_info() throws Exception {
      assertThat(stampedBy(mcp("tools/call", requestBody("tools/list", META)))).isEqualTo(info);
    }

    @Test
    void a_meta_validation_error_carries_server_info() throws Exception {
      assertThat(stampedBy(mcp("tools/list", requestBody("tools/list", "")))).isEqualTo(info);
    }

    @Test
    void an_exception_escaping_the_engine_carries_server_info() throws Exception {
      assertThat(stampedBy(call("test/error"))).isEqualTo(info);
    }

    @Test
    void errors_the_http_layer_writes_carry_nothing_when_the_engine_has_no_server_info()
        throws Exception {
      assertThat(body(exchange(mcp("tools/list", "{not json"))).path("error").has("data"))
          .isFalse();
    }

    @Test
    void a_rejection_with_only_a_status_has_no_body() throws Exception {
      MockHttpServletResponse response =
          exchange(
              stamping(), mcp("tools/list", requestBody("tools/list", META)).accept("text/plain"));

      assertThat(response.getStatus()).isEqualTo(406);
      assertThat(response.getContentAsString()).isEmpty();
    }

    @Test
    void an_internal_error_for_a_request_left_unanswered_carries_server_info() throws Exception {
      assertThat(stampedBy(tool("stray_interrupt"))).isEqualTo(info);
    }

    @Test
    void an_exception_after_the_stream_switched_to_sse_is_answered_by_the_last_event()
        throws Exception {
      MockHttpServletResponse response = exchange(stamping(), call("test/notify-then-error"));

      List<String> events = List.of(response.getContentAsString().split("\n\n"));
      assertThat(events).hasSize(2);
      assertThat(events.getFirst()).startsWith(EVENT_PREFIX).contains("notifications/progress");
      JsonNode last = TestEngines.JSON.readTree(events.get(1).substring(EVENT_PREFIX.length()));
      assertThat(last.path("id").asInt()).isEqualTo(1);
      assertThat(last.path("error").path("code").asInt()).isEqualTo(ErrorCodes.INTERNAL_ERROR);
      assertThat(last.path("error").path("data").path("_meta").path(KEY)).isEqualTo(info);
      assertThat(logs.list)
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.ERROR);
            assertThat(event.getFormattedMessage()).isEqualTo("Request 1 failed");
          });
    }

    @Test
    void server_info_rides_on_sse_final_responses_only() throws Exception {
      MockHttpServletResponse response = exchange(stamping(), call("test/notify"));

      assertThat(response.getContentType()).startsWith("text/event-stream");
      List<String> events = List.of(response.getContentAsString().split("\n\n"));
      assertThat(events).hasSize(2);
      JsonNode notification =
          TestEngines.JSON.readTree(events.get(0).substring(EVENT_PREFIX.length()));
      JsonNode result = TestEngines.JSON.readTree(events.get(1).substring(EVENT_PREFIX.length()));
      assertThat(notification.toString()).doesNotContain(KEY);
      assertThat(result.path("result").path("_meta").path(KEY)).isEqualTo(info);
    }
  }

  @Nested
  class Rejections {

    @Test
    void malformed_json_is_400_parse_error_without_an_id() throws Exception {
      MockHttpServletResponse response = exchange(mcp("tools/list", "{not json"));

      assertThat(response.getStatus()).isEqualTo(400);
      assertThat(response.getContentType()).startsWith("application/json");
      assertThat(body(response).path("error").path("code").asInt())
          .isEqualTo(ErrorCodes.PARSE_ERROR);
      assertThat(body(response).has("id")).isFalse();
    }

    @Test
    void an_empty_body_is_400_parse_error() throws Exception {
      MockHttpServletResponse response = exchange(mcp("tools/list", ""));

      assertThat(response.getStatus()).isEqualTo(400);
      assertThat(body(response).path("error").path("code").asInt())
          .isEqualTo(ErrorCodes.PARSE_ERROR);
    }

    @Test
    void array_body_is_400_invalid_request() throws Exception {
      MockHttpServletResponse response = exchange(mcp("tools/list", "[]"));

      assertThat(response.getStatus()).isEqualTo(400);
      assertThat(body(response).path("error").path("code").asInt())
          .isEqualTo(ErrorCodes.INVALID_REQUEST);
    }

    @Test
    void header_mismatch_is_400_with_32020() throws Exception {
      MockHttpServletResponse response =
          exchange(mcp("tools/call", requestBody("tools/list", META)));

      assertThat(response.getStatus()).isEqualTo(400);
      assertThat(body(response).path("error").path("code").asInt())
          .isEqualTo(ErrorCodes.HEADER_MISMATCH);
    }

    @Test
    void elicit_without_capability_is_http_400_with_32021_and_required_capabilities()
        throws Exception {
      MockHttpServletResponse response = exchange(tool("ask"));

      assertThat(response.getStatus()).isEqualTo(400);
      JsonNode error = body(response).path("error");
      assertThat(error.path("code").asInt())
          .isEqualTo(ErrorCodes.MISSING_REQUIRED_CLIENT_CAPABILITY);
      assertThat(error.path("data")).hasToString("{\"requiredCapabilities\":{\"elicitation\":{}}}");
    }

    @Test
    void missing_meta_is_400_invalid_params() throws Exception {
      MockHttpServletResponse response = exchange(mcp("tools/list", requestBody("tools/list", "")));

      assertThat(response.getStatus()).isEqualTo(400);
      JsonNode body = body(response);
      assertThat(body.path("error").path("code").asInt()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(body.path("error").path("message").asString()).isEqualTo("Missing _meta");
      assertThat(body.path("id").asInt()).isEqualTo(1);
      assertValid("JSONRPCErrorResponse", body);
    }

    @Test
    void missing_client_capabilities_is_400_invalid_params() throws Exception {
      String params =
          "\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"%s\"}"
              .formatted(ProtocolVersion.CURRENT);

      MockHttpServletResponse response =
          exchange(mcp("tools/list", requestBody("tools/list", params)));

      assertThat(response.getStatus()).isEqualTo(400);
      JsonNode body = body(response);
      assertThat(body.path("error").path("code").asInt()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(body.path("error").path("message").asString())
          .isEqualTo("Missing client capabilities");
      assertThat(body.path("id").asInt()).isEqualTo(1);
      assertValid("JSONRPCErrorResponse", body);
    }

    @Test
    void missing_protocol_version_in_meta_is_400() throws Exception {
      String params = "\"_meta\":{" + CAPABILITIES + "}";

      MockHttpServletResponse response =
          exchange(mcp("tools/list", requestBody("tools/list", params)));

      assertThat(response.getStatus()).isEqualTo(400);
      JsonNode body = body(response);
      assertThat(body.path("error").path("code").asInt()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(body.path("error").path("message").asString())
          .isEqualTo("Missing protocol version");
      assertThat(body.path("id").asInt()).isEqualTo(1);
      assertValid("JSONRPCErrorResponse", body);
    }

    @Test
    void a_notification_with_an_invalid_protocol_version_header_is_refused() throws Exception {
      String notification = "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/cancelled\"}";

      MockHttpServletResponse response =
          exchange(mcp("1999-01-01", "notifications/cancelled", notification));

      assertThat(response.getStatus()).isEqualTo(400);
      JsonNode body = body(response);
      assertThat(body.has("id")).isFalse();
      assertThat(body.path("error").path("data").path("requested").asString())
          .isEqualTo("1999-01-01");
      assertValid("JSONRPCErrorResponse", body);
      assertValid("UnsupportedProtocolVersionError", body);
    }

    @Test
    void non_json_content_type_is_415() throws Exception {
      MockHttpServletResponse response =
          exchange(call("tools/list").contentType(MediaType.TEXT_PLAIN));

      assertThat(response.getStatus()).isEqualTo(415);
      assertThat(response.getContentAsString()).isEmpty();
    }

    @Test
    void missing_content_type_is_415() throws Exception {
      MockHttpServletResponse response =
          exchange(
              post("/mcp")
                  .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                  .header("MCP-Protocol-Version", ProtocolVersion.CURRENT)
                  .header("Mcp-Method", "tools/list")
                  .content(requestBody("tools/list", META)));

      assertThat(response.getStatus()).isEqualTo(415);
    }

    @Test
    void an_unparseable_content_type_is_415() throws Exception {
      MockHttpServletResponse response =
          exchange(call("tools/list").header(HttpHeaders.CONTENT_TYPE, "not a media type"));

      assertThat(response.getStatus()).isEqualTo(415);
    }

    @Test
    void json_content_type_with_charset_is_accepted() throws Exception {
      MockHttpServletResponse response =
          exchange(call("tools/list").contentType("application/json;charset=UTF-8"));

      assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    void json_content_type_is_matched_case_insensitively() throws Exception {
      MockHttpServletResponse response =
          exchange(call("tools/list").header(HttpHeaders.CONTENT_TYPE, "Application/JSON"));

      assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    void a_json_suffixed_content_type_is_415() throws Exception {
      MockHttpServletResponse response =
          exchange(call("tools/list").contentType("application/merge-patch+json"));

      assertThat(response.getStatus()).isEqualTo(415);
    }

    @Test
    void content_type_is_checked_after_origin() throws Exception {
      MockHttpServletResponse response =
          exchange(
              call("tools/list")
                  .contentType(MediaType.TEXT_PLAIN)
                  .header(HttpHeaders.ORIGIN, "https://evil.example"));

      assertThat(response.getStatus()).isEqualTo(403);
    }

    @Test
    void content_type_is_checked_before_the_body_size() throws Exception {
      MockMvc small = mvc(new ClewHttpSettings(List.of(), 8, Duration.ofMinutes(1)));

      MockHttpServletResponse response =
          exchange(small, call("tools/list").contentType(MediaType.TEXT_PLAIN));

      assertThat(response.getStatus()).isEqualTo(415);
    }

    @Test
    void missing_accept_is_406() throws Exception {
      MockHttpServletResponse response =
          exchange(post("/mcp").contentType(MediaType.APPLICATION_JSON).content("{}"));

      assertThat(response.getStatus()).isEqualTo(406);
    }

    @Test
    void accept_is_checked_before_content_type() throws Exception {
      MockHttpServletResponse response =
          exchange(post("/mcp").contentType(MediaType.TEXT_PLAIN).content("{}"));

      assertThat(response.getStatus()).isEqualTo(406);
    }

    @Test
    void an_unsupported_version_header_without_meta_is_400_unsupported_version() throws Exception {
      MockHttpServletResponse response =
          exchange(mcp("1999-01-01", "tools/list", requestBody("tools/list", "")));

      assertThat(response.getStatus()).isEqualTo(400);
      JsonNode body = body(response);
      assertThat(body.path("id").asInt()).isEqualTo(1);
      assertThat(body.path("error").path("data").path("requested").asString())
          .isEqualTo("1999-01-01");
      assertValid("JSONRPCErrorResponse", body);
      assertValid("UnsupportedProtocolVersionError", body);
    }

    @Test
    void an_unparseable_accept_is_406() throws Exception {
      MockHttpServletResponse response =
          exchange(greet().header(HttpHeaders.ACCEPT, "not a media type"));

      assertThat(response.getStatus()).isEqualTo(406);
    }

    @Test
    void accept_without_event_stream_is_406() throws Exception {
      MockHttpServletResponse response = exchange(greet().accept(MediaType.APPLICATION_JSON));

      assertThat(response.getStatus()).isEqualTo(406);
    }

    @Test
    void wildcard_accept_is_accepted() throws Exception {
      MockHttpServletResponse response = exchange(greet().accept(MediaType.ALL));

      assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    void get_is_405_with_allow_post() throws Exception {
      MockHttpServletResponse response = exchange(get("/mcp"));

      assertThat(response.getStatus()).isEqualTo(405);
      assertThat(response.getHeader("Allow")).isEqualTo("POST");
    }

    @Test
    void delete_is_405_with_allow_post() throws Exception {
      MockHttpServletResponse response = exchange(delete("/mcp"));

      assertThat(response.getStatus()).isEqualTo(405);
      assertThat(response.getHeader("Allow")).isEqualTo("POST");
    }
  }

  @Nested
  class Param_headers {

    private MockHttpServletRequestBuilder route(String region) {
      return mcp(
              "tools/call",
              requestBody(
                  "tools/call",
                  "\"name\":\"route\",\"arguments\":{\"region\":\"%s\"},%s"
                      .formatted(region, META)))
          .header("Mcp-Name", "route");
    }

    @Test
    void param_headers_reach_the_engine_by_lower_cased_suffix() throws Exception {
      MockHttpServletResponse response =
          exchange(
              call("test/param-headers")
                  .header("Mcp-Param-Region", "us-west1")
                  .header("mcp-param-tenant", "=?base64?YWNtZQ==?="));

      assertThat(response.getStatus()).isEqualTo(200);
      JsonNode result = body(response).path("result");
      assertThat(result.path("region").asString()).isEqualTo("us-west1");
      assertThat(result.path("tenant").asString()).isEqualTo("=?base64?YWNtZQ==?=");
    }

    @Test
    void a_matching_param_header_calls_the_tool() throws Exception {
      MockHttpServletResponse response =
          exchange(route("us-west1").header("Mcp-Param-Region", "us-west1"));

      assertThat(response.getStatus()).isEqualTo(200);
      assertThat(body(response).at("/result/content/0/text").asString())
          .isEqualTo("routed to us-west1");
    }

    @Test
    void a_mismatched_param_header_is_400_with_32020() throws Exception {
      MockHttpServletResponse response =
          exchange(route("us-west1").header("Mcp-Param-Region", "eu-west1"));

      assertThat(response.getStatus()).isEqualTo(400);
      JsonNode body = body(response);
      assertThat(body.path("error").path("code").asInt()).isEqualTo(ErrorCodes.HEADER_MISMATCH);
      assertThat(body.path("id").asInt()).isEqualTo(1);
      assertValid("JSONRPCErrorResponse", body);
    }

    @Test
    void a_missing_param_header_is_400_with_32020() throws Exception {
      MockHttpServletResponse response = exchange(route("us-west1"));

      assertThat(response.getStatus()).isEqualTo(400);
      assertThat(body(response).path("error").path("code").asInt())
          .isEqualTo(ErrorCodes.HEADER_MISMATCH);
    }

    @Test
    void repeated_param_header_is_400() throws Exception {
      MockHttpServletResponse response =
          exchange(call("test/param-headers").header("Mcp-Param-Region", "us-west1", "us-west1"));

      assertThat(response.getStatus()).isEqualTo(400);
      JsonNode body = body(response);
      assertThat(body.path("error").path("code").asInt()).isEqualTo(ErrorCodes.HEADER_MISMATCH);
      assertThat(body.path("id").asInt()).isEqualTo(1);
    }
  }

  @Nested
  class Error_envelopes_match_the_spec_schema {

    @Test
    void a_parse_error_omits_the_unknown_id() throws Exception {
      JsonNode body = body(exchange(mcp("tools/list", "{not json")));

      assertThat(body.has("id")).isFalse();
      assertValid("JSONRPCErrorResponse", body);
      assertValid("ParseError", body.path("error"));
    }

    @Test
    void an_invalid_request_omits_the_unknown_id() throws Exception {
      JsonNode body = body(exchange(mcp("tools/list", "[]")));

      assertThat(body.has("id")).isFalse();
      assertValid("JSONRPCErrorResponse", body);
      assertValid("InvalidRequestError", body.path("error"));
    }

    @Test
    void a_header_mismatch_echoes_the_request_id() throws Exception {
      JsonNode body = body(exchange(mcp("tools/call", requestBody("tools/list", META))));

      assertThat(body.path("id").asInt()).isEqualTo(1);
      assertValid("JSONRPCErrorResponse", body);
      assertValid("HeaderMismatchError", body);
    }

    @Test
    void a_header_mismatch_on_a_notification_has_no_id() throws Exception {
      String notification = "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}";

      JsonNode body = body(exchange(mcp("notifications/other", notification)));

      assertThat(body.has("id")).isFalse();
      assertValid("HeaderMismatchError", body);
    }

    @Test
    void an_unsupported_version_echoes_the_request_id() throws Exception {
      String params = meta("1999-01-01");

      JsonNode body =
          body(exchange(mcp("1999-01-01", "tools/list", requestBody("tools/list", params))));

      assertThat(body.path("id").asInt()).isEqualTo(1);
      assertValid("JSONRPCErrorResponse", body);
      assertValid("UnsupportedProtocolVersionError", body);
    }

    @Test
    void a_method_not_found_echoes_the_request_id() throws Exception {
      JsonNode body = body(exchange(call("no/such")));

      assertThat(body.path("id").asInt()).isEqualTo(1);
      assertValid("JSONRPCErrorResponse", body);
      assertValid("MethodNotFoundError", body.path("error"));
    }
  }

  @Nested
  class Context_propagation {

    private static final String KEY = "clew.test.caller";

    @BeforeEach
    void register_the_caller_accessor() {
      ContextRegistry.getInstance().registerThreadLocalAccessor(KEY, TestEngines.CALLER);
    }

    @AfterEach
    void remove_the_caller_accessor() {
      ContextRegistry.getInstance().removeThreadLocalAccessor(KEY);
      TestEngines.CALLER.remove();
    }

    @Test
    void a_registered_thread_local_reaches_the_tool_on_a_named_request_thread() throws Exception {
      TestEngines.CALLER.set("ada");

      MockHttpServletResponse response = exchange(tool("who_am_i"));

      String text = body(response).path("result").path("content").path(0).path("text").asString();
      assertThat(text).startsWith("ada on clew-request-");
    }

    /** In an executable jar the system class loader cannot see the application's classes. */
    @Test
    void a_request_thread_has_the_servlet_threads_context_class_loader() throws Exception {
      ClewEngine named =
          TestEngines.create(methods ->
              methods.register(
                  "test/loader",
                  (params, ctx, sink) ->
                      TestEngines.JSON
                          .createObjectNode()
                          .put(
                              "loader", Thread.currentThread().getContextClassLoader().getName())));
      Thread servletThread = Thread.currentThread();
      ClassLoader original = servletThread.getContextClassLoader();
      servletThread.setContextClassLoader(new ClassLoader("application", original) {});
      try {
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller(named, DEFAULTS)).build();

        MockHttpServletResponse response = exchange(mvc, call("test/loader"));

        assertThat(body(response).path("result").path("loader").asString())
            .isEqualTo("application");
      } finally {
        servletThread.setContextClassLoader(original);
      }
    }

    @Test
    void a_request_thread_does_not_inherit_inheritable_thread_locals() throws Exception {
      ClewEngine inheriting =
          TestEngines.create(methods ->
              methods.register(
                  "test/inherited",
                  (params, ctx, sink) ->
                      TestEngines.JSON.createObjectNode().put("inherited", INHERITED.get())));
      INHERITED.set("from the servlet thread");
      try {
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller(inheriting, DEFAULTS)).build();

        MockHttpServletResponse response = exchange(mvc, call("test/inherited"));

        assertThat(body(response).path("result").path("inherited").isNull()).isTrue();
      } finally {
        INHERITED.remove();
      }
    }

    @Test
    void a_context_that_fails_to_restore_gets_one_internal_error_with_no_timeout()
        throws Exception {
      String failingKey = "clew.test.failing";
      ContextRegistry.getInstance()
          .registerThreadLocalAccessor(
              new ThreadLocalAccessor<String>() {
                @Override
                public Object key() {
                  return failingKey;
                }

                @Override
                public String getValue() {
                  return "captured";
                }

                @Override
                public void setValue(String value) {
                  throw new IllegalStateException("cannot restore the context");
                }

                @Override
                public void setValue() {
                  // Nothing to clear.
                }
              });
      try {
        ClewHttpSettings noTimeout = new ClewHttpSettings(List.of(), MAX_BYTES, Duration.ZERO);

        MockHttpServletResponse response = exchange(mvc(noTimeout), greet());

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(body(response).path("id").asInt()).isEqualTo(1);
        assertThat(body(response).path("error").path("code").asInt())
            .isEqualTo(ErrorCodes.INTERNAL_ERROR);
        assertThat(logs.list)
            .anyMatch(event ->
                event.getLevel() == Level.ERROR
                    && event.getFormattedMessage().equals("Request 1 failed"));
      } finally {
        ContextRegistry.getInstance().removeThreadLocalAccessor(failingKey);
      }
    }
  }

  @Nested
  class Principal_in_the_context {

    @Test
    void the_authenticated_principal_reaches_the_engine() throws Exception {
      MockHttpServletResponse response = exchange(call("test/principal").principal(() -> "alice"));

      assertThat(body(response).path("result").path("principal").asString())
          .isEqualTo("[null,\"alice\"]");
    }

    @Test
    void an_anonymous_request_has_no_principal() throws Exception {
      MockHttpServletResponse response = exchange(call("test/principal"));

      assertThat(body(response).path("result").path("principal").isNull()).isTrue();
    }
  }

  @Nested
  class Identity_in_the_handler_context {

    private final ClewIdentity resolved =
        new ClewIdentity(
            "https://kc/realms/a", "u1", ClewClaims.of(Map.of("email", "u1@example.com")));

    private String whoIs(MockMvc mvc, MockHttpServletRequestBuilder request) throws Exception {
      MockHttpServletResponse response = exchange(mvc, request);
      return body(response).path("result").path("content").path(0).path("text").asString();
    }

    @Test
    void a_tool_sees_the_identity_the_resolver_returned() throws Exception {
      MockMvc mvc =
          MockMvcBuilders.standaloneSetup(
                  new ClewHttpController(engine, codec, DEFAULTS, request -> resolved))
              .build();

      assertThat(whoIs(mvc, tool("who_is"))).isEqualTo(resolved + " u1@example.com");
    }

    @Test
    void the_engine_keys_on_the_resolved_identity() throws Exception {
      MockMvc mvc =
          MockMvcBuilders.standaloneSetup(
                  new ClewHttpController(engine, codec, DEFAULTS, request -> resolved))
              .build();

      MockHttpServletResponse response = exchange(mvc, call("test/principal"));

      assertThat(body(response).path("result").path("principal").asString())
          .isEqualTo("[\"https://kc/realms/a\",\"u1\"]");
    }

    private String expirySeenBy(ClewIdentityResolver identities) throws Exception {
      MockMvc mvc =
          MockMvcBuilders.standaloneSetup(
                  new ClewHttpController(engine, codec, DEFAULTS, identities))
              .build();
      MockHttpServletResponse response = exchange(mvc, call("test/credential-expiry"));
      return body(response).path("result").path("expiry").asString();
    }

    @Test
    void the_engine_learns_when_the_credential_expires() throws Exception {
      Instant expiry = Instant.parse("2026-01-01T00:05:00Z");
      ClewIdentityResolver expiring =
          new ClewIdentityResolver() {
            @Override
            public ClewIdentity resolve(HttpServletRequest request) {
              return resolved;
            }

            @Override
            public Optional<Instant> credentialExpiry(HttpServletRequest request) {
              return Optional.of(expiry);
            }
          };

      assertThat(expirySeenBy(expiring)).isEqualTo(expiry.toString());
      assertThat(expirySeenBy(request -> resolved)).isEqualTo("null");
    }

    @Test
    void by_default_a_tool_sees_the_servlet_principal_as_its_subject() throws Exception {
      String text = whoIs(mvc(), tool("who_is").principal(() -> "alice"));

      assertThat(text).isEqualTo(new ClewIdentity(null, "alice", ClewClaims.NONE) + " no email");
    }

    private void listTools(ClewIdentityResolver resolver) throws IOException {
      MockHttpServletRequest request = new MockHttpServletRequest("POST", "/mcp");
      HttpHeaders headers = new HttpHeaders();
      headers.set("Accept", "application/json, text/event-stream");
      headers.setContentType(MediaType.APPLICATION_JSON);
      headers.set("MCP-Protocol-Version", ProtocolVersion.CURRENT);
      headers.set("Mcp-Method", "tools/list");
      request.setContent(requestBody("tools/list", META).getBytes(StandardCharsets.UTF_8));
      MockHttpServletResponse response = new MockHttpServletResponse();
      new ClewHttpController(engine, codec, DEFAULTS, resolver).post(headers, request, response);
    }

    @Test
    void a_resolver_that_returns_null_fails_the_request_rather_than_run_it_anonymously() {
      ClewIdentityResolver resolver = _ -> null;

      assertThatThrownBy(() -> listTools(resolver))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage("The ClewIdentityResolver returned null");
    }

    @Test
    void a_resolver_that_returns_null_for_the_expiry_fails_the_request_by_name() {
      ClewIdentityResolver resolver =
          new ClewIdentityResolver() {
            @Override
            public ClewIdentity resolve(HttpServletRequest resolved) {
              return ClewIdentity.ANONYMOUS;
            }

            @Override
            public Optional<Instant> credentialExpiry(HttpServletRequest resolved) {
              return null;
            }
          };

      assertThatThrownBy(() -> listTools(resolver))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage("The ClewIdentityResolver returned null for the credential's expiry");
    }

    @Test
    void by_default_an_anonymous_request_gives_the_anonymous_identity() throws Exception {
      assertThat(whoIs(mvc(), tool("who_is"))).isEqualTo(ClewIdentity.ANONYMOUS + " no email");
    }
  }

  @Nested
  class Request_limits {

    private MockMvc small() {
      return mvc(new ClewHttpSettings(List.of(), 64, Duration.ofMinutes(1)));
    }

    @Test
    void a_declared_content_length_over_the_limit_is_413() throws Exception {
      MockHttpServletResponse response = exchange(small(), call("tools/list"));

      assertThat(response.getStatus()).isEqualTo(413);
    }

    @Test
    void an_undeclared_length_over_the_limit_is_413() throws Exception {
      MockHttpServletRequest request =
          new MockHttpServletRequest("POST", "/mcp") {
            @Override
            public int getContentLength() {
              return -1;
            }

            @Override
            public long getContentLengthLong() {
              return -1;
            }
          };
      HttpHeaders headers = new HttpHeaders();
      headers.set("Accept", "application/json, text/event-stream");
      headers.setContentType(MediaType.APPLICATION_JSON);
      request.setContent(requestBody("tools/list", META).getBytes(StandardCharsets.UTF_8));
      MockHttpServletResponse response = new MockHttpServletResponse();
      ClewHttpController controller =
          controller(engine, new ClewHttpSettings(List.of(), 64, Duration.ofMinutes(1)));

      controller.post(headers, request, response);

      assertThat(response.getStatus()).isEqualTo(413);
    }

    @Test
    void a_body_exactly_at_the_limit_is_read() throws Exception {
      String exact = "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/x\"}";
      MockMvc mvc = mvc(new ClewHttpSettings(List.of(), exact.length(), Duration.ofMinutes(1)));

      MockHttpServletResponse response = exchange(mvc, mcp("notifications/x", exact));

      assertThat(response.getStatus()).isEqualTo(202);
    }
  }

  @Nested
  class Failures {

    @Test
    void an_exception_escaping_the_engine_gets_one_internal_error_with_its_id() throws Exception {
      MockHttpServletResponse response = exchange(call("test/error"));

      assertThat(response.getStatus()).isEqualTo(200);
      assertThat(body(response).path("id").asInt()).isEqualTo(1);
      assertThat(body(response).path("error").path("code").asInt())
          .isEqualTo(ErrorCodes.INTERNAL_ERROR);
      assertThat(logs.list)
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.ERROR);
            assertThat(event.getFormattedMessage()).isEqualTo("Request 1 failed");
            assertThat(event.getThrowableProxy().getMessage()).isEqualTo("a handler that broke");
          });
    }

    @Test
    void an_exception_from_another_controller_is_not_answered_by_clew() {
      MockMvc mvc =
          MockMvcBuilders.standaloneSetup(controller(engine, DEFAULTS), new PlainController())
              .build();
      MockHttpServletRequestBuilder plain = get("/plain");

      assertThatThrownBy(() -> mvc.perform(plain))
          .hasRootCauseInstanceOf(IllegalStateException.class)
          .hasRootCauseMessage("not clew's");
      assertThat(logs.list).isEmpty();
    }
  }

  @Nested
  class Errors_that_end_the_request_thread {

    /** Waits for the request's thread to end, after which it cannot log again. */
    private void assertLoggedOnce() throws InterruptedException {
      // Awaitility would rethrow the Error, which reaches the JVM's default handler.
      ILoggingEvent first =
          await().dontCatchUncaughtExceptions().until(this::firstEvent, Objects::nonNull);
      ThrowableProxy proxy = (ThrowableProxy) first.getThrowableProxy();
      TestEngines.Broken error = (TestEngines.Broken) proxy.getThrowable();
      assertThat(error.thread.join(Duration.ofSeconds(5))).isTrue();
      assertThat(logs.list)
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.ERROR);
            assertThat(event.getFormattedMessage()).isEqualTo("Request 1 failed");
            assertThat(event.getThrowableProxy().getClassName())
                .isEqualTo(TestEngines.Broken.class.getName());
          });
    }

    /** Reads under the appender's lock, which {@code doAppend} holds while it adds. */
    private ILoggingEvent firstEvent() {
      synchronized (logs) {
        return logs.list.isEmpty() ? null : logs.list.getFirst();
      }
    }

    private void assertInternalError(JsonNode answer) {
      assertThat(answer.path("id").asInt()).isEqualTo(1);
      assertThat(answer.path("error"))
          .hasToString("{\"code\":-32603,\"message\":\"Internal error\"}");
    }

    @Test
    void before_any_output_the_client_gets_one_internal_error_and_the_next_request_works()
        throws Exception {
      MockMvc mvc = mvc();

      MockHttpServletResponse response = exchange(mvc, tool("broken"));

      assertThat(response.getStatus()).isEqualTo(200);
      assertThat(response.getContentType()).startsWith("application/json");
      assertInternalError(body(response));
      assertLoggedOnce();
      assertThat(body(exchange(mvc, greet())).path("result").toString()).contains("Hello, Ada");
    }

    @Test
    void on_an_event_stream_the_internal_error_is_its_last_event() throws Exception {
      String params =
          "\"name\":\"progress_then_broken\","
              + META.replace("\"_meta\":{", "\"_meta\":{\"progressToken\":7,");
      MockHttpServletResponse response =
          exchange(
              mcp("tools/call", requestBody("tools/call", params))
                  .header("Mcp-Name", "progress_then_broken"));

      List<String> events = List.of(response.getContentAsString().split("\n\n"));
      assertThat(events).hasSize(2);
      assertThat(events.get(0)).contains("notifications/progress");
      assertInternalError(
          TestEngines.JSON.readTree(events.get(1).substring("event: message\ndata: ".length())));
      assertLoggedOnce();
    }

    @Test
    void after_the_response_nothing_more_is_sent() throws Exception {
      ObservationRegistry registry = ObservationRegistry.create();
      registry
          .observationConfig()
          .observationHandler(
              new ObservationHandler<>() {
                @Override
                public void onStop(Observation.Context context) {
                  throw new TestEngines.Broken();
                }

                @Override
                public boolean supportsContext(Observation.Context context) {
                  return true;
                }
              });
      ClewEngine observed = TestEngines.create(new ClewObservations(registry));

      MockHttpServletResponse response =
          exchange(
              MockMvcBuilders.standaloneSetup(controller(observed, DEFAULTS)).build(), greet());

      assertThat(body(response).path("result").toString()).contains("Hello, Ada");
      assertLoggedOnce();
    }

    @Test
    void a_request_that_timed_out_is_not_answered_again() throws Exception {
      CountDownLatch started = new CountDownLatch(1);
      ClewEngine blocking =
          TestEngines.create(methods ->
              methods.register(
                  "test/block",
                  (params, ctx, sink) -> {
                    started.countDown();
                    try {
                      new CountDownLatch(1).await();
                    } catch (InterruptedException _) {
                      throw new TestEngines.Broken();
                    }
                    return null;
                  }));
      MockMvc mvc = MockMvcBuilders.standaloneSetup(controller(blocking, DEFAULTS)).build();
      MvcResult result = mvc.perform(call("test/block")).andReturn();
      assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

      MockAsyncContext exchange = (MockAsyncContext) result.getRequest().getAsyncContext();
      for (AsyncListener listener : exchange.getListeners()) {
        listener.onTimeout(new AsyncEvent(exchange));
      }
      assertLoggedOnce();

      // Spring's own answer to a request that timed out.
      MockHttpServletResponse response =
          mvc.perform(asyncDispatch(result)).andReturn().getResponse();
      assertThat(response.getStatus()).isEqualTo(503);
      assertThat(response.getContentAsString()).isEmpty();
    }

    @Test
    void the_error_still_reaches_the_jvms_default_handler() throws Exception {
      BlockingQueue<Throwable> uncaught = new LinkedBlockingQueue<>();
      Thread.UncaughtExceptionHandler original = Thread.getDefaultUncaughtExceptionHandler();
      Thread.setDefaultUncaughtExceptionHandler((_, thrown) -> uncaught.add(thrown));
      try {
        exchange(tool("broken"));

        assertThat(uncaught.poll(5, TimeUnit.SECONDS)).isInstanceOf(TestEngines.Broken.class);
      } finally {
        Thread.setDefaultUncaughtExceptionHandler(original);
      }
    }

    @Test
    void the_error_reaches_the_jvms_default_handler_even_if_logging_fails() throws Exception {
      AppenderBase<ILoggingEvent> failing =
          new AppenderBase<>() {
            @Override
            protected void append(ILoggingEvent event) {
              throw new AssertionError("no memory to log with");
            }
          };
      failing.start();
      controllerLogger.addAppender(failing);
      try {
        the_error_still_reaches_the_jvms_default_handler();
      } finally {
        controllerLogger.detachAppender(failing);
      }
    }
  }

  @Nested
  class Request_timeout {

    @Test
    void a_zero_timeout_means_no_timeout_and_the_call_completes() throws Exception {
      ClewHttpSettings noTimeout = new ClewHttpSettings(List.of(), MAX_BYTES, Duration.ZERO);

      MockHttpServletResponse response = exchange(mvc(noTimeout), greet());

      assertThat(response.getStatus()).isEqualTo(200);
      assertThat(body(response).path("result").toString()).contains("Hello, Ada");
    }

    @Test
    void a_result_that_fails_to_serialize_gets_an_internal_error_with_no_timeout()
        throws Exception {
      ClewEngine unserializable =
          TestEngines.create(methods ->
              methods.register(
                  "test/unserializable",
                  (params, ctx, sink) ->
                      TestEngines.JSON.createObjectNode().putPOJO("value", new Unserializable())));
      ClewHttpSettings noTimeout = new ClewHttpSettings(List.of(), MAX_BYTES, Duration.ZERO);

      MockHttpServletResponse response =
          exchange(
              MockMvcBuilders.standaloneSetup(controller(unserializable, noTimeout)).build(),
              call("test/unserializable"));

      assertThat(body(response).path("id").asInt()).isEqualTo(1);
      assertThat(body(response).path("error").path("code").asInt())
          .isEqualTo(ErrorCodes.INTERNAL_ERROR);
    }

    @Test
    void a_request_whose_observation_fails_to_start_gets_an_internal_error_with_no_timeout()
        throws Exception {
      ObservationRegistry registry = ObservationRegistry.create();
      registry
          .observationConfig()
          .observationHandler(
              new ObservationHandler<>() {
                @Override
                public void onStart(Observation.Context context) {
                  throw new IllegalStateException("the tracer is down");
                }

                @Override
                public boolean supportsContext(Observation.Context context) {
                  return true;
                }
              });
      ClewEngine observed = TestEngines.create(new ClewObservations(registry));
      ClewHttpSettings noTimeout = new ClewHttpSettings(List.of(), MAX_BYTES, Duration.ZERO);

      MockHttpServletResponse response =
          exchange(
              MockMvcBuilders.standaloneSetup(controller(observed, noTimeout)).build(), greet());

      assertThat(response.getStatus()).isEqualTo(200);
      assertThat(body(response).path("id").asInt()).isEqualTo(1);
      assertThat(body(response).path("error").path("code").asInt())
          .isEqualTo(ErrorCodes.INTERNAL_ERROR);
    }
  }

  @Nested
  class Origin_policy {

    @Test
    void bad_origin_is_403_before_the_body_is_parsed() throws Exception {
      MockHttpServletResponse response =
          exchange(mcp("tools/list", "{not json").header("Origin", "https://evil.example"));

      assertThat(response.getStatus()).isEqualTo(403);
    }

    @Test
    void an_absent_origin_is_allowed() throws Exception {
      assertThat(exchange(greet()).getStatus()).isEqualTo(200);
    }

    @Test
    void with_no_allow_list_loopback_origins_are_allowed_on_any_port() throws Exception {
      for (String origin :
          List.of(
              "http://localhost",
              "http://localhost:9999",
              "http://127.0.0.1:3000",
              "https://[::1]:8443")) {
        MockHttpServletResponse response = exchange(greet().header("Origin", origin));

        assertThat(response.getStatus()).as(origin).isEqualTo(200);
      }
    }

    @Test
    void a_rebound_host_is_rejected_even_when_origin_and_host_agree() throws Exception {
      MockHttpServletResponse response =
          exchange(greet().header("Host", "evil.example").header("Origin", "http://evil.example"));

      assertThat(response.getStatus()).isEqualTo(403);
    }

    @Test
    void an_unparseable_origin_is_rejected() throws Exception {
      MockHttpServletResponse response = exchange(greet().header("Origin", "null"));

      assertThat(response.getStatus()).isEqualTo(403);
    }

    @Test
    void an_origin_that_is_not_a_uri_is_rejected() throws Exception {
      MockHttpServletResponse response = exchange(greet().header("Origin", "http://bad host"));

      assertThat(response.getStatus()).isEqualTo(403);
    }

    @Test
    void with_an_allow_list_a_listed_origin_is_allowed() throws Exception {
      MockMvc mvc = mvc(withOrigins("https://app.example"));

      MockHttpServletResponse response =
          exchange(mvc, greet().header("Origin", "https://app.example"));

      assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    void with_an_allow_list_the_requests_own_origin_is_not_special() throws Exception {
      MockMvc mvc = mvc(withOrigins("https://app.example"));

      MockHttpServletResponse response =
          exchange(mvc, greet().header("Origin", "http://localhost"));

      assertThat(response.getStatus()).isEqualTo(403);
    }
  }
}
