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
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.jwcarman.clew.engine.Received.asReceived;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.networknt.schema.Error;
import com.networknt.schema.InputFormat;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import io.swagger.v3.oas.annotations.media.Schema;
import java.io.Serial;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.ClewParam;
import org.jwcarman.clew.api.Progress;
import org.jwcarman.clew.api.elicit.ElicitResult;
import org.jwcarman.clew.api.elicit.ElicitResult.Accepted;
import org.jwcarman.clew.api.error.ClewExceptionTranslator;
import org.jwcarman.clew.api.error.ClewProtocolException;
import org.jwcarman.clew.api.error.ClewToolException;
import org.jwcarman.clew.api.error.ProtocolError;
import org.jwcarman.clew.api.error.ToolError;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.ClewToolContext;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.RecordingSink;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.TestEngines;
import org.jwcarman.clew.engine.TestReplays;
import org.jwcarman.clew.engine.apps.AppViews;
import org.jwcarman.clew.engine.dispatch.MethodHandler;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.encryption.EncryptionKeys;
import org.jwcarman.clew.engine.handler.ExceptionTranslators;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.handler.HandlerInvoker;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcError;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcRequest;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResult;
import org.jwcarman.clew.engine.replay.ElicitationShapes;
import org.jwcarman.clew.engine.replay.Replay;
import org.jwcarman.clew.engine.replay.ReplaySettings;
import org.jwcarman.clew.engine.replay.RequestStateCodec;
import org.jwcarman.clew.engine.replay.Round;
import org.jwcarman.clew.model.ResultType;
import org.jwcarman.clew.model.SpecSchema;
import org.jwcarman.clew.model.content.TextContent;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.jwcarman.clew.model.tool.CallToolResult;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.DefaultTyping;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.jsontype.BasicPolymorphicTypeValidator;
import tools.jackson.databind.node.DecimalNode;
import tools.jackson.databind.node.DoubleNode;
import tools.jackson.databind.node.FloatNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ToolHandlersTest {

  record Sum(int total) {}

  enum Sky {
    CLEAR,
    CLOUDY
  }

  static class OrderNotFound extends Exception {
    @Serial private static final long serialVersionUID = 1L;

    OrderNotFound(String message) {
      super(message);
    }
  }

  static class AccountLocked extends RuntimeException {
    @Serial private static final long serialVersionUID = 1L;

    AccountLocked(String message) {
      super(message);
    }
  }

  static class SpecialToolException extends ClewToolException {
    @Serial private static final long serialVersionUID = 1L;

    SpecialToolException(String message) {
      super(message);
    }
  }

  static class ShakyToolException extends ClewToolException {
    @Serial private static final long serialVersionUID = 1L;

    ShakyToolException(String message) {
      super(message);
    }
  }

  static class Fragile extends RuntimeException {
    @Serial private static final long serialVersionUID = 1L;

    Fragile(String message) {
      super(message);
    }
  }

  static class ReturnsNothing extends RuntimeException {
    @Serial private static final long serialVersionUID = 1L;
  }

  static class CityMissing extends RuntimeException {
    @Serial private static final long serialVersionUID = 1L;

    CityMissing(String message) {
      super(message);
    }
  }

  public static class Unserializable {
    public String getValue() {
      throw new IllegalStateException("cannot serialize");
    }
  }

  record Name(String name) {}

  /** Tools that look something up and ask the user a question. */
  public static class AskingTools {
    final AtomicInteger lookups = new AtomicInteger();
    volatile boolean diverge;

    @ClewTool(description = "Ask")
    public String ask(ClewToolContext ctx) {
      return greeting(ctx.elicit("user_name", "What is your name?", Name.class));
    }

    @ClewTool(description = "Lookup then ask")
    public String lookupThenAsk(ClewToolContext ctx) {
      String id = ctx.step("lookup", String.class, () -> "id-" + lookups.incrementAndGet());
      return greeting(ctx.elicit("user_name", "What is your name?", Name.class)) + " " + id;
    }

    @ClewTool(description = "Swallowing")
    public String swallowing(ClewToolContext ctx) {
      try {
        return greeting(ctx.elicit("user_name", "What is your name?", Name.class));
      } catch (RuntimeException _) {
        throw new ClewToolException("The question failed");
      }
    }

    @ClewTool(description = "Tolerant")
    public String tolerant(ClewToolContext ctx) {
      try {
        return greeting(ctx.elicit("user_name", "What is your name?", Name.class));
      } catch (RuntimeException _) {
        return "carried on";
      }
    }

    @ClewTool(description = "Divergent")
    public String divergent(ClewToolContext ctx) {
      try {
        ctx.step(diverge ? "other" : "lookup", String.class, () -> "x");
        return greeting(ctx.elicit("user_name", "What is your name?", Name.class));
      } catch (RuntimeException _) {
        return "swallowed";
      }
    }

    /** Each round's untyped values, as the application's mapper bound them. */
    final List<Map<String, Object>> untypedValues = new CopyOnWriteArrayList<>();

    @ClewTool(description = "Untyped")
    public String untyped(
        @Schema(description = "The values") Map<String, Object> values, ClewToolContext ctx) {
      untypedValues.add(values);
      return greeting(ctx.elicit("user_name", "What is your name?", Name.class));
    }

    /** The sizes each round was given, before the tool emptied them. */
    final List<String> basketsSeen = new CopyOnWriteArrayList<>();

    @ClewTool(description = "Empties what it was given")
    public String emptying(
        @Schema(description = "The basket") ObjectNode basket,
        @Schema(description = "The extras") Map<String, Object> extras,
        ClewToolContext ctx) {
      basketsSeen.add(basket + " " + extras);
      basket.removeAll();
      extras.clear();
      return greeting(ctx.elicit("user_name", "What is your name?", Name.class));
    }

    @ClewTool(description = "Insisting")
    public String insisting(ClewToolContext ctx) {
      return "Hello "
          + ctx.elicit("user_name", "What is your name?", Name.class).orElseThrow().name();
    }

    @ClewTool(description = "Progress then ask")
    public String progressThenAsk(ClewToolContext ctx) {
      ctx.progress(Progress.of(1).withTotal(2));
      return greeting(ctx.elicit("user_name", "What is your name?", Name.class));
    }

    private static String greeting(ElicitResult<Name> answer) {
      return answer instanceof Accepted<Name> accepted
          ? "Hello " + accepted.value().name()
          : "No name";
    }
  }

  public static class Tools {
    /** Each kind of parameter that may be null or left out without a {@code @ClewParam}. */
    @ClewTool(description = "Nullables")
    public String nullables(
        @Schema(description = "The alert") @Nullable String alert,
        @Schema(description = "The limit") OptionalInt limit,
        @Schema(description = "The big") OptionalLong big,
        @Schema(description = "The ratio") OptionalDouble ratio) {
      return alert + "/" + limit + "/" + big + "/" + ratio;
    }

    @ClewTool(title = "Greeter", description = "Says hello")
    public String greet(@Schema(description = "Who to greet") String name) {
      return "Hello, " + name;
    }

    @ClewTool(description = "Add")
    public Sum add(@Schema(description = "The a") int a, @Schema(description = "The b") int b) {
      return new Sum(a + b);
    }

    @ClewTool(description = "Missing sum")
    public Sum missingSum() {
      return null;
    }

    @ClewTool(description = "Missing text")
    public String missingText() {
      return null;
    }

    @ClewTool(description = "Nothing")
    public void nothing() {
      // returns nothing
    }

    @ClewTool(description = "Boom")
    public String boom() {
      throw new IllegalStateException("kaboom");
    }

    @ClewTool(description = "Silent")
    public String silent() {
      throw new IllegalStateException();
    }

    @ClewTool(description = "Reject")
    public String reject() {
      throw new JsonRpcException.InvalidParams("nope");
    }

    @ClewTool(description = "Npe")
    public String npe() {
      throw new NullPointerException("secret pointer");
    }

    @ClewTool(description = "Illegal arg")
    public String illegalArg() {
      throw new IllegalArgumentException("secret argument");
    }

    @ClewTool(description = "Visible")
    public String visible() {
      throw new ClewToolException("shown to the model");
    }

    @ClewTool(description = "Coded")
    public String coded() {
      throw new ClewToolException(
          ToolError.of("coded failure").withCode("E42").withDetails(Map.of("id", 7)));
    }

    @ClewTool(description = "Code only")
    public String codeOnly() {
      throw new ClewToolException(ToolError.of("code only").withCode("E43"));
    }

    @ClewTool(description = "Order missing")
    public String orderMissing() throws OrderNotFound {
      throw new OrderNotFound("order 7 is secret");
    }

    @ClewTool(description = "Locked")
    public String locked() {
      throw new AccountLocked("account 9 is secret");
    }

    @ClewTool(description = "Special")
    public String special() {
      throw new SpecialToolException("original message");
    }

    @ClewTool(description = "Shaky")
    public String shaky() {
      throw new ShakyToolException("shaky own message");
    }

    @ClewTool(description = "Fragile")
    public String fragile() {
      throw new Fragile("fragile input");
    }

    @ClewTool(description = "Nullish")
    public String nullish() {
      throw new ReturnsNothing();
    }

    @ClewTool(description = "Protocol failure")
    public String protocolFailure() {
      throw new ClewProtocolException(
          ProtocolError.of(-32000, "Unknown city").withData(Map.of("city", "Atlantis")),
          new IllegalStateException("cause secret"));
    }

    @ClewTool(description = "City missing")
    public String cityMissing() {
      throw new CityMissing("city secret");
    }

    @ClewTool(description = "Blank message")
    public String blankMessage() {
      throw new ClewToolException(" ");
    }

    @ClewTool(description = "Wrapped visible")
    public String wrappedVisible() {
      throw new RuntimeException("outer", new ClewToolException("inner visible"));
    }

    @ClewTool(description = "Wrapped translated")
    public String wrappedTranslated() {
      throw new RuntimeException("outer", new AccountLocked("account 9 is secret"));
    }

    @ClewTool(description = "Bad details")
    public String badDetails() {
      throw new ClewToolException(
          ToolError.of("has details").withCode("E1").withDetails(new Unserializable()));
    }

    @ClewTool(description = "Unserializable")
    public Unserializable unserializable() {
      return new Unserializable();
    }

    /** Blocks until its thread is interrupted, as a transport does to cancel a request. */
    @ClewTool(description = "Cancelled")
    public String cancelled() throws InterruptedException {
      new CountDownLatch(1).await();
      return "never";
    }

    /** Fails with an interrupt in its cause chain although nothing interrupted the thread. */
    @ClewTool(description = "Stray interrupt")
    public String strayInterrupt() {
      throw new IllegalStateException(new InterruptedException("not a cancellation"));
    }

    /** Mirrors three arguments into {@code Mcp-Param-*} headers. */
    @ClewTool(description = "Route")
    public String route(
        @Schema(description = "The region") @ClewParam(header = "Region") String region,
        @Schema(description = "The priority") @ClewParam(header = "Priority")
            Optional<Integer> priority,
        @Schema(description = "The verbose") @ClewParam(header = "Verbose")
            Optional<Boolean> verbose,
        @Schema(description = "The query") String query) {
      return "%s %s %s %s".formatted(region, priority.orElse(null), verbose.orElse(null), query);
    }

    /** Mirrors an enum and a long argument into headers. */
    @ClewTool(description = "Route more")
    public String routeMore(
        @Schema(description = "The sky") @ClewParam(header = "Sky") Optional<Sky> sky,
        @Schema(description = "The count") @ClewParam(header = "Count") Optional<Long> count) {
      return sky.orElse(null) + " " + count.orElse(null);
    }

    /** Reports two progress steps, then whether it saw a cancellation. */
    @ClewTool(description = "Steps")
    public String steps(ClewToolContext ctx) {
      ctx.progress(Progress.of(1).withTotal(2));
      ctx.progress(Progress.of(2).withTotal(2).withMessage("done"));
      return ctx.isCancelled() ? "cancelled" : "finished";
    }

    @ClewTool(description = "Result without content")
    public CallToolResult resultWithoutContent() {
      return new CallToolResult(null, ResultType.COMPLETE, null, null, null);
    }

    @ClewTool(description = "Result holding null")
    public CallToolResult resultHoldingNull() {
      return new CallToolResult(
          null, ResultType.COMPLETE, Arrays.asList(TextContent.of("a"), null), null, null);
    }
  }

  private static final RequestContext CTX =
      RequestContext.of(
          new RequestMeta(ProtocolVersion.CURRENT, JsonNodeFactory.instance.objectNode(), null));

  private final JsonMapper json = JsonMapper.builder().build();
  private final ToolRegistry tools = new ToolRegistry();
  private final MethodRegistry methods = new MethodRegistry();
  private final ClewEngine engine = TestEngines.engine(methods);
  private final RecordingSink sink = new RecordingSink();
  private final Logger handlerLogger = (Logger) LoggerFactory.getLogger(ToolHandlers.class);
  private final Logger failuresLogger = (Logger) LoggerFactory.getLogger(HandlerFailures.class);
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
  private Level originalLevel;
  private boolean originalAdditive;
  private boolean originalFailuresAdditive;

  @BeforeEach
  void register_tools_and_handlers() {
    ToolSchemaGenerator schemas = new ToolSchemaGenerator(json);
    Tools bean = new Tools();
    Arrays.stream(Tools.class.getDeclaredMethods())
        .filter(m -> m.isAnnotationPresent(ClewTool.class))
        .sorted((x, y) -> x.getName().compareTo(y.getName()))
        .map(m -> registered(m, bean, schemas))
        .forEach(tools::register);
    List<ClewExceptionTranslator<?>> translators =
        List.of(
            ClewExceptionTranslator.of(
                OrderNotFound.class,
                e ->
                    ToolError.of("No such order")
                        .withCode("ORDER_NOT_FOUND")
                        .withDetails(Map.of("order", 7))),
            ClewExceptionTranslator.of(AccountLocked.class, e -> ToolError.of("Account is locked")),
            ClewExceptionTranslator.of(
                SpecialToolException.class, e -> ToolError.of("translated first")),
            ClewExceptionTranslator.of(
                Fragile.class,
                e -> {
                  throw new IllegalStateException("translator secret");
                }),
            ClewExceptionTranslator.of(
                ShakyToolException.class,
                e -> {
                  throw new IllegalStateException("shaky translator secret");
                }),
            ClewExceptionTranslator.of(ReturnsNothing.class, e -> null),
            ClewExceptionTranslator.of(
                CityMissing.class, e -> ProtocolError.invalidParams("No such city")));
    ExceptionTranslators registered = new ExceptionTranslators(translators);
    new ToolHandlers(
            tools,
            new ToolResultMapper(json),
            registered,
            new HandlerFailures(registered, json, json),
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
    Thread.interrupted();
  }

  private RegisteredTool registered(Method m, Tools bean, ToolSchemaGenerator schemas) {
    ToolSignature sig = ToolSignature.of(m, Tools.class);
    return new RegisteredTool(
        sig,
        schemas.inputSchema(sig),
        schemas.outputSchema(sig).orElse(null),
        new HandlerInvoker(sig.handler(), bean, json),
        null);
  }

  private void send(String method, String params) {
    send(method, params, CTX);
  }

  private void send(String method, String params, RequestContext ctx) {
    send(method, json.readTree(params), ctx);
  }

  private void send(String method, JsonNode params, RequestContext ctx) {
    engine.handle(
        new JsonRpcRequest(json.getNodeFactory().numberNode(7), method, params), ctx, sink);
  }

  private void call(String params) {
    send("tools/call", params);
  }

  private JsonNode onlyResult() {
    assertThat(sink.responses()).hasSize(1);
    return asReceived(((JsonRpcResult) sink.responses().get(0)).result());
  }

  private JsonRpcError onlyError() {
    assertThat(sink.responses()).hasSize(1);
    return (JsonRpcError) sink.responses().get(0);
  }

  private static List<Error> validate(String definition, JsonNode node) {
    return SpecSchema.definition(definition).validate(node.toString(), InputFormat.JSON);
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
      assertThat(listed).hasSize(34);
      JsonNode greet = find(listed, "greet");
      assertThat(greet.get("title").asString()).isEqualTo("Greeter");
      assertThat(greet.get("description").asString()).isEqualTo("Says hello");
      assertThat(
              greet.get("inputSchema").get("properties").get("name").get("description").asString())
          .isEqualTo("Who to greet");
      assertThat(greet.has("outputSchema")).isFalse();
      assertThat(find(listed, "add").get("outputSchema").get("properties").has("total")).isTrue();
    }

    @Test
    void cursor_is_invalid_params() {
      send("tools/list", "{\"cursor\":\"abc\"}");

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(error.message()).isEqualTo("Invalid cursor");
    }

    @Test
    void tools_methods_only_with_tools() {
      MethodRegistry empty = new MethodRegistry();
      ExceptionTranslators none = new ExceptionTranslators(List.of());

      new ToolHandlers(
              new ToolRegistry(),
              new ToolResultMapper(json),
              none,
              new HandlerFailures(none, json, json),
              json,
              TestReplays.replay(json),
              new ToolHandlers.Options(null, true, AppViews.none()))
          .registerWith(empty);

      assertThat(empty.find("tools/list")).isEmpty();
      assertThat(empty.find("tools/call")).isEmpty();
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
  class Nullable_parameters {

    private static final String EMPTY =
        "null/OptionalInt.empty/OptionalLong.empty/OptionalDouble.empty";

    @Test
    void null_arguments_bind_as_null_and_empty() {
      call(
          "{\"name\":\"nullables\",\"arguments\":"
              + "{\"alert\":null,\"limit\":null,\"big\":null,\"ratio\":null}}");

      assertThat(onlyResult().at("/content/0/text").asString()).isEqualTo(EMPTY);
    }

    @Test
    void absent_arguments_bind_as_null_and_empty() {
      call("{\"name\":\"nullables\",\"arguments\":{}}");

      assertThat(onlyResult().at("/content/0/text").asString()).isEqualTo(EMPTY);
    }

    @Test
    void present_arguments_bind_as_their_values() {
      call(
          "{\"name\":\"nullables\",\"arguments\":"
              + "{\"alert\":\"fire\",\"limit\":5,\"big\":6,\"ratio\":1.5}}");

      assertThat(onlyResult().at("/content/0/text").asString())
          .isEqualTo("fire/OptionalInt[5]/OptionalLong[6]/OptionalDouble[1.5]");
    }

    @Test
    void the_schema_requires_none_of_them_and_admits_null_for_each() {
      send("tools/list", "{}");

      JsonNode schema = null;
      for (JsonNode tool : onlyResult().get("tools")) {
        if (tool.get("name").asString().equals("nullables")) {
          schema = tool.get("inputSchema");
        }
      }
      assertThat(schema).isNotNull();
      assertThat(schema.has("required")).isFalse();
      JsonNode nulls = json.readTree("{\"alert\":null,\"limit\":null,\"big\":null,\"ratio\":null}");
      assertThat(
              SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
                  .getSchema(schema)
                  .validate(nulls))
          .isEmpty();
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
    void null_from_a_tool_with_an_output_schema_is_a_generic_tool_error_and_a_warning() {
      call("{\"name\":\"missing_sum\"}");

      assertThat(errorText(onlyResult())).isEqualTo("Tool execution failed");
      assertThat(warnings())
          .singleElement()
          .satisfies(event ->
              assertThat(event.getFormattedMessage())
                  .contains("'missing_sum'")
                  .contains("returned null")
                  .contains("structured result"));
    }

    @Test
    void null_from_a_text_tool_is_still_empty_content() {
      call("{\"name\":\"missing_text\"}");

      JsonNode result = onlyResult();
      assertThat(result.get("content")).isEmpty();
      assertThat(result.has("isError")).isFalse();
      assertThat(warnings()).isEmpty();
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

    static Stream<Arguments> malformed_params() {
      return Stream.of(
          arguments(named("null_arguments", "{\"name\":\"nothing\",\"arguments\":null}")),
          arguments(named("a_missing_name", "{\"arguments\":{}}")),
          arguments(
              named(
                  "arguments_that_are_not_an_object",
                  "{\"name\":\"greet\",\"arguments\":[\"Ada\"]}")));
    }

    @ParameterizedTest
    @MethodSource("malformed_params")
    void malformed_params_are_invalid_params(String params) {
      call(params);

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
    void an_unknown_tool_name_is_echoed_without_control_characters() {
      call("{\"name\":\"no\\npe\\u0007\"}");

      assertThat(onlyError().message()).isEqualTo("Unknown tool: nope");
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
    void a_binding_failure_logs_the_cause_class_at_debug_naming_tool_and_parameter() {
      // An integer the schema allows, but too large for an int: only binding rejects it.
      call("{\"name\":\"add\",\"arguments\":{\"a\":3000000000,\"b\":2}}");

      assertThat(logs.list)
          .filteredOn(event -> event.getLevel() == Level.DEBUG)
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getFormattedMessage())
                .contains("'add'")
                .contains("'a'")
                .containsPattern("tools\\.jackson\\.[\\w.]+Exception");
            assertThat(event.getThrowableProxy()).isNull();
          });
    }

    @Test
    void a_binding_failure_never_logs_the_client_value() {
      call("{\"name\":\"add\",\"arguments\":{\"a\":\"FORGED\\r\\nINFO fake line\",\"b\":2}}");

      assertThat(logs.list)
          .filteredOn(event -> event.getLevel() == Level.DEBUG)
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getFormattedMessage()).doesNotContain("FORGED");
            assertThat(event.getThrowableProxy()).isNull();
          });
    }

    @Test
    void protocol_exception_from_a_tool_is_a_json_rpc_error() {
      call("{\"name\":\"protocol_failure\"}");

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(-32000);
      assertThat(error.message()).isEqualTo("Unknown city");
      assertThat(error.data().get("city").asString()).isEqualTo("Atlantis");
      assertThat(error.toString()).doesNotContain("cause secret");
      assertThat(warnings()).isEmpty();
    }

    @Test
    void translator_protocol_error_is_a_json_rpc_error() {
      call("{\"name\":\"city_missing\"}");

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(error.message()).isEqualTo("No such city");
      assertThat(error.data()).isNull();
      assertThat(error.toString()).doesNotContain("city secret");
      assertThat(warnings()).isEmpty();
    }

    @Test
    void clew_exception_from_tool_is_json_rpc_error() {
      call("{\"name\":\"reject\"}");

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(error.message()).isEqualTo("nope");
    }

    @Test
    void a_tool_interrupted_by_its_transport_leaves_the_engine_unanswered() {
      sink.cancelByTransport();
      Thread.currentThread().interrupt();

      assertThatThrownBy(() -> call("{\"name\":\"cancelled\"}"))
          .hasRootCauseInstanceOf(InterruptedException.class);
      assertThat(sink.responses()).isEmpty();
    }

    /**
     * A cancellation is not a tool failure, so it is not turned into one: it leaves the engine, and
     * the transport, which knows whether it cancelled, answers it.
     */
    @Test
    void an_interrupt_in_the_cause_chain_leaves_the_engine_for_the_transport_to_answer() {
      assertThatThrownBy(() -> call("{\"name\":\"stray_interrupt\"}"))
          .hasRootCauseInstanceOf(InterruptedException.class);
      assertThat(sink.responses()).isEmpty();
    }
  }

  private String errorText(JsonNode result) {
    assertThat(result.get("isError").asBoolean()).isTrue();
    assertThat(result.get("resultType").asString()).isEqualTo("complete");
    assertThat(result.get("content")).hasSize(1);
    assertThat(result.get("content").get(0).get("type").asString()).isEqualTo("text");
    assertThat(result.has("structuredContent")).isFalse();
    return result.get("content").get(0).get("text").asString();
  }

  private List<ILoggingEvent> warnings() {
    return logs.list.stream().filter(e -> e.getLevel() == Level.WARN).toList();
  }

  @Nested
  class Failures_with_no_opt_in {

    private void assertHiddenWithHint(String toolName) {
      call("{\"name\":\"" + toolName + "\"}");

      JsonNode result = onlyResult();
      assertThat(errorText(result)).isEqualTo("Tool execution failed");
      assertThat(result.has("_meta")).isFalse();
      assertThat(validate("CallToolResult", result)).isEmpty();
      assertThat(warnings()).hasSize(1);
      ILoggingEvent warning = warnings().get(0);
      assertThat(warning.getFormattedMessage())
          .isEqualTo(
              "Tool '"
                  + toolName
                  + "' failed; the client was told only \"Tool execution failed\". Throw"
                  + " ClewToolException, or register a ClewExceptionTranslator, to send a message"
                  + " the model can see.");
      assertThat(warning.getThrowableProxy()).isNotNull();
    }

    @Test
    void an_illegal_state_exception_message_is_hidden() {
      assertHiddenWithHint("boom");
    }

    @Test
    void an_exception_without_a_message_is_hidden() {
      assertHiddenWithHint("silent");
    }

    @Test
    void a_null_pointer_exception_message_is_hidden() {
      assertHiddenWithHint("npe");
    }

    @Test
    void an_illegal_argument_exception_message_is_hidden() {
      assertHiddenWithHint("illegal_arg");
    }

    @Test
    void the_hidden_message_never_reaches_the_client() {
      call("{\"name\":\"npe\"}");

      assertThat(onlyResult().toString()).doesNotContain("secret");
    }

    @Test
    void an_unexpected_exception_never_reaches_the_client() {
      call("{\"name\":\"npe\"}");

      JsonNode result = onlyResult();
      assertThat(result.get("isError").asBoolean()).isTrue();
      assertThat(errorText(result)).isEqualTo("Tool execution failed");
      assertThat(result.toString()).doesNotContain("secret").doesNotContain("NullPointer");
      assertThat(result.has("_meta")).isFalse();
    }
  }

  @Nested
  class Failures_with_a_clew_tool_exception {

    @Test
    void its_message_is_shown_and_logged_at_debug_only() {
      call("{\"name\":\"visible\"}");

      JsonNode result = onlyResult();
      assertThat(errorText(result)).isEqualTo("shown to the model");
      assertThat(result.has("_meta")).isFalse();
      assertThat(validate("CallToolResult", result)).isEmpty();
      assertThat(warnings()).isEmpty();
      assertThat(logs.list).anyMatch(e -> e.getLevel() == Level.DEBUG);
    }

    @Test
    void its_code_and_details_go_in_meta() {
      call("{\"name\":\"coded\"}");

      JsonNode result = onlyResult();
      assertThat(errorText(result)).isEqualTo("coded failure");
      JsonNode error = result.get("_meta").get("org.jwcarman.clew/error");
      assertThat(error.get("code").asString()).isEqualTo("E42");
      assertThat(error.get("details").get("id").asInt()).isEqualTo(7);
      assertThat(validate("CallToolResult", result)).isEmpty();
    }

    @Test
    void a_code_without_details_omits_the_details_key() {
      call("{\"name\":\"code_only\"}");

      JsonNode error = onlyResult().get("_meta").get("org.jwcarman.clew/error");
      assertThat(error.get("code").asString()).isEqualTo("E43");
      assertThat(error.has("details")).isFalse();
    }

    @Test
    void a_subclass_with_a_translator_is_translated_first() {
      call("{\"name\":\"special\"}");

      assertThat(errorText(onlyResult())).isEqualTo("translated first");
    }
  }

  @Nested
  class Failures_with_a_translator {

    @Test
    void a_checked_domain_exception_is_translated_with_code_and_details() {
      call("{\"name\":\"order_missing\"}");

      JsonNode result = onlyResult();
      assertThat(errorText(result)).isEqualTo("No such order");
      JsonNode error = result.get("_meta").get("org.jwcarman.clew/error");
      assertThat(error.get("code").asString()).isEqualTo("ORDER_NOT_FOUND");
      assertThat(error.get("details").get("order").asInt()).isEqualTo(7);
      assertThat(result.toString()).doesNotContain("secret");
      assertThat(validate("CallToolResult", result)).isEmpty();
      assertThat(warnings()).isEmpty();
    }

    @Test
    void an_unchecked_domain_exception_is_translated() {
      call("{\"name\":\"locked\"}");

      JsonNode result = onlyResult();
      assertThat(errorText(result)).isEqualTo("Account is locked");
      assertThat(result.has("_meta")).isFalse();
      assertThat(validate("CallToolResult", result)).isEmpty();
    }

    @Test
    void a_translator_that_throws_gives_the_generic_result_and_logs_both_failures_unchanged() {
      call("{\"name\":\"fragile\"}");

      JsonNode result = onlyResult();
      assertThat(errorText(result)).isEqualTo("Tool execution failed");
      assertThat(result.toString()).doesNotContain("translator secret");
      assertThat(warnings()).hasSize(2);
      assertThat(warnings().get(0).getFormattedMessage())
          .contains("IllegalStateException")
          .contains("Fragile");
      assertThat(warnings().get(0).getThrowableProxy().getClassName()).contains("Fragile");
      assertThat(warnings().get(0).getThrowableProxy().getSuppressed()).isEmpty();
      assertThat(warnings().get(1).getThrowableProxy().getClassName())
          .isEqualTo(IllegalStateException.class.getName());
      assertThat(warnings().get(1).getThrowableProxy().getMessage()).isEqualTo("translator secret");
    }

    @Test
    void a_tool_exception_whose_translator_throws_still_gets_the_generic_message() {
      call("{\"name\":\"shaky\"}");

      JsonNode result = onlyResult();
      assertThat(errorText(result)).isEqualTo("Tool execution failed");
      assertThat(result.toString()).doesNotContain("shaky own message").doesNotContain("secret");
      assertThat(warnings()).hasSize(2);
      assertThat(warnings().get(0).getFormattedMessage())
          .contains("tool 'shaky'")
          .contains(ShakyToolException.class.getName())
          .contains("threw")
          .contains("the client was told only a generic failure");
      assertThat(warnings().get(1).getThrowableProxy().getMessage())
          .isEqualTo("shaky translator secret");
    }

    @Test
    void a_translator_that_returns_null_gives_the_generic_result_and_a_warning() {
      call("{\"name\":\"nullish\"}");

      assertThat(errorText(onlyResult())).isEqualTo("Tool execution failed");
      assertThat(warnings()).hasSize(1);
      assertThat(warnings().get(0).getFormattedMessage())
          .contains("ReturnsNothing")
          .contains("returned null")
          .doesNotContain("threw");
      assertThat(warnings().get(0).getThrowableProxy().getClassName()).contains("ReturnsNothing");
    }
  }

  @Nested
  class Failures_with_no_cause_chain_search {

    @Test
    void a_wrapped_clew_tool_exception_stays_generic() {
      call("{\"name\":\"wrapped_visible\"}");

      JsonNode result = onlyResult();
      assertThat(errorText(result)).isEqualTo("Tool execution failed");
      assertThat(result.toString()).doesNotContain("inner visible");
      assertThat(warnings()).hasSize(1);
    }

    @Test
    void a_wrapped_translated_type_stays_generic() {
      call("{\"name\":\"wrapped_translated\"}");

      JsonNode result = onlyResult();
      assertThat(errorText(result)).isEqualTo("Tool execution failed");
      assertThat(result.toString()).doesNotContain("locked");
      assertThat(warnings()).hasSize(1);
    }

    @Test
    void a_returned_result_without_content_is_a_generic_tool_error_and_a_warning() {
      call("{\"name\":\"result_without_content\"}");

      assertThat(errorText(onlyResult())).isEqualTo("Tool execution failed");
      assertThat(warnings())
          .singleElement()
          .satisfies(event ->
              assertThat(event.getFormattedMessage())
                  .contains("'result_without_content'")
                  .contains("null content"));
    }

    @Test
    void a_returned_result_holding_a_null_block_is_a_generic_tool_error_and_a_warning() {
      call("{\"name\":\"result_holding_null\"}");

      assertThat(errorText(onlyResult())).isEqualTo("Tool execution failed");
      assertThat(warnings())
          .singleElement()
          .satisfies(event ->
              assertThat(event.getFormattedMessage())
                  .contains("'result_holding_null'")
                  .contains("null content block"));
    }
  }

  @Nested
  class Failures_that_are_not_tool_errors {

    @Test
    void a_blank_clew_tool_exception_message_is_a_generic_tool_failure() {
      call("{\"name\":\"blank_message\"}");

      assertThat(errorText(onlyResult())).isEqualTo("Tool execution failed");
      assertThat(warnings()).hasSize(1);
    }

    @Test
    void unserializable_details_are_an_internal_error() {
      call("{\"name\":\"bad_details\"}");

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INTERNAL_ERROR);
      assertThat(warnings()).hasSize(1);
    }

    @Test
    void a_result_mapping_failure_is_an_internal_error() {
      call("{\"name\":\"unserializable\"}");

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INTERNAL_ERROR);
      assertThat(error.message()).doesNotContain("cannot serialize");
      assertThat(warnings()).hasSize(1);
    }
  }

  @Nested
  class Progress_from_a_tool {

    private RequestContext withToken(JsonNode token) {
      return RequestContext.of(
          new RequestMeta(ProtocolVersion.CURRENT, JsonNodeFactory.instance.objectNode(), token));
    }

    @Test
    void a_tool_reports_progress_with_the_request_token_before_its_result() {
      send(
          "tools/call", "{\"name\":\"steps\"}", withToken(json.getNodeFactory().stringNode("abc")));

      assertThat(sink.events()).hasSize(3);
      assertThat(sink.events().subList(0, 2))
          .extracting(JsonRpcNotification.class::cast)
          .extracting(JsonRpcNotification::method, n -> n.params().toString())
          .containsExactly(
              tuple(
                  "notifications/progress",
                  "{\"progressToken\":\"abc\",\"progress\":1.0,\"total\":2.0}"),
              tuple(
                  "notifications/progress",
                  "{\"progressToken\":\"abc\",\"progress\":2.0,\"total\":2.0,"
                      + "\"message\":\"done\"}"));
      assertThat(sink.events().get(2)).isInstanceOf(JsonRpcResult.class);
      assertThat(onlyResult().toString()).contains("finished");
    }

    @Test
    void a_tool_without_a_token_sends_only_its_result() {
      call("{\"name\":\"steps\"}");

      assertThat(sink.events()).hasSize(1);
      assertThat(onlyResult().toString()).contains("finished");
    }

    @Test
    void a_context_without_meta_reports_no_progress() {
      RecordingSink direct = new RecordingSink();
      JsonNode result =
          methods
              .find("tools/call")
              .orElseThrow()
              .handle(json.readTree("{\"name\":\"steps\"}"), RequestContext.of(null), direct);

      assertThat(direct.events()).isEmpty();
      assertThat(result.toString()).contains("finished");
    }

    @Test
    void the_context_is_not_an_argument_of_the_tool() {
      call("{\"name\":\"steps\",\"arguments\":{\"ctx\":\"not a context\"}}");

      assertThat(onlyResult().path("isError").asBoolean()).isFalse();
    }
  }

  @Nested
  class Header_parameters {

    private void route(String arguments, Map<String, String> headers) {
      send(
          "tools/call",
          "{\"name\":\"route\",\"arguments\":" + arguments + "}",
          CTX.withParamHeaders(headers));
    }

    private void assertHeaderMismatch(String header) {
      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.HEADER_MISMATCH);
      assertThat(error.message()).contains("Mcp-Param-" + header);
    }

    @Test
    void matching_header_passes() {
      route("{\"region\":\"us-west1\",\"query\":\"q\"}", Map.of("region", "us-west1"));

      assertThat(onlyResult().at("/content/0/text").asString()).isEqualTo("us-west1 null null q");
    }

    @Test
    void a_base64_header_is_decoded_before_comparing() {
      route(
          "{\"region\":\"Hello, 世界\",\"query\":\"q\"}",
          Map.of("region", "=?base64?SGVsbG8sIOS4lueVjA==?="));

      assertThat(onlyResult().at("/content/0/text").asString()).startsWith("Hello, 世界");
    }

    @Test
    void integers_and_booleans_compare_by_their_text() {
      route(
          "{\"region\":\"r\",\"priority\":42,\"verbose\":false,\"query\":\"q\"}",
          Map.of("region", "r", "priority", "42.0", "verbose", "false"));

      assertThat(onlyResult().at("/content/0/text").asString()).isEqualTo("r 42 false q");
    }

    @Test
    void missing_header_with_body_value_is_header_mismatch() {
      route("{\"region\":\"us-west1\",\"query\":\"q\"}", Map.of());

      assertHeaderMismatch("Region");
    }

    @Test
    void mismatched_header_is_header_mismatch() {
      route("{\"region\":\"us-west1\",\"query\":\"q\"}", Map.of("region", "eu-west1"));

      assertHeaderMismatch("Region");
    }

    @Test
    void invalid_base64_is_header_mismatch() {
      route("{\"region\":\"Hello\",\"query\":\"q\"}", Map.of("region", "=?base64?SGVsbG8?="));

      assertHeaderMismatch("Region");
    }

    @Test
    void a_header_without_an_argument_is_header_mismatch() {
      route("{\"region\":\"r\",\"query\":\"q\"}", Map.of("region", "r", "priority", "1"));

      assertHeaderMismatch("Priority");
    }

    @Test
    void header_requirements_apply_only_when_headers_are_carried() {
      String arguments = "{\"name\":\"route\",\"arguments\":{\"region\":\"us\",\"query\":\"q\"}}";

      send("tools/call", arguments, CTX.withoutHeaders());
      send("tools/call", arguments, CTX);

      assertThat(sink.responses()).hasSize(2);
      assertThat(
              ((JsonRpcResult) sink.responses().get(0)).result().at("/content/0/text").asString())
          .isEqualTo("us null null q");
      assertThat(((JsonRpcError) sink.responses().get(1)).code())
          .isEqualTo(ErrorCodes.HEADER_MISMATCH);
    }

    @Test
    void a_null_argument_expects_no_header() {
      route("{\"region\":\"r\",\"priority\":null,\"query\":\"q\"}", Map.of("region", "r"));

      // The header check passes; the input schema, which never admits null for a header argument,
      // then rejects the call.
      JsonNode result = onlyResult();
      assertThat(result.get("isError").asBoolean()).isTrue();
      assertThat(result.at("/content/0/text").asString())
          .isEqualTo("/priority: null found, integer expected");
    }

    @Test
    void a_differently_written_integer_is_header_mismatch() {
      route(
          "{\"region\":\"r\",\"priority\":42,\"query\":\"q\"}",
          Map.of("region", "r", "priority", "forty-two"));

      assertHeaderMismatch("Priority");
    }

    @Test
    void a_boolean_header_must_be_lower_case() {
      route(
          "{\"region\":\"r\",\"verbose\":true,\"query\":\"q\"}",
          Map.of("region", "r", "verbose", "TRUE"));

      assertHeaderMismatch("Verbose");
    }

    @Test
    void a_non_scalar_argument_is_header_mismatch() {
      route("{\"region\":{\"name\":\"r\"},\"query\":\"q\"}", Map.of("region", "r"));

      assertHeaderMismatch("Region");
    }

    @Test
    void headers_of_arguments_without_a_header_are_ignored() {
      route("{\"region\":\"r\",\"query\":\"q\"}", Map.of("region", "r", "query", "other"));

      assertThat(onlyResult().at("/content/0/text").asString()).isEqualTo("r null null q");
    }

    private void routeMore(String arguments, Map<String, String> headers) {
      send(
          "tools/call",
          "{\"name\":\"route_more\",\"arguments\":" + arguments + "}",
          CTX.withParamHeaders(headers));
    }

    @Test
    void a_fractional_number_for_an_integer_is_header_mismatch() {
      route(
          "{\"region\":\"r\",\"priority\":1.5,\"query\":\"q\"}",
          Map.of("region", "r", "priority", "1.5"));

      assertHeaderMismatch("Priority");
    }

    @Test
    void a_number_for_a_boolean_is_header_mismatch() {
      route(
          "{\"region\":\"r\",\"verbose\":1,\"query\":\"q\"}",
          Map.of("region", "r", "verbose", "1"));

      assertHeaderMismatch("Verbose");
    }

    @Test
    void a_number_for_an_enum_is_header_mismatch() {
      routeMore("{\"sky\":0}", Map.of("sky", "0"));

      assertHeaderMismatch("Sky");
    }

    @Test
    void an_enum_matches_its_constant() {
      routeMore("{\"sky\":\"CLEAR\"}", Map.of("sky", "CLEAR"));

      assertThat(onlyResult().at("/content/0/text").asString()).isEqualTo("CLEAR null");
    }

    @ParameterizedTest
    @ValueSource(strings = {"1", "1.0"})
    void a_number_for_a_string_is_header_mismatch(String header) {
      route("{\"region\":1,\"query\":\"q\"}", Map.of("region", header));

      assertHeaderMismatch("Region");
    }

    @Test
    void a_string_for_an_integer_is_header_mismatch() {
      route(
          "{\"region\":\"r\",\"priority\":\"01\",\"query\":\"q\"}",
          Map.of("region", "r", "priority", "1"));

      assertHeaderMismatch("Priority");
    }

    @ParameterizedTest
    @ValueSource(strings = {"1e0", "+1", "01", "1.", ".0", "-0x1", " 1"})
    void an_integer_header_must_be_a_plain_decimal(String header) {
      route(
          "{\"region\":\"r\",\"priority\":1,\"query\":\"q\"}",
          Map.of("region", "r", "priority", header));

      assertHeaderMismatch("Priority");
    }

    @Test
    void an_infinite_number_is_header_mismatch() {
      route(
          "{\"region\":\"r\",\"priority\":1e400,\"query\":\"q\"}",
          Map.of("region", "r", "priority", "1"));

      assertHeaderMismatch("Priority");
    }

    private void routeWithPriority(BigDecimal priority) {
      routeWithPriority(priority, "1");
    }

    private void routeWithPriority(BigDecimal priority, String header) {
      routeWithPriority(DecimalNode.valueOf(priority), header);
    }

    private void routeWithPriority(JsonNode priority, String header) {
      ObjectNode arguments = json.createObjectNode();
      arguments.put("region", "r");
      arguments.set("priority", priority);
      arguments.put("query", "q");
      ObjectNode params = json.createObjectNode();
      params.put("name", "route");
      params.set("arguments", arguments);
      send("tools/call", params, CTX.withParamHeaders(Map.of("region", "r", "priority", header)));
    }

    @ParameterizedTest
    @ValueSource(doubles = {Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NaN})
    void a_non_finite_double_is_a_header_mismatch_not_a_crash(double value) {
      routeWithPriority(DoubleNode.valueOf(value), "0");

      assertHeaderMismatch("Priority");
    }

    @ParameterizedTest
    @ValueSource(floats = {Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NaN})
    void a_non_finite_float_is_a_header_mismatch_not_a_crash(float value) {
      routeWithPriority(FloatNode.valueOf(value), "0");

      assertHeaderMismatch("Priority");
    }

    @Test
    void a_huge_decimal_body_value_is_a_header_mismatch_not_a_crash() {
      routeWithPriority(new BigDecimal("1e400"));

      assertHeaderMismatch("Priority");
    }

    @Test
    void a_zero_with_a_large_exponent_matches_a_zero_header() {
      routeWithPriority(new BigDecimal("0E+100"), "0");

      assertThat(onlyResult().at("/content/0/text").asString()).isEqualTo("r 0 null q");
    }

    @Test
    void a_huge_exponent_returns_promptly() {
      assertTimeoutPreemptively(
          Duration.ofSeconds(1), () -> routeWithPriority(new BigDecimal("1e100000000")));

      assertHeaderMismatch("Priority");
    }

    @ParameterizedTest
    @ValueSource(strings = {"9007199254740991", "-9007199254740991"})
    void integers_at_the_safe_range_limits_pass(String value) {
      routeMore("{\"count\":" + value + "}", Map.of("count", value));

      assertThat(onlyResult().at("/content/0/text").asString()).isEqualTo("null " + value);
    }

    @ParameterizedTest
    @ValueSource(strings = {"9007199254740992", "-9007199254740992"})
    void integers_beyond_the_safe_range_are_header_mismatch(String value) {
      routeMore("{\"count\":" + value + "}", Map.of("count", value));

      assertHeaderMismatch("Count");
    }

    @Test
    void a_supplied_schema_header_is_matched_by_its_advertised_type() throws Exception {
      // A supplied header type must suit the Java type, so it is the generated type: a number is
      // no match for a "string" header, even when its digits equal the header's.
      Method method =
          Tools.class.getMethod(
              "route", String.class, Optional.class, Optional.class, String.class);
      ObjectNode supplied =
          json.readValue(
              """
              {"type": "object",
               "properties": {"region": {"type": "string", "x-mcp-header": "Region"},
                              "priority": {"type": "integer", "x-mcp-header": "Priority"},
                              "verbose": {"type": "boolean", "x-mcp-header": "Verbose"},
                              "query": {"type": "string"}},
               "required": ["region", "query"]}\
              """,
              ObjectNode.class);
      ToolRegistry registry = new ToolRegistry();
      registry.register(
          registered(method, new Tools(), new ToolSchemaGenerator(json)).withInputSchema(supplied));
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
      MethodHandler call = own.find("tools/call").orElseThrow();
      JsonNode params =
          json.readTree("{\"name\":\"route\",\"arguments\":{\"region\":7,\"query\":\"q\"}}");
      RequestContext headers = CTX.withParamHeaders(Map.of("region", "7"));

      assertThatThrownBy(() -> call.handle(params, headers, sink))
          .isInstanceOfSatisfying(
              JsonRpcException.ProtocolError.class,
              e -> assertThat(e.code()).isEqualTo(ErrorCodes.HEADER_MISMATCH));
    }

    @Test
    void the_mismatch_message_never_echoes_the_values() {
      route("{\"region\":\"secret-a\",\"query\":\"q\"}", Map.of("region", "secret-b"));

      assertThat(onlyError().message()).doesNotContain("secret");
    }
  }

  @Nested
  class Hostile_binding_mapper {

    private final JsonMapper hostile =
        JsonMapper.builder()
            .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .changeDefaultPropertyInclusion(
                inclusion -> inclusion.withValueInclusion(JsonInclude.Include.NON_EMPTY))
            .enable(SerializationFeature.WRAP_ROOT_VALUE)
            .activateDefaultTyping(
                BasicPolymorphicTypeValidator.builder().allowIfBaseType(Object.class).build(),
                DefaultTyping.NON_FINAL)
            .build();

    private MethodRegistry registered() throws Exception {
      ToolSchemaGenerator schemas = new ToolSchemaGenerator(hostile);
      ToolRegistry registry = new ToolRegistry();
      for (Method method :
          List.of(
              Tools.class.getMethod("add", int.class, int.class),
              Tools.class.getMethod("nothing"))) {
        registry.register(
            RegisteredTool.of(
                ToolSignature.of(method, Tools.class), schemas, new Tools(), hostile, false));
      }
      ExceptionTranslators none = new ExceptionTranslators(List.of());
      MethodRegistry own = new MethodRegistry();
      new ToolHandlers(
              registry,
              new ToolResultMapper(hostile),
              none,
              new HandlerFailures(none, json, hostile),
              json,
              TestReplays.replay(json),
              new ToolHandlers.Options(null, true, AppViews.none()))
          .registerWith(own);
      return own;
    }

    private JsonNode envelope(MethodRegistry own, String method, String params) {
      JsonNode result = own.find(method).orElseThrow().handle(json.readTree(params), CTX, sink);
      return asReceived(
          new JsonRpcCodec(json)
              .write(new JsonRpcResult(JsonNodeFactory.instance.numberNode(1), result)));
    }

    @Test
    void list_and_call_envelopes_keep_the_spec_names_and_empty_values() throws Exception {
      MethodRegistry own = registered();

      JsonNode list = envelope(own, "tools/list", "{}");
      JsonNode added =
          envelope(own, "tools/call", "{\"name\":\"add\",\"arguments\":{\"a\":1,\"b\":2}}");
      JsonNode nothing = envelope(own, "tools/call", "{\"name\":\"nothing\"}");

      assertThat(list.get("jsonrpc").asString()).isEqualTo("2.0");
      assertThat(list.get("result").propertyNames()).contains("resultType", "ttlMs", "tools");
      assertThat(list.at("/result/tools/0").propertyNames()).contains("inputSchema");
      assertThat(added.get("result").propertyNames())
          .contains("resultType", "content", "structuredContent")
          .doesNotContain("result_type", "structured_content");
      assertThat(nothing.at("/result/content").isArray()).isTrue();
      assertThat(nothing.at("/result/content")).isEmpty();
    }
  }

  @Nested
  class Replay_of_tools_call {

    private static final String ADA =
        "{\"user_name\":{\"action\":\"accept\",\"content\":{\"name\":\"Ada\"}}}";
    private static final String DECLINED = "{\"user_name\":{\"action\":\"decline\"}}";

    private final AskingTools asking = new AskingTools();
    private final MethodRegistry own = new MethodRegistry();
    private final ClewEngine ownEngine = TestEngines.engine(own);

    @BeforeEach
    void register_asking_tools() {
      ToolSchemaGenerator schemas = new ToolSchemaGenerator(json);
      ToolRegistry registry = new ToolRegistry();
      Arrays.stream(AskingTools.class.getDeclaredMethods())
          .filter(m -> m.isAnnotationPresent(ClewTool.class))
          .forEach(m ->
              registry.register(
                  RegisteredTool.of(
                      ToolSignature.of(m, AskingTools.class), schemas, asking, json, false)));
      ExceptionTranslators none = new ExceptionTranslators(List.of());
      Replay replay =
          new Replay(
              new RequestStateCodec(EncryptionKeys.ephemeral(), json),
              new Round.Services(new ElicitationShapes(json), json, json, ReplaySettings.DEFAULTS),
              Clock.fixed(Instant.parse("2026-12-18T00:00:00Z"), ZoneOffset.UTC));
      new ToolHandlers(
              registry,
              new ToolResultMapper(json),
              none,
              new HandlerFailures(none, json, json),
              json,
              replay,
              new ToolHandlers.Options(null, true, AppViews.none()))
          .registerWith(own);
    }

    private RequestContext context(String capabilities, JsonNode token) {
      return RequestContext.of(
          new RequestMeta(
              ProtocolVersion.CURRENT, (ObjectNode) json.readTree(capabilities), token));
    }

    private RequestContext elicitingClient() {
      return context("{\"elicitation\":{}}", null);
    }

    private void callAs(RequestContext ctx, String params) {
      ownEngine.handle(
          new JsonRpcRequest(
              json.getNodeFactory().numberNode(7), "tools/call", json.readTree(params)),
          ctx,
          sink);
    }

    private String retryParams(String tool, String state, String responses) {
      return "{\"name\":\""
          + tool
          + "\",\"requestState\":\""
          + state
          + "\",\"inputResponses\":"
          + responses
          + "}";
    }

    private String firstState(String tool) {
      callAs(elicitingClient(), "{\"name\":\"" + tool + "\"}");
      String state = onlyResult().get("requestState").stringValue();
      sink.events().clear();
      sink.responses().clear();
      return state;
    }

    @Test
    void untyped_numbers_bind_as_the_application_mapper_reads_them_in_every_round() {
      String call = "{\"name\":\"untyped\",\"arguments\":{\"values\":{\"x\":1.5,\"z\":-0.0}}";
      callAs(elicitingClient(), call + "}");
      String state = onlyResult().get("requestState").stringValue();
      sink.responses().clear();

      callAs(
          elicitingClient(),
          call + ",\"requestState\":\"" + state + "\",\"inputResponses\":" + ADA + "}");

      assertThat(onlyResult().at("/content/0/text").stringValue()).isEqualTo("Hello Ada");
      assertThat(asking.untypedValues)
          .hasSize(2)
          .allSatisfy(values -> {
            assertThat(values).containsEntry("x", 1.5);
            assertThat(values).containsEntry("z", -0.0);
          });
    }

    // The token seals the client's arguments, whatever the tool did to the values it was given.
    @Test
    void a_tool_that_changes_its_arguments_still_resumes_with_the_same_ones() {
      String call =
          "{\"name\":\"emptying\",\"arguments\":{\"basket\":{\"pears\":2},\"extras\":{\"bag\":1}}";
      callAs(elicitingClient(), call + "}");
      String state = onlyResult().get("requestState").stringValue();
      sink.responses().clear();

      callAs(
          elicitingClient(),
          call + ",\"requestState\":\"" + state + "\",\"inputResponses\":" + ADA + "}");

      assertThat(onlyResult().at("/content/0/text").stringValue()).isEqualTo("Hello Ada");
      assertThat(asking.basketsSeen).hasSize(2).containsOnly("{\"pears\":2} {bag=1}");
    }

    @Test
    void elicit_without_answer_returns_input_required() {
      callAs(elicitingClient(), "{\"name\":\"ask\"}");

      JsonNode result = onlyResult();
      assertThat(result.get("resultType").stringValue()).isEqualTo("input_required");
      assertThat(result.get("inputRequests").get("user_name").get("method").stringValue())
          .isEqualTo("elicitation/create");
      assertThat(result.get("requestState").isString()).isTrue();
    }

    @Test
    void retry_with_state_and_answer_returns_call_tool_result() {
      String state = firstState("lookup_then_ask");

      callAs(elicitingClient(), retryParams("lookup_then_ask", state, ADA));

      JsonNode result = onlyResult();
      assertThat(result.get("resultType").stringValue()).isEqualTo("complete");
      assertThat(result.at("/content/0/text").stringValue()).isEqualTo("Hello Ada id-1");
      assertThat(asking.lookups).hasValue(1);
    }

    @Test
    void a_recorded_answer_replays_for_a_client_without_the_elicitation_capability() {
      String state = firstState("ask");

      callAs(context("{}", null), retryParams("ask", state, ADA));

      assertThat(onlyResult().at("/content/0/text").stringValue()).isEqualTo("Hello Ada");
    }

    @Test
    void tools_list_never_returns_input_required() {
      ownEngine.handle(
          new JsonRpcRequest(
              json.getNodeFactory().numberNode(7), "tools/list", json.readTree("{}")),
          elicitingClient(),
          sink);

      JsonNode result = onlyResult();
      assertThat(result.get("resultType").stringValue()).isEqualTo("complete");
      assertThat(result.has("requestState")).isFalse();
      assertThat(result.has("inputRequests")).isFalse();
    }

    @Test
    void swallowed_signal_still_returns_input_required() {
      callAs(elicitingClient(), "{\"name\":\"swallowing\"}");

      assertThat(onlyResult().get("resultType").stringValue()).isEqualTo("input_required");
    }

    @Test
    void swallowed_capability_error_is_still_32021() {
      callAs(context("{}", null), "{\"name\":\"tolerant\"}");

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.MISSING_REQUIRED_CLIENT_CAPABILITY);
      assertThat(error.data()).hasToString("{\"requiredCapabilities\":{\"elicitation\":{}}}");
    }

    @Test
    void diverged_replay_is_32602_even_if_the_tool_catches_it() {
      String state = firstState("divergent");
      asking.diverge = true;

      callAs(elicitingClient(), retryParams("divergent", state, ADA));

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(error.message())
          .isEqualTo(
              "Replay diverged at journal entry 0: expected step 'lookup', reached step 'other'");
    }

    @Test
    void declined_elicit_or_throw_is_a_tool_error_with_is_error_true() {
      String state = firstState("insisting");

      callAs(elicitingClient(), retryParams("insisting", state, DECLINED));

      JsonNode result = onlyResult();
      assertThat(result.get("isError").asBoolean()).isTrue();
      assertThat(result.at("/content/0/text").stringValue()).contains("declined");
    }

    @Test
    void progress_then_elicit_ends_with_input_required_as_the_last_event() {
      callAs(
          context("{\"elicitation\":{}}", json.getNodeFactory().stringNode("abc")),
          "{\"name\":\"progress_then_ask\"}");

      assertThat(sink.events()).hasSize(2);
      assertThat(sink.events().get(0)).isInstanceOf(JsonRpcNotification.class);
      assertThat(sink.events().get(1)).isInstanceOf(JsonRpcResult.class);
      assertThat(onlyResult().get("resultType").stringValue()).isEqualTo("input_required");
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
