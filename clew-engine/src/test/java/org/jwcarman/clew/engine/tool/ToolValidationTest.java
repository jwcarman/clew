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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.sun.net.httpserver.HttpServer;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.ClewParam;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.ToolResult;
import org.jwcarman.clew.engine.RecordingSink;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.TestReplays;
import org.jwcarman.clew.engine.apps.AppViews;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.handler.ExceptionTranslators;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.handler.HandlerInvoker;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.model.content.TextContent;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.jwcarman.clew.model.tool.CallToolResult;
import org.jwcarman.methodical.schema.validation.SchemaValidator;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/** Decisions 2 and 3: arguments are checked against the advertised schema, results optionally. */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ToolValidationTest {

  private static final RequestContext CTX =
      RequestContext.of(
          new RequestMeta(ProtocolVersion.CURRENT, JsonNodeFactory.instance.objectNode(), null));

  private static final String TEXT = "/content/0/text";
  private static final String IS_ERROR = "isError";

  /** A hand-written schema with a pattern, an enum and a maximum, as Review Focus 1 has it. */
  private static final String ORDER_SCHEMA =
      """
      {"type": "object",
       "properties": {
         "code": {"type": "string", "pattern": "^[A-Z]{3}$"},
         "size": {"type": "string", "enum": ["S", "M", "L"]},
         "quantity": {"type": "integer", "maximum": 10}},
       "required": ["code", "size", "quantity"]}
      """;

  record Sum(int total) {}

  public static class Tools {
    private final AtomicInteger runs = new AtomicInteger();

    @ClewTool(description = "Order")
    public String order(
        @Schema(description = "The code") String code,
        @Schema(description = "The size") String size,
        @Schema(description = "The quantity") int quantity) {
      runs.incrementAndGet();
      return code + " " + size + " " + quantity;
    }

    @ClewTool(description = "Named")
    public String named(@Schema(description = "The value") Named value) {
      runs.incrementAndGet();
      return value.name();
    }

    @ClewTool(description = "Tally")
    public String tally(@Schema(description = "The counts") Map<String, Integer> counts) {
      runs.incrementAndGet();
      return String.valueOf(counts.size());
    }

    @ClewTool(description = "Sum")
    public Sum sum(@Schema(description = "The total") int total) {
      runs.incrementAndGet();
      return new Sum(total);
    }

    @ClewTool(description = "Typed sum")
    public ToolResult<Sum> typedSum(@Schema(description = "The total") int total) {
      runs.incrementAndGet();
      return ToolResult.of(new Sum(total)).withText("Total " + total);
    }

    @ClewTool(description = "Raw sum")
    public CallToolResult rawSum(@Schema(description = "The total") int total) {
      runs.incrementAndGet();
      return CallToolResult.of(TextContent.of("Total " + total))
          .withStructuredContent(new Sum(total));
    }

    @ClewTool(description = "Raw text")
    public CallToolResult rawText() {
      runs.incrementAndGet();
      return CallToolResult.of(TextContent.of("no data"));
    }

    @ClewTool(description = "Raw refusal")
    public CallToolResult rawRefusal() {
      runs.incrementAndGet();
      return CallToolResult.error(TextContent.of("Out of stock"));
    }

    @ClewTool(description = "Scale")
    public String scale(@Schema(description = "The factor") float factor) {
      runs.incrementAndGet();
      return "scale " + factor;
    }

    @ClewTool(description = "Small")
    public String small(@Schema(description = "The value") byte value) {
      runs.incrementAndGet();
      return "small " + value;
    }

    @ClewTool(description = "Large")
    public String large(@Schema(description = "The value") long value) {
      runs.incrementAndGet();
      return "large " + value;
    }

    @ClewTool(description = "Limited")
    public String limited(
        @Schema(description = "The limit") @ClewParam(header = "Limit") Integer limit) {
      runs.incrementAndGet();
      return "limit " + limit;
    }
  }

  record Named(@Schema(description = "The name") @Size(max = 10) String name) {}

  private final JsonMapper json = JsonMapper.builder().build();
  private final Tools bean = new Tools();
  private final ToolSchemaGenerator schemas = new ToolSchemaGenerator(json);
  private final Logger handlerLogger = (Logger) LoggerFactory.getLogger(ToolHandlers.class);
  private final Logger mapperLogger = (Logger) LoggerFactory.getLogger(ToolResultMapper.class);
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

  @BeforeEach
  void capture_logs() {
    logs.start();
    for (Logger logger : List.of(handlerLogger, mapperLogger)) {
      logger.addAppender(logs);
      logger.setAdditive(false);
    }
  }

  @AfterEach
  void release_logs() {
    for (Logger logger : List.of(handlerLogger, mapperLogger)) {
      logger.detachAppender(logs);
      logger.setAdditive(true);
    }
    logs.stop();
  }

  private RegisteredTool tool(String method) {
    return Arrays.stream(Tools.class.getDeclaredMethods())
        .filter(m -> m.getName().equals(method))
        .map(m -> RegisteredTool.of(ToolSignature.of(m, Tools.class), schemas, bean, json, false))
        .findFirst()
        .orElseThrow();
  }

  private ObjectNode schema(String text) {
    return (ObjectNode) json.readTree(text);
  }

  private MethodRegistry register(
      ToolResultMapper mapper, ToolHandlers.Options options, RegisteredTool... tools) {
    ToolRegistry registry = new ToolRegistry();
    Arrays.stream(tools).forEach(registry::register);
    ExceptionTranslators none = new ExceptionTranslators(List.of());
    MethodRegistry methods = new MethodRegistry();
    new ToolHandlers(
            registry,
            mapper,
            none,
            new HandlerFailures(none, json, json),
            json,
            TestReplays.replay(json),
            options)
        .registerWith(methods);
    return methods;
  }

  private MethodRegistry register(RegisteredTool... tools) {
    return register(
        new ToolResultMapper(json), new ToolHandlers.Options(null, true, AppViews.none()), tools);
  }

  private JsonNode call(MethodRegistry methods, String name, String arguments) {
    return call(methods, name, arguments, CTX);
  }

  private JsonNode call(MethodRegistry methods, String name, String arguments, RequestContext ctx) {
    ObjectNode params = json.createObjectNode().put("name", name);
    params.set("arguments", json.readTree(arguments));
    return methods.find("tools/call").orElseThrow().handle(params, ctx, new RecordingSink());
  }

  @Nested
  class Input_validation {

    @Test
    void every_violation_is_listed_and_the_tool_never_runs() {
      MethodRegistry methods = register(tool("order").withInputSchema(schema(ORDER_SCHEMA)));

      JsonNode result =
          call(methods, "order", "{\"code\": \"abc\", \"size\": \"XL\", \"quantity\": 99}");

      assertThat(result.get(IS_ERROR).asBoolean()).isTrue();
      assertThat(result.get("content")).hasSize(1);
      assertThat(result.at(TEXT).asString().lines().toList())
          .containsExactlyInAnyOrder(
              "/code: does not match the regex pattern ^[A-Z]{3}$",
              "/size: does not have a value in the enumeration [\"S\", \"M\", \"L\"]",
              "/quantity: must have a maximum value of 10");
      assertThat(bean.runs).hasValue(0);
    }

    @Test
    void a_size_annotation_on_a_record_argument_is_enforced_on_the_call() {
      MethodRegistry methods = register(tool("named"));

      JsonNode tooLong =
          call(methods, "named", "{\"value\": {\"name\": \"" + "x".repeat(11) + "\"}}");
      JsonNode fits = call(methods, "named", "{\"value\": {\"name\": \"" + "x".repeat(10) + "\"}}");

      assertThat(tooLong.get(IS_ERROR).asBoolean()).isTrue();
      assertThat(tooLong.at(TEXT).asString()).startsWith("/value/name: ");
      assertThat(bean.runs).hasValue(1);
      assertThat(fits.has(IS_ERROR) && fits.get(IS_ERROR).asBoolean()).isFalse();
    }

    @Test
    void a_missing_required_argument_is_named_in_the_pointer() {
      MethodRegistry methods = register(tool("order"));

      JsonNode result = call(methods, "order", "{\"code\": \"ABC\", \"size\": \"S\"}");

      assertThat(result.at(TEXT).asString())
          .isEqualTo("/quantity: required property 'quantity' not found");
      assertThat(bean.runs).hasValue(0);
    }

    @Test
    void a_float_argument_beyond_float_range_is_refused() {
      MethodRegistry methods = register(tool("scale"));

      JsonNode beyond = call(methods, "scale", "{\"factor\": 1e39}");
      JsonNode within = call(methods, "scale", "{\"factor\": 1.5}");

      assertThat(beyond.get(IS_ERROR).asBoolean()).isTrue();
      assertThat(beyond.at(TEXT).asString()).startsWith("/factor: must have a maximum value of");
      assertThat(within.at(TEXT).asString()).isEqualTo("scale 1.5");
      assertThat(bean.runs).hasValue(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1e19", "-1e19", "1e300"})
    void a_decimal_far_beyond_long_range_is_a_tool_error(String value) {
      MethodRegistry methods = register(tool("small"));

      JsonNode result = call(methods, "small", "{\"value\": " + value + "}");

      assertThat(result.get(IS_ERROR).asBoolean()).isTrue();
      assertThat(result.at(TEXT).asString()).startsWith("/value: must have a ");
      assertThat(bean.runs).hasValue(0);
    }

    @Test
    void two_to_the_63_written_as_a_decimal_is_refused_for_a_long() {
      MethodRegistry methods = register(tool("large"));

      JsonNode result = call(methods, "large", "{\"value\": 9223372036854775808.0}");

      assertThat(result.get(IS_ERROR).asBoolean()).isTrue();
      assertThat(bean.runs).hasValue(0);
    }

    @ParameterizedTest
    @ValueSource(strings = {"9223372036854775807", "-9223372036854775808"})
    void the_long_limits_are_accepted(String value) {
      MethodRegistry methods = register(tool("large"));

      JsonNode result = call(methods, "large", "{\"value\": " + value + "}");

      assertThat(result.at(TEXT).asString()).isEqualTo("large " + value);
    }

    @Test
    void valid_arguments_run_the_tool() {
      MethodRegistry methods = register(tool("order").withInputSchema(schema(ORDER_SCHEMA)));

      JsonNode result =
          call(methods, "order", "{\"code\": \"ABC\", \"size\": \"M\", \"quantity\": 2}");

      assertThat(result.has(IS_ERROR)).isFalse();
      assertThat(result.at(TEXT).asString()).isEqualTo("ABC M 2");
    }

    @Test
    void violations_are_capped_and_log_safe() {
      MethodRegistry methods = register(tool("tally"));
      ObjectNode counts = json.createObjectNode();
      counts.put("forged\r\nINFO fake line " + "x".repeat(300), "not a number");
      for (int i = 0; i < 24; i++) {
        counts.put("k" + i, "not a number");
      }
      ObjectNode arguments = json.createObjectNode();
      arguments.set("counts", counts);

      JsonNode result = call(methods, "tally", arguments.toString());

      List<String> lines = result.at(TEXT).asString().lines().toList();
      assertThat(lines).hasSize(SchemaValidator.MAX_LINES + 1);
      assertThat(lines.getLast()).isEqualTo("…and 5 more");
      assertThat(lines.getFirst())
          .startsWith("/counts/forged")
          .hasSize(SchemaValidator.MAX_LINE_LENGTH + "...".length())
          .endsWith("...");
      assertThat(lines)
          .allSatisfy(line -> assertThat(line).doesNotContain("\r").doesNotContain("\n"));
      assertThat(bean.runs).hasValue(0);
    }

    @Test
    void header_mismatch_is_checked_before_the_schema() {
      MethodRegistry methods = register(tool("limited"));

      // The value breaks the schema too, but the header check comes first.
      assertThatThrownBy(() ->
              call(
                  methods,
                  "limited",
                  "{\"limit\": \"seven\"}",
                  CTX.withParamHeaders(Map.of("limit", "7"))))
          .isInstanceOfSatisfying(
              JsonRpcException.ProtocolError.class,
              e -> assertThat(e.code()).isEqualTo(ErrorCodes.HEADER_MISMATCH));
      assertThat(bean.runs).hasValue(0);
    }

    @Test
    void validate_input_false_skips_validation() {
      MethodRegistry methods =
          register(
              new ToolResultMapper(json),
              new ToolHandlers.Options(null, false, AppViews.none()),
              tool("order").withInputSchema(schema(ORDER_SCHEMA)));

      JsonNode result =
          call(methods, "order", "{\"code\": \"abc\", \"size\": \"XL\", \"quantity\": 99}");

      assertThat(result.has(IS_ERROR)).isFalse();
      assertThat(result.at(TEXT).asString()).isEqualTo("abc XL 99");
      assertThat(bean.runs).hasValue(1);
    }
  }

  @Nested
  class Schemas_fail_startup {

    @Test
    void an_invalid_schema_fails_startup_naming_the_tool() {
      RegisteredTool broken =
          tool("order").withInputSchema(schema(ORDER_SCHEMA.replace("^[A-Z]{3}$", "^[A-Z{3}$")));

      assertThatThrownBy(() -> register(broken))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("Tool 'order'")
          .hasMessageContaining("input schema")
          .hasMessageContaining("^[A-Z{3}$");
    }

    @Test
    void a_missing_local_definition_fails_startup_naming_the_tool() {
      RegisteredTool broken =
          tool("order")
              .withInputSchema(
                  schema(
                      ORDER_SCHEMA.replace(
                          "{\"type\": \"integer\", \"maximum\": 10}",
                          "{\"$ref\": \"#/$defs/missing\"}")));

      assertThatThrownBy(() -> register(broken))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("Tool 'order'");
    }

    @Test
    void remote_refs_are_never_fetched() throws IOException {
      AtomicInteger hits = new AtomicInteger();
      HttpServer server =
          HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
      server.createContext(
          "/",
          exchange -> {
            hits.incrementAndGet();
            byte[] body = "{\"type\": \"integer\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
          });
      server.start();
      try {
        String local = "http://127.0.0.1:" + server.getAddress().getPort() + "/s.json";
        for (String ref : List.of("https://evil.example/s.json", local)) {
          RegisteredTool remote =
              tool("order")
                  .withInputSchema(
                      schema(
                          ORDER_SCHEMA.replace(
                              "{\"type\": \"integer\", \"maximum\": 10}",
                              "{\"$ref\": \"" + ref + "\"}")));

          assertThatThrownBy(() -> register(remote))
              .isInstanceOf(IllegalStateException.class)
              .hasMessageContaining("Tool 'order'");
        }
      } finally {
        server.stop(0);
      }
      assertThat(hits).hasValue(0);
    }

    @Test
    void an_invalid_output_schema_fails_startup_when_output_is_validated() {
      RegisteredTool sum = tool("sum");
      RegisteredTool broken =
          new RegisteredTool(
              sum.signature(),
              sum.inputSchema(),
              schema("{\"type\": \"object\", \"pattern\": \"(\"}"),
              sum.invoker(),
              null);

      ToolResultMapper mapper = new ToolResultMapper(json, true);
      ToolHandlers.Options options = new ToolHandlers.Options(null, true, AppViews.none());

      assertThatThrownBy(() -> register(mapper, options, broken))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("Tool 'sum'")
          .hasMessageContaining("output schema");
    }
  }

  @Nested
  class Output_validation {

    /** The sum tool, advertising an output schema its result of 99 breaks. */
    private RegisteredTool capped() {
      RegisteredTool sum = tool("sum");
      return new RegisteredTool(
          sum.signature(),
          sum.inputSchema(),
          schema(
              """
              {"type": "object",
               "properties": {"total": {"type": "integer", "maximum": 10}},
               "required": ["total"]}
              """),
          new HandlerInvoker(sum.signature().handler(), bean, json),
          null);
    }

    @Test
    void output_validation_flags_a_mismatched_result() {
      MethodRegistry methods =
          register(
              new ToolResultMapper(json, true),
              new ToolHandlers.Options(null, true, AppViews.none()),
              capped());

      JsonNode result = call(methods, "sum", "{\"total\": 99}");

      assertThat(result.get(IS_ERROR).asBoolean()).isTrue();
      assertThat(result.at(TEXT).asString())
          .isEqualTo("Tool result does not match its output schema");
      assertThat(result.has("structuredContent")).isFalse();
      assertThat(logs.list)
          .filteredOn(event -> event.getLevel() == Level.WARN)
          .singleElement()
          .satisfies(event ->
              assertThat(event.getFormattedMessage())
                  .contains("Tool 'sum'")
                  .contains("/total: must have a maximum value of 10"));
    }

    @Test
    void a_tool_result_breaking_its_schema_is_an_error() {
      RegisteredTool typed = tool("typedSum");
      RegisteredTool capped =
          new RegisteredTool(
              typed.signature(),
              typed.inputSchema(),
              schema(
                  """
                  {"type": "object",
                   "properties": {"total": {"type": "integer", "maximum": 10}},
                   "required": ["total"]}
                  """),
              typed.invoker(),
              null);
      MethodRegistry methods =
          register(
              new ToolResultMapper(json, true),
              new ToolHandlers.Options(null, true, AppViews.none()),
              capped);

      JsonNode broken = call(methods, "typed_sum", "{\"total\": 99}");
      JsonNode fine = call(methods, "typed_sum", "{\"total\": 3}");

      assertThat(broken.get(IS_ERROR).asBoolean()).isTrue();
      assertThat(broken.at(TEXT).asString())
          .isEqualTo("Tool result does not match its output schema");
      assertThat(fine.has(IS_ERROR)).isFalse();
      assertThat(fine.at(TEXT).asString()).isEqualTo("Total 3");
      assertThat(fine.at("/structuredContent/total").asInt()).isEqualTo(3);
    }

    @Test
    void a_tool_result_advertises_and_passes_its_generated_schema() {
      RegisteredTool typed = tool("typedSum");
      MethodRegistry methods =
          register(
              new ToolResultMapper(json, true),
              new ToolHandlers.Options(null, true, AppViews.none()),
              typed);

      JsonNode result = call(methods, "typed_sum", "{\"total\": 99}");

      assertThat(typed.outputSchema()).isEqualTo(tool("sum").outputSchema());
      assertThat(result.has(IS_ERROR)).isFalse();
    }

    @Test
    void a_matching_result_passes_output_validation() {
      MethodRegistry methods =
          register(
              new ToolResultMapper(json, true),
              new ToolHandlers.Options(null, true, AppViews.none()),
              capped());

      JsonNode result = call(methods, "sum", "{\"total\": 3}");

      assertThat(result.has(IS_ERROR)).isFalse();
      assertThat(result.at("/structuredContent/total").asInt()).isEqualTo(3);
    }

    @Test
    void a_generated_output_schema_passes_its_own_result() {
      MethodRegistry methods =
          register(
              new ToolResultMapper(json, true),
              new ToolHandlers.Options(null, true, AppViews.none()),
              tool("sum"));

      JsonNode result = call(methods, "sum", "{\"total\": 99}");

      assertThat(result.at("/structuredContent/total").asInt()).isEqualTo(99);
    }

    private static final String CAPPED =
        """
        {"type": "object",
         "properties": {"total": {"type": "integer", "maximum": 10}},
         "required": ["total"]}
        """;

    @Test
    void a_custom_output_schema_on_a_call_tool_result_is_validated() {
      MethodRegistry methods =
          register(
              new ToolResultMapper(json, true),
              new ToolHandlers.Options(null, true, AppViews.none()),
              tool("rawSum").withOutputSchema(schema(CAPPED)));

      JsonNode broken = call(methods, "raw_sum", "{\"total\": 99}");
      JsonNode fine = call(methods, "raw_sum", "{\"total\": 3}");

      assertThat(broken.get(IS_ERROR).asBoolean()).isTrue();
      assertThat(broken.at(TEXT).asString())
          .isEqualTo("Tool result does not match its output schema");
      assertThat(fine.has(IS_ERROR)).isFalse();
      assertThat(fine.at("/structuredContent/total").asInt()).isEqualTo(3);
    }

    @Test
    void a_result_without_structured_content_breaks_a_declared_output_schema() {
      MethodRegistry methods =
          register(
              new ToolResultMapper(json, true),
              new ToolHandlers.Options(null, true, AppViews.none()),
              tool("rawText").withOutputSchema(schema(CAPPED)));

      JsonNode result = call(methods, "raw_text", "{}");

      assertThat(result.get(IS_ERROR).asBoolean()).isTrue();
      assertThat(result.at(TEXT).asString())
          .isEqualTo("Tool result does not match its output schema");
      assertThat(logs.list)
          .filteredOn(event -> event.getLevel() == Level.WARN)
          .singleElement()
          .satisfies(event ->
              assertThat(event.getFormattedMessage())
                  .contains("Tool 'raw_text'")
                  .contains("no structuredContent"));
    }

    @Test
    void an_error_result_is_sent_as_the_tool_built_it_and_not_checked_against_the_schema() {
      MethodRegistry methods =
          register(
              new ToolResultMapper(json, true),
              new ToolHandlers.Options(null, true, AppViews.none()),
              tool("rawRefusal").withOutputSchema(schema(CAPPED)));

      JsonNode result = call(methods, "raw_refusal", "{}");

      assertThat(result.get(IS_ERROR).asBoolean()).isTrue();
      assertThat(result.at(TEXT).asString()).isEqualTo("Out of stock");
      assertThat(logs.list).noneMatch(event -> event.getLevel() == Level.WARN);
    }

    @Test
    void output_validation_is_off_by_default() {
      ToolResultMapper mapper = new ToolResultMapper(json);
      MethodRegistry methods =
          register(mapper, new ToolHandlers.Options(null, true, AppViews.none()), capped());

      JsonNode result = call(methods, "sum", "{\"total\": 99}");

      assertThat(mapper.validatesOutput()).isFalse();
      assertThat(result.has(IS_ERROR)).isFalse();
      assertThat(result.at("/structuredContent/total").asInt()).isEqualTo(99);
      assertThat(logs.list).noneMatch(event -> event.getLevel() == Level.WARN);
    }
  }
}
