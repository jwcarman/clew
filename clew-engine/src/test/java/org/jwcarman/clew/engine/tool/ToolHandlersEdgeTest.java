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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.swagger.v3.oas.annotations.media.Schema;
import java.io.Serial;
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
import org.jwcarman.clew.api.error.ClewExceptionTranslator;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.engine.RecordingSink;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.TestReplays;
import org.jwcarman.clew.engine.apps.AppViews;
import org.jwcarman.clew.engine.dispatch.MethodHandler;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.handler.ExceptionTranslators;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.handler.HandlerInvoker;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.model.ResultType;
import org.jwcarman.clew.model.content.TextContent;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.jwcarman.clew.model.tool.CallToolResult;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * The corners of {@code tools/call} that {@link ToolHandlersTest}'s shared fixture does not reach.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ToolHandlersEdgeTest {

  private static final String AS_BUILT = "as built";
  private static final String FIRST_TEXT = "/content/0/text";
  private static final String REGION = "region";

  private static final RequestContext CTX =
      RequestContext.of(
          new RequestMeta(ProtocolVersion.CURRENT, JsonNodeFactory.instance.objectNode(), null));
  private static final String TOOLS_CALL = "tools/call";

  /** A failure whose translator throws the very exception it was given. */
  static class Echoed extends RuntimeException {
    @Serial private static final long serialVersionUID = 1L;

    Echoed(String message) {
      super(message);
    }
  }

  public static class Tools {
    @ClewTool(description = "Limit")
    public String limit(
        @Schema(description = "The limit") @ClewParam(header = "Limit") Integer limit) {
      return "limit " + limit;
    }

    @ClewTool(description = "Region")
    public String region(
        @Schema(description = "The region") @ClewParam(header = "Region") String region) {
      return "region " + region;
    }

    @ClewTool(description = "Well formed")
    public CallToolResult wellFormed() {
      return new CallToolResult(
          null, ResultType.COMPLETE, List.of(TextContent.of(AS_BUILT)), null, null);
    }

    @ClewTool(description = "Echoes")
    public String echoes() {
      throw new Echoed("boom");
    }
  }

  private final JsonMapper json = JsonMapper.builder().build();
  private final MethodRegistry methods = new MethodRegistry();
  private final RecordingSink sink = new RecordingSink();
  private final Logger handlerLogger = (Logger) LoggerFactory.getLogger(ToolHandlers.class);
  private final Logger failuresLogger = (Logger) LoggerFactory.getLogger(HandlerFailures.class);
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
  private Level originalLevel;
  private boolean originalAdditive;
  private boolean originalFailuresAdditive;

  @BeforeEach
  void register_tools_and_capture_logs() {
    ToolRegistry tools = new ToolRegistry();
    ToolSchemaGenerator schemas = new ToolSchemaGenerator(json);
    Tools bean = new Tools();
    Arrays.stream(Tools.class.getDeclaredMethods())
        .filter(m -> m.isAnnotationPresent(ClewTool.class))
        .forEach(m -> {
          ToolSignature sig = ToolSignature.of(m, Tools.class);
          tools.register(
              new RegisteredTool(
                  sig,
                  schemas.inputSchema(sig),
                  schemas.outputSchema(sig).orElse(null),
                  new HandlerInvoker(sig.handler(), bean, json),
                  null));
        });
    ExceptionTranslators translators =
        new ExceptionTranslators(
            List.of(
                ClewExceptionTranslator.of(
                    Echoed.class,
                    e -> {
                      throw e;
                    })));
    new ToolHandlers(
            tools,
            new ToolResultMapper(json),
            translators,
            new HandlerFailures(translators, json, json),
            json,
            TestReplays.replay(json),
            new ToolHandlers.Options(null, true, AppViews.none()))
        .registerWith(methods);
    originalLevel = handlerLogger.getLevel();
    originalAdditive = handlerLogger.isAdditive();
    handlerLogger.setLevel(Level.DEBUG);
    handlerLogger.setAdditive(false);
    logs.start();
    handlerLogger.addAppender(logs);
    originalFailuresAdditive = failuresLogger.isAdditive();
    failuresLogger.setAdditive(false);
    failuresLogger.addAppender(logs);
  }

  @AfterEach
  void detach_log_appender() {
    handlerLogger.detachAppender(logs);
    failuresLogger.detachAppender(logs);
    failuresLogger.setAdditive(originalFailuresAdditive);
    handlerLogger.setLevel(originalLevel);
    handlerLogger.setAdditive(originalAdditive);
    logs.stop();
  }

  private MethodHandler toolsCall() {
    return methods.find(TOOLS_CALL).orElseThrow();
  }

  private JsonNode call(String params, RequestContext ctx) {
    return toolsCall().handle(json.readTree(params), ctx, sink);
  }

  private List<ILoggingEvent> warnings() {
    return logs.list.stream().filter(e -> e.getLevel() == Level.WARN).toList();
  }

  @Nested
  class Params {

    @Test
    void params_that_are_not_an_object_are_invalid() {
      MethodHandler handler = toolsCall();
      JsonNode array = json.readTree("[]");

      assertThatThrownBy(() -> handler.handle(array, CTX, sink))
          .isInstanceOf(JsonRpcException.InvalidParams.class)
          .hasMessage("tools/call params must be an object");
    }

    @Test
    void absent_params_are_invalid() {
      MethodHandler handler = toolsCall();

      assertThatThrownBy(() -> handler.handle(null, CTX, sink))
          .isInstanceOf(JsonRpcException.InvalidParams.class)
          .hasMessage("tools/call params must be an object");
    }

    @Test
    void a_tool_name_that_is_not_text_is_invalid() {
      MethodHandler handler = toolsCall();
      JsonNode params = json.readTree("{\"name\":5}");

      assertThatThrownBy(() -> handler.handle(params, CTX, sink))
          .isInstanceOf(JsonRpcException.InvalidParams.class)
          .hasMessage("tools/call requires a tool name");
    }

    @Test
    void an_empty_tool_name_is_invalid() {
      MethodHandler handler = toolsCall();
      JsonNode params = json.readTree("{\"name\":\"\"}");

      assertThatThrownBy(() -> handler.handle(params, CTX, sink))
          .isInstanceOf(JsonRpcException.InvalidParams.class)
          .hasMessage("tools/call requires a tool name");
    }
  }

  @Nested
  class Header_arguments {

    private void callLimit(String limit, String header) {
      call(
          "{\"name\":\"limit\",\"arguments\":{\"limit\":" + limit + "}}",
          CTX.withParamHeaders(Map.of("limit", header)));
    }

    private JsonRpcException.ProtocolError mismatch(String limit, String header) {
      return catchThrowableOfType(
          JsonRpcException.ProtocolError.class, () -> callLimit(limit, header));
    }

    @Test
    void a_fractional_value_never_matches_a_whole_number_header() {
      JsonRpcException.ProtocolError error = mismatch("1.5", "1");

      assertThat(error.code()).isEqualTo(ErrorCodes.HEADER_MISMATCH);
    }

    @Test
    void a_whole_number_value_matches_a_header_of_the_same_number_written_with_a_zero_fraction() {
      JsonNode result =
          call(
              "{\"name\":\"limit\",\"arguments\":{\"limit\":3}}",
              CTX.withParamHeaders(Map.of("limit", "3.0")));

      assertThat(result.at(FIRST_TEXT).asString()).isEqualTo("limit 3");
    }

    @Test
    void a_whole_number_value_never_matches_a_header_of_another_number() {
      JsonRpcException.ProtocolError error = mismatch("1", "2");

      assertThat(error.code()).isEqualTo(ErrorCodes.HEADER_MISMATCH);
    }

    @Test
    void an_argument_whose_advertised_schema_states_no_type_never_matches_its_header()
        throws Exception {
      Method method = Tools.class.getMethod(REGION, String.class);
      ToolSignature sig = ToolSignature.of(method, Tools.class);
      ObjectNode untyped = json.createObjectNode().put("type", "object");
      untyped.putObject("properties").putObject(REGION);
      ToolRegistry registry = new ToolRegistry();
      registry.register(
          new RegisteredTool(
              sig, untyped, null, new HandlerInvoker(sig.handler(), new Tools(), json), null));
      MethodRegistry own = new MethodRegistry();
      ExceptionTranslators none = new ExceptionTranslators(List.of());
      new ToolHandlers(
              registry,
              new ToolResultMapper(json),
              none,
              new HandlerFailures(none, json, json),
              json,
              TestReplays.replay(json),
              new ToolHandlers.Options(null, true, AppViews.none()))
          .registerWith(own);
      MethodHandler handler = own.find(TOOLS_CALL).orElseThrow();
      JsonNode params = json.readTree("{\"name\":\"region\",\"arguments\":{\"region\":\"eu\"}}");
      RequestContext headers = CTX.withParamHeaders(Map.of(REGION, "eu"));

      assertThatThrownBy(() -> handler.handle(params, headers, sink))
          .isInstanceOfSatisfying(
              JsonRpcException.ProtocolError.class,
              e -> assertThat(e.code()).isEqualTo(ErrorCodes.HEADER_MISMATCH));
    }
  }

  @Nested
  class Results {

    @Test
    void a_well_formed_call_tool_result_is_returned_as_the_tool_built_it() {
      JsonNode result = call("{\"name\":\"well_formed\"}", CTX);

      assertThat(result.get("isError")).isNull();
      assertThat(result.at(FIRST_TEXT).asString()).isEqualTo(AS_BUILT);
      assertThat(warnings()).isEmpty();
    }

    @Test
    void a_context_without_meta_still_runs_the_tool() {
      JsonNode result = call("{\"name\":\"well_formed\"}", RequestContext.of(null));

      assertThat(result.at(FIRST_TEXT).asString()).isEqualTo(AS_BUILT);
    }
  }

  @Nested
  class Translators {

    @Test
    void a_translator_that_throws_the_failure_it_was_given_logs_it_once() {
      JsonNode result = call("{\"name\":\"echoes\"}", CTX);

      assertThat(result.get("isError").asBoolean()).isTrue();
      assertThat(result.at(FIRST_TEXT).asString()).isEqualTo("Tool execution failed");
      assertThat(warnings())
          .singleElement()
          .satisfies(event ->
              assertThat(event.getFormattedMessage())
                  .contains("'echoes'")
                  .contains(Echoed.class.getName())
                  .contains("threw"));
    }
  }
}
