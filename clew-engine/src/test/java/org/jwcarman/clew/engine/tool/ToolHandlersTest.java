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

package org.jwcarman.clew.engine.tool;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.networknt.schema.Error;
import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewParam;
import org.jwcarman.clew.api.ClewTool;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.RecordingSink;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.jsonrpc.ClewException;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcError;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcRequest;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResult;
import org.jwcarman.clew.model.ProtocolVersion;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ToolHandlersTest {

  record Sum(int total) {}

  public static class Tools {
    @ClewTool(name = "greet", title = "Greeter", description = "Says hello")
    public String greet(@ClewParam(description = "Who to greet") String name) {
      return "Hello, " + name;
    }

    @ClewTool
    public Sum add(int a, int b) {
      return new Sum(a + b);
    }

    @ClewTool
    public void nothing() {
      // returns nothing
    }

    @ClewTool
    public String boom() {
      throw new IllegalStateException("kaboom");
    }

    @ClewTool
    public String silent() {
      throw new IllegalStateException();
    }

    @ClewTool
    public String reject() {
      throw new ClewException.InvalidParams("nope");
    }

    @ClewTool
    public String cancelled() {
      throw new RuntimeException("wrapped", new InterruptedException("cancelled"));
    }
  }

  private static final RequestContext CTX = new RequestContext(ProtocolVersion.CURRENT, Map.of());
  private static final SchemaRegistry SCHEMAS =
      SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);

  private final JsonMapper json = JsonMapper.builder().build();
  private final ToolRegistry tools = new ToolRegistry();
  private final MethodRegistry methods = new MethodRegistry();
  private final ClewEngine engine = new ClewEngine(methods);
  private final RecordingSink sink = new RecordingSink();
  private final Logger handlerLogger = (Logger) LoggerFactory.getLogger(ToolHandlers.class);
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
  private Level originalLevel;
  private boolean originalAdditive;

  @BeforeEach
  void register_tools_and_handlers() {
    ToolSchemaGenerator schemas = new ToolSchemaGenerator(json);
    Tools bean = new Tools();
    Arrays.stream(Tools.class.getDeclaredMethods())
        .filter(m -> m.isAnnotationPresent(ClewTool.class))
        .sorted((x, y) -> x.getName().compareTo(y.getName()))
        .map(m -> registered(m, bean, schemas))
        .forEach(tools::register);
    new ToolHandlers(tools, new ToolResultMapper(json), json).registerWith(methods);
    originalLevel = handlerLogger.getLevel();
    originalAdditive = handlerLogger.isAdditive();
    handlerLogger.setLevel(Level.DEBUG);
    handlerLogger.setAdditive(false);
    logs.start();
    handlerLogger.addAppender(logs);
  }

  @AfterEach
  void detach_log_appender() {
    handlerLogger.detachAppender(logs);
    handlerLogger.setLevel(originalLevel);
    handlerLogger.setAdditive(originalAdditive);
    logs.stop();
    Thread.interrupted();
  }

  private RegisteredTool registered(Method m, Tools bean, ToolSchemaGenerator schemas) {
    ToolSignature sig = ToolSignature.of(m, Tools.class);
    return new RegisteredTool(
        sig,
        schemas.inputSchema(sig),
        schemas.outputSchema(sig).orElse(null),
        new ToolInvoker(sig, bean, json));
  }

  private void send(String method, String params) {
    engine.handle(
        new JsonRpcRequest(json.getNodeFactory().numberNode(7), method, json.readTree(params)),
        CTX,
        sink);
  }

  private void call(String params) {
    send("tools/call", params);
  }

  private JsonNode onlyResult() {
    assertThat(sink.responses()).hasSize(1);
    return ((JsonRpcResult) sink.responses().get(0)).result();
  }

  private JsonRpcError onlyError() {
    assertThat(sink.responses()).hasSize(1);
    return (JsonRpcError) sink.responses().get(0);
  }

  private static List<Error> validate(String definition, JsonNode node) {
    Schema schema =
        SCHEMAS.getSchema(SchemaLocation.of("classpath:mcp/schema.json#/$defs/" + definition));
    return schema.validate(node.toString(), InputFormat.JSON);
  }

  @Nested
  class Listing {

    @Test
    void list_returns_all_tools_with_schemas() {
      send("tools/list", "{}");

      JsonNode result = onlyResult();
      assertThat(result.get("resultType").asString()).isEqualTo("complete");
      assertThat(result.get("ttlMs").asInt()).isZero();
      assertThat(result.get("cacheScope").asString()).isEqualTo("private");
      assertThat(result.has("nextCursor")).isFalse();
      JsonNode listed = result.get("tools");
      assertThat(listed).hasSize(7);
      JsonNode greet = find(listed, "greet");
      assertThat(greet.get("title").asString()).isEqualTo("Greeter");
      assertThat(greet.get("description").asString()).isEqualTo("Says hello");
      assertThat(
              greet.get("inputSchema").get("properties").get("name").get("description").asString())
          .isEqualTo("Who to greet");
      assertThat(greet.has("outputSchema")).isFalse();
      assertThat(find(listed, "add").get("outputSchema").get("properties").has("total")).isTrue();
    }

    private JsonNode find(JsonNode listed, String name) {
      for (JsonNode tool : listed) {
        if (tool.get("name").asString().equals(name)) {
          return tool;
        }
      }
      throw new AssertionError("no tool " + name);
    }
  }

  @Nested
  class Call {

    @Test
    void call_binds_arguments_and_maps_result() {
      call("{\"name\":\"greet\",\"arguments\":{\"name\":\"Ada\"}}");

      JsonNode result = onlyResult();
      assertThat(result.get("resultType").asString()).isEqualTo("complete");
      assertThat(result.get("content").get(0).get("type").asString()).isEqualTo("text");
      assertThat(result.get("content").get(0).get("text").asString()).isEqualTo("Hello, Ada");
      assertThat(result.has("isError")).isFalse();
    }

    @Test
    void call_returns_structured_content_for_an_object_result() {
      call("{\"name\":\"add\",\"arguments\":{\"a\":2,\"b\":3}}");

      JsonNode result = onlyResult();
      assertThat(result.get("structuredContent").get("total").asInt()).isEqualTo(5);
      assertThat(json.readTree(result.get("content").get(0).get("text").asString()))
          .isEqualTo(result.get("structuredContent"));
    }

    @Test
    void a_void_tool_returns_empty_content() {
      call("{\"name\":\"nothing\"}");

      assertThat(onlyResult().get("content")).isEmpty();
    }

    @Test
    void absent_arguments_mean_an_empty_object() {
      call("{\"name\":\"nothing\"}");

      assertThat(onlyResult().has("isError")).isFalse();
    }

    @Test
    void null_arguments_are_invalid_params() {
      call("{\"name\":\"nothing\",\"arguments\":null}");

      assertThat(onlyError().code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
    }

    @Test
    void unknown_fields_in_params_are_tolerated() {
      call("{\"name\":\"nothing\",\"extra\":1,\"_meta\":{}}");

      assertThat(onlyResult().get("content")).isEmpty();
    }

    @Test
    void call_unknown_tool_is_invalid_params() {
      call("{\"name\":\"nope\"}");

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(error.message()).contains("nope");
    }

    @Test
    void a_missing_name_is_invalid_params() {
      call("{\"arguments\":{}}");

      assertThat(onlyError().code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
    }

    @Test
    void arguments_that_are_not_an_object_are_invalid_params() {
      call("{\"name\":\"greet\",\"arguments\":[\"Ada\"]}");

      assertThat(onlyError().code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
    }

    @Test
    void tool_runtime_exception_is_error_result_not_json_rpc_error() {
      call("{\"name\":\"boom\"}");

      JsonNode result = onlyResult();
      assertThat(result.get("isError").asBoolean()).isTrue();
      assertThat(result.get("content").get(0).get("text").asString()).isEqualTo("kaboom");
      assertThat(logs.list).anyMatch(e -> e.getLevel() == Level.DEBUG);
    }

    @Test
    void an_exception_without_a_message_reports_its_simple_class_name() {
      call("{\"name\":\"silent\"}");

      assertThat(onlyResult().get("content").get(0).get("text").asString())
          .isEqualTo("IllegalStateException");
    }

    @Test
    void tool_missing_argument_is_an_error_result_naming_it() {
      call("{\"name\":\"greet\",\"arguments\":{}}");

      JsonNode result = onlyResult();
      assertThat(result.get("isError").asBoolean()).isTrue();
      assertThat(result.get("content").get(0).get("text").asString()).contains("name");
    }

    @Test
    void wrong_argument_type_is_an_error_result_naming_it() {
      call("{\"name\":\"add\",\"arguments\":{\"a\":\"x\",\"b\":1}}");

      JsonNode result = onlyResult();
      assertThat(result.get("isError").asBoolean()).isTrue();
      assertThat(result.get("content").get(0).get("text").asString()).contains("a");
    }

    @Test
    void clew_exception_from_tool_is_json_rpc_error() {
      call("{\"name\":\"reject\"}");

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(error.message()).isEqualTo("nope");
    }

    @Test
    void cancellation_in_the_tool_sends_no_response_and_is_not_an_error_result() {
      call("{\"name\":\"cancelled\"}");

      assertThat(sink.responses()).isEmpty();
    }
  }

  @Nested
  class Conformance {

    @Test
    void list_tools_result_is_valid_against_the_spec_schema() {
      send("tools/list", "{}");

      assertThat(validate("ListToolsResult", onlyResult())).isEmpty();
    }

    @Test
    void call_tool_results_are_valid_against_the_spec_schema() {
      call("{\"name\":\"add\",\"arguments\":{\"a\":2,\"b\":3}}");
      call("{\"name\":\"greet\",\"arguments\":{}}");

      assertThat(sink.responses()).hasSize(2);
      for (var response : sink.responses()) {
        assertThat(validate("CallToolResult", ((JsonRpcResult) response).result())).isEmpty();
      }
    }
  }
}
