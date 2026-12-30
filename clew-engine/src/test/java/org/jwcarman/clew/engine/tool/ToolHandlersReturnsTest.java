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
import static org.jwcarman.clew.engine.Received.asReceived;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.networknt.schema.InputFormat;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.jwcarman.clew.api.ClewClaims;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.ToolResult;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.RecordingSink;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.TestEngines;
import org.jwcarman.clew.engine.TestReplays;
import org.jwcarman.clew.engine.apps.AppViews;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.handler.ExceptionTranslators;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcRequest;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResult;
import org.jwcarman.clew.model.SpecSchema;
import org.jwcarman.clew.model.content.ContentBlock;
import org.jwcarman.clew.model.content.ImageContent;
import org.jwcarman.clew.model.content.TextContent;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.jwcarman.clew.model.tool.CallToolResult;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/** What each kind of return value becomes on the wire, end to end through tools/call. */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ToolHandlersReturnsTest {

  private static final RequestContext CTX =
      RequestContext.of(
          new RequestMeta(ProtocolVersion.CURRENT, JsonNodeFactory.instance.objectNode(), null));

  private static final String GENERIC_FAILURE = "Tool execution failed";

  record Sum(int total) {}

  record Reading(double t) {}

  public static class Tools {

    @ClewTool(description = "Caller")
    public ClewIdentity caller() {
      return new ClewIdentity(
          "https://kc/realms/a",
          "u1",
          ClewClaims.of(
              Map.of("groups", List.of("a", "b"), "level", 5_000_000_000L, "whole", 2.0)));
    }

    @ClewTool(description = "Scalar")
    public int scalar() {
      return 42;
    }

    @ClewTool(description = "Typed scalar")
    public ToolResult<String> typedScalar() {
      return ToolResult.of("hello").withMeta(Map.of("k", 1));
    }

    @ClewTool(description = "Nothing at all")
    public void nothingAtAll() {
      // returns nothing
    }

    @ClewTool(description = "Nan")
    public double nan() {
      return Double.NaN;
    }

    @ClewTool(description = "Hot")
    public Reading hot() {
      return new Reading(Double.POSITIVE_INFINITY);
    }

    @ClewTool(description = "Cold floats")
    public ToolResult<List<Float>> coldFloats() {
      return ToolResult.of(List.of(1.5f, Float.NEGATIVE_INFINITY)).withText("Cold.");
    }

    @ClewTool(description = "Raw nan")
    public CallToolResult rawNan() {
      return CallToolResult.of(TextContent.of("x")).withStructuredContent(Map.of("t", Double.NaN));
    }

    final AtomicBoolean closed = new AtomicBoolean();

    @ClewTool(description = "Sums")
    public Stream<Sum> sums() {
      return Stream.of(new Sum(1), new Sum(2)).onClose(() -> closed.set(true));
    }

    @ClewTool(description = "Sum list")
    public List<Sum> sumList() {
      return List.of();
    }

    @ClewTool(description = "Failing sums")
    public Stream<Sum> failingSums() {
      return Stream.of(1)
          .<Sum>map(i -> {
            throw new IllegalStateException("cursor lost");
          })
          .onClose(() -> closed.set(true));
    }

    @ClewTool(description = "Streamed blocks")
    public Stream<ContentBlock> streamedBlocks() {
      return Stream.of(TextContent.of("s1"), TextContent.of("s2"));
    }

    @ClewTool(description = "Streamed holes")
    public Stream<TextContent> streamedHoles() {
      return Stream.of(TextContent.of("a"), null);
    }

    @ClewTool(description = "Blocks")
    public List<ContentBlock> blocks() {
      return List.of(TextContent.of("a"), ImageContent.of("AAAA", "image/png"));
    }

    @ClewTool(description = "Texts")
    public List<TextContent> texts() {
      return List.of();
    }

    @ClewTool(description = "Block array")
    public ContentBlock[] blockArray() {
      return new ContentBlock[] {TextContent.of("x"), TextContent.of("y")};
    }

    @ClewTool(description = "Holes")
    public List<ContentBlock> holes() {
      return Arrays.asList(TextContent.of("a"), null);
    }

    @ClewTool(description = "Gaps")
    public List<String> gaps() {
      return Arrays.asList("a", null);
    }

    @ClewTool(description = "Untyped blocks")
    public Object untypedBlocks() {
      return List.of(TextContent.of("a"), TextContent.of("b"));
    }

    @ClewTool(description = "Untyped mixed")
    public Object untypedMixed() {
      return List.of(TextContent.of("a"), 1);
    }

    @ClewTool(description = "Objects")
    public List<Object> objects() {
      return List.of(TextContent.of("a"));
    }

    @ClewTool(description = "Builder")
    public StringBuilder builder() {
      return new StringBuilder("sb");
    }

    @ClewTool(description = "Untyped buffer")
    public Object untypedBuffer() {
      return new StringBuffer("buf");
    }

    @ClewTool(description = "Custom text")
    public Object customText() {
      return "hi";
    }

    @ClewTool(description = "Custom block")
    public Object customBlock() {
      return TextContent.of("a");
    }

    @ClewTool(description = "Custom blocks")
    public Object customBlocks() {
      return List.of(TextContent.of("a"), TextContent.of("b"));
    }

    @ClewTool(description = "Serializable text")
    public Serializable serializableText() {
      return "hi";
    }
  }

  private final JsonMapper json = JsonMapper.builder().build();
  private final Tools bean = new Tools();
  private final MethodRegistry methods = new MethodRegistry();
  private final ClewEngine engine = TestEngines.engine(methods);
  private final Logger handlerLogger = (Logger) LoggerFactory.getLogger(ToolHandlers.class);
  private final Logger mapperLogger = (Logger) LoggerFactory.getLogger(ToolResultMapper.class);
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
  private Level originalLevel;
  private boolean originalAdditive;
  private boolean originalMapperAdditive;
  private RecordingSink sink = new RecordingSink();

  @BeforeEach
  void register_tools() {
    ToolSchemaGenerator schemas = new ToolSchemaGenerator(json);
    ToolRegistry tools = new ToolRegistry();
    Arrays.stream(Tools.class.getDeclaredMethods())
        .filter(m -> m.isAnnotationPresent(ClewTool.class))
        .map(m -> RegisteredTool.of(ToolSignature.of(m, Tools.class), schemas, bean, json, false))
        .map(this::withCustomOutputSchema)
        .forEach(tools::register);
    ExceptionTranslators none = new ExceptionTranslators(List.of());
    new ToolHandlers(
            tools,
            new ToolResultMapper(json),
            none,
            new HandlerFailures(none, json, json),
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
    originalMapperAdditive = mapperLogger.isAdditive();
    mapperLogger.setAdditive(false);
    mapperLogger.addAppender(logs);
  }

  @AfterEach
  void detach_log_appender() {
    handlerLogger.detachAppender(logs);
    mapperLogger.detachAppender(logs);
    mapperLogger.setAdditive(originalMapperAdditive);
    handlerLogger.setLevel(originalLevel);
    handlerLogger.setAdditive(originalAdditive);
    logs.stop();
  }

  /** Tools whose output schema is supplied by hand, as {@code @ClewTool(outputSchema)} does. */
  private static final Map<String, String> CUSTOM_OUTPUT_SCHEMAS =
      Map.of(
          "custom_text", "{\"type\":\"string\"}",
          "custom_block", "{\"type\":\"object\"}",
          "custom_blocks", "{\"type\":\"array\"}");

  private RegisteredTool withCustomOutputSchema(RegisteredTool tool) {
    String schema = CUSTOM_OUTPUT_SCHEMAS.get(tool.signature().name());
    return schema == null ? tool : tool.withOutputSchema((ObjectNode) json.readTree(schema));
  }

  private JsonNode send(String method, String params) {
    sink = new RecordingSink();
    engine.handle(
        new JsonRpcRequest(json.getNodeFactory().numberNode(7), method, json.readTree(params)),
        CTX,
        sink);
    assertThat(sink.responses()).hasSize(1);
    return asReceived(((JsonRpcResult) sink.responses().get(0)).result());
  }

  private JsonNode call(String name) {
    return send("tools/call", "{\"name\":\"" + name + "\"}");
  }

  private JsonNode listed(String name) {
    for (JsonNode tool : send("tools/list", "{}").get("tools")) {
      if (tool.get("name").asString().equals(name)) {
        return tool;
      }
    }
    throw new AssertionError("no tool " + name);
  }

  private List<ILoggingEvent> warnings() {
    return logs.list.stream().filter(e -> e.getLevel() == Level.WARN).toList();
  }

  private static List<String> texts(JsonNode result) {
    List<String> texts = new ArrayList<>();
    result.get("content").forEach(block -> texts.add(block.path("text").asString()));
    return texts;
  }

  @Nested
  class Caller_identities {

    @Test
    void the_schema_describes_the_claims_as_an_object() {
      assertThat(listed("caller").get("outputSchema"))
          .isEqualTo(
              json.readTree(
                  """
                  {
                    "type": "object",
                    "properties": {
                      "anonymous": {"type": "boolean"},
                      "claims": {"type": "object"},
                      "issuer": {"type": "string"},
                      "subject": {"type": "string"}
                    },
                    "required": ["anonymous", "claims", "issuer", "subject"]
                  }
                  """));
    }

    @Test
    void the_claims_are_sent_as_an_object() {
      assertThat(call("caller").get("structuredContent"))
          .isEqualTo(
              json.readTree(
                  """
                  {
                    "issuer": "https://kc/realms/a",
                    "subject": "u1",
                    "claims": {"groups": ["a", "b"], "level": 5000000000, "whole": 2.0},
                    "anonymous": false
                  }
                  """));
    }
  }

  @Nested
  class Content_block_collections {

    @Test
    void a_list_of_blocks_is_the_content_in_order_with_no_structured_content() {
      JsonNode result = call("blocks");

      assertThat(result.get("content")).hasSize(2);
      assertThat(result.at("/content/0/type").asString()).isEqualTo("text");
      assertThat(result.at("/content/0/text").asString()).isEqualTo("a");
      assertThat(result.at("/content/1/type").asString()).isEqualTo("image");
      assertThat(result.at("/content/1/mimeType").asString()).isEqualTo("image/png");
      assertThat(result.has("structuredContent")).isFalse();
      assertThat(result.has("isError")).isFalse();
    }

    @Test
    void a_list_of_blocks_advertises_no_output_schema() {
      assertThat(listed("blocks").has("outputSchema")).isFalse();
      assertThat(listed("texts").has("outputSchema")).isFalse();
      assertThat(listed("block_array").has("outputSchema")).isFalse();
    }

    @Test
    void an_empty_list_of_blocks_is_empty_content() {
      JsonNode result = call("texts");

      assertThat(result.get("content")).isEmpty();
      assertThat(result.has("structuredContent")).isFalse();
    }

    @Test
    void an_array_of_blocks_is_the_content_in_order() {
      assertThat(texts(call("block_array"))).containsExactly("x", "y");
    }

    @Test
    void a_null_block_is_a_generic_tool_error_and_a_warning() {
      JsonNode result = call("holes");

      assertThat(result.get("isError").asBoolean()).isTrue();
      assertThat(texts(result)).containsExactly(GENERIC_FAILURE);
      assertThat(warnings())
          .singleElement()
          .satisfies(event ->
              assertThat(event.getFormattedMessage())
                  .contains("'holes'")
                  .contains("null content block"));
    }

    @Test
    void a_list_of_values_holding_a_null_is_structured_content_with_the_null() {
      JsonNode result = call("gaps");

      assertThat(result.has("isError")).isFalse();
      assertThat(result.get("structuredContent")).isEqualTo(json.readTree("[\"a\",null]"));
    }

    @Test
    void an_object_returning_only_blocks_is_the_content() {
      JsonNode result = call("untyped_blocks");

      assertThat(texts(result)).containsExactly("a", "b");
      assertThat(result.has("structuredContent")).isFalse();
    }

    @Test
    void an_object_returning_blocks_mixed_with_other_values_is_structured_content() {
      JsonNode result = call("untyped_mixed");

      assertThat(result.get("structuredContent").isArray()).isTrue();
      assertThat(result.at("/structuredContent/1").asInt()).isEqualTo(1);
    }

    @Test
    void a_list_with_an_output_schema_stays_structured_content_even_when_it_holds_only_blocks() {
      JsonNode result = call("objects");

      assertThat(listed("objects").at("/outputSchema/type").asString()).isEqualTo("array");
      assertThat(result.get("structuredContent").isArray()).isTrue();
    }
  }

  @Nested
  class Streams {

    @Test
    void a_stream_is_sent_as_an_array_and_closed() {
      JsonNode result = call("sums");

      assertThat(result.get("structuredContent"))
          .isEqualTo(json.readTree("[{\"total\":1},{\"total\":2}]"));
      assertThat(bean.closed).isTrue();
    }

    @Test
    void a_stream_advertises_the_schema_of_a_list() {
      assertThat(listed("sums").get("outputSchema"))
          .isEqualTo(listed("sum_list").get("outputSchema"));
    }

    @Test
    void a_stream_that_fails_while_draining_is_a_generic_tool_error_and_is_closed() {
      JsonNode result = call("failing_sums");

      assertThat(result.get("isError").asBoolean()).isTrue();
      assertThat(texts(result)).containsExactly(GENERIC_FAILURE);
      assertThat(warnings())
          .singleElement()
          .satisfies(event -> assertThat(event.getFormattedMessage()).contains("'failing_sums'"));
      assertThat(bean.closed).isTrue();
    }

    @Test
    void a_stream_of_blocks_is_the_content() {
      JsonNode result = call("streamed_blocks");

      assertThat(texts(result)).containsExactly("s1", "s2");
      assertThat(result.has("structuredContent")).isFalse();
      assertThat(listed("streamed_blocks").has("outputSchema")).isFalse();
    }

    @Test
    void a_stream_of_blocks_holding_null_is_a_generic_tool_error() {
      JsonNode result = call("streamed_holes");

      assertThat(texts(result)).containsExactly(GENERIC_FAILURE);
      assertThat(warnings())
          .singleElement()
          .satisfies(
              event -> assertThat(event.getFormattedMessage()).contains("null content block"));
    }
  }

  @Nested
  class Non_finite_numbers {

    @ParameterizedTest
    @CsvSource({"nan,''", "hot,/t", "cold_floats,/1", "raw_nan,/t"})
    void a_non_finite_number_is_a_generic_tool_error_and_a_warning(String tool, String at) {
      JsonNode result = call(tool);

      assertThat(result.get("isError").asBoolean()).isTrue();
      assertThat(texts(result)).containsExactly(GENERIC_FAILURE);
      assertThat(result.has("structuredContent")).isFalse();
      assertThat(warnings())
          .singleElement()
          .satisfies(event ->
              assertThat(event.getFormattedMessage())
                  .contains("'" + tool + "'")
                  .contains("non-finite number")
                  .contains("at '" + at + "'"));
    }
  }

  @Nested
  class Conformance {

    @ParameterizedTest
    @CsvSource({"scalar", "sum_list", "typed_scalar", "blocks", "sums", "nothing_at_all"})
    void the_result_is_valid_against_the_spec_schema(String tool) {
      JsonNode result = call(tool);

      assertThat(
              SpecSchema.definition("CallToolResult").validate(result.toString(), InputFormat.JSON))
          .isEmpty();
    }

    @Test
    void the_tool_list_is_valid_against_the_spec_schema() {
      assertThat(
              SpecSchema.definition("ListToolsResult")
                  .validate(send("tools/list", "{}").toString(), InputFormat.JSON))
          .isEmpty();
    }
  }

  @Nested
  class Char_sequences {

    @Test
    void a_string_builder_is_one_text_block_with_no_structured_content() {
      JsonNode result = call("builder");

      assertThat(texts(result)).containsExactly("sb");
      assertThat(result.has("structuredContent")).isFalse();
      assertThat(listed("builder").has("outputSchema")).isFalse();
    }

    @Test
    void an_object_returning_a_string_buffer_is_one_text_block() {
      JsonNode result = call("untyped_buffer");

      assertThat(texts(result)).containsExactly("buf");
      assertThat(result.has("structuredContent")).isFalse();
    }
  }

  @Nested
  class Tools_with_an_output_schema {

    @Test
    void an_object_tool_with_a_custom_schema_sends_a_string_as_structured_content() {
      JsonNode result = call("custom_text");

      assertThat(result.get("structuredContent")).isEqualTo(json.readTree("\"hi\""));
      assertThat(texts(result)).containsExactly("\"hi\"");
    }

    @Test
    void an_object_tool_with_a_custom_schema_sends_a_block_as_structured_content() {
      JsonNode result = call("custom_block");

      assertThat(result.get("structuredContent"))
          .isEqualTo(json.readTree("{\"type\":\"text\",\"text\":\"a\"}"));
    }

    @Test
    void an_object_tool_with_a_custom_schema_sends_blocks_as_structured_content() {
      JsonNode result = call("custom_blocks");

      assertThat(result.get("structuredContent").isArray()).isTrue();
      assertThat(result.get("structuredContent")).hasSize(2);
    }

    @Test
    void a_serializable_tool_returning_a_string_sends_structured_content() {
      JsonNode result = call("serializable_text");

      assertThat(listed("serializable_text").has("outputSchema")).isTrue();
      assertThat(result.get("structuredContent")).isEqualTo(json.readTree("\"hi\""));
    }
  }
}
