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
package org.jwcarman.clew.engine.prompt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.jwcarman.clew.engine.Received.asReceived;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.networknt.schema.Error;
import com.networknt.schema.InputFormat;
import io.swagger.v3.oas.annotations.media.Schema;
import java.lang.reflect.Method;
import java.time.LocalDate;
import java.util.AbstractList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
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
import org.jwcarman.clew.api.elicit.ElicitResult;
import org.jwcarman.clew.api.elicit.ElicitResult.Accepted;
import org.jwcarman.clew.api.error.ClewProtocolException;
import org.jwcarman.clew.api.error.ClewToolException;
import org.jwcarman.clew.api.error.ProtocolError;
import org.jwcarman.clew.api.prompt.ClewPrompt;
import org.jwcarman.clew.api.prompt.ClewPromptContext;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.RecordingSink;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.TestEngines;
import org.jwcarman.clew.engine.TestReplays;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.handler.DefaultStringConverter;
import org.jwcarman.clew.engine.handler.ExceptionTranslators;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.handler.StringConverter;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcError;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcRequest;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResult;
import org.jwcarman.clew.model.ResultType;
import org.jwcarman.clew.model.Role;
import org.jwcarman.clew.model.SpecSchema;
import org.jwcarman.clew.model.content.EmbeddedResource;
import org.jwcarman.clew.model.content.TextContent;
import org.jwcarman.clew.model.prompt.GetPromptResult;
import org.jwcarman.clew.model.prompt.PromptMessage;
import org.jwcarman.clew.model.resource.TextResourceContents;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class PromptHandlersTest {

  private static final StringConverter STRINGS = new DefaultStringConverter();
  private static final String HINT = "Throw ClewProtocolException to send a protocol error";

  enum Tone {
    FORMAL,
    CASUAL
  }

  public static class Prompts {
    @ClewPrompt(title = "Greeting", description = "Greets someone")
    public String greeting(
        @Schema(description = "Who to greet") String name,
        @Schema(description = "The tone") Optional<Tone> tone,
        @Schema(description = "The times") @Nullable Integer times) {
      return "Hello, %s (%s, %s)".formatted(name, tone.orElse(Tone.CASUAL), times);
    }

    @ClewPrompt(description = "Embeds a resource")
    public List<PromptMessage> embedded(@Schema(description = "The uri") String uri) {
      return List.of(
          PromptMessage.of(
              Role.USER,
              EmbeddedResource.of(
                  TextResourceContents.of(uri, "content").withMimeType("text/plain"))),
          PromptMessage.of(Role.USER, TextContent.of("Process it.")));
    }

    @ClewPrompt(description = "Whole")
    public GetPromptResult whole() {
      return GetPromptResult.of(PromptMessage.of(Role.ASSISTANT, TextContent.of("as is")))
          .withDescription("its own");
    }

    @ClewPrompt(description = "Contextual")
    public String contextual(
        ClewPromptContext arg0, @Schema(description = "The topic") String topic) {
      return "About " + topic + (arg0 == null ? " without" : " with") + " a context";
    }

    @ClewPrompt(description = "With id")
    public String withId(
        @Schema(description = "The id") UUID id,
        @Schema(description = "The since") Optional<LocalDate> since) {
      return "Item %s since %s".formatted(id, since.map(LocalDate::toString).orElse("ever"));
    }

    @ClewPrompt(description = "Boom")
    public String boom() {
      throw new IllegalStateException("prompt secret");
    }

    @ClewPrompt(description = "Toolish")
    public String toolish() {
      throw new ClewToolException("tool secret");
    }

    @ClewPrompt(description = "Rejects")
    public String rejects() {
      throw new ClewProtocolException(
          ProtocolError.invalidParams("Topic too long").withData(Map.of("max", 10)));
    }

    @ClewPrompt(description = "Missing")
    public String missing() {
      return null;
    }

    @ClewPrompt(description = "Holey")
    public List<PromptMessage> holey() {
      return Arrays.asList(PromptMessage.of(Role.USER, TextContent.of("a")), null);
    }

    @ClewPrompt(description = "Exploding list")
    public List<PromptMessage> explodingList() {
      return new ExplodingList();
    }

    @ClewPrompt(description = "Result without messages")
    public GetPromptResult resultWithoutMessages() {
      return new GetPromptResult(null, ResultType.COMPLETE, null, null);
    }

    @ClewPrompt(description = "Result holding null")
    public GetPromptResult resultHoldingNull() {
      return new GetPromptResult(
          null,
          ResultType.COMPLETE,
          null,
          Arrays.asList(PromptMessage.of(Role.USER, TextContent.of("a")), null));
    }

    @ClewPrompt(description = "Unwritable meta")
    public GetPromptResult unwritableMeta() {
      return GetPromptResult.of(PromptMessage.of(Role.USER, TextContent.of("a")))
          .withMeta(Map.of("bad", new Unwritable()));
    }
  }

  /** A bean the application mapper cannot write: its one property fails when read. */
  public static final class Unwritable {
    public String getValue() {
      throw new IllegalStateException("meta secret");
    }
  }

  /** A list that fails as soon as it is read. */
  static final class ExplodingList extends AbstractList<PromptMessage> {
    @Override
    public PromptMessage get(int index) {
      throw new IllegalStateException("list secret");
    }

    @Override
    public int size() {
      return 1;
    }
  }

  private static final RequestContext CTX =
      RequestContext.of(
          new RequestMeta(ProtocolVersion.CURRENT, JsonNodeFactory.instance.objectNode(), null));

  private final JsonMapper json = JsonMapper.builder().build();
  private final PromptRegistry prompts = new PromptRegistry();
  private final MethodRegistry methods = new MethodRegistry();
  private final ClewEngine engine = TestEngines.engine(methods);
  private final RecordingSink sink = new RecordingSink();
  private final Logger failuresLogger = (Logger) LoggerFactory.getLogger(HandlerFailures.class);
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
  private Level originalLevel;
  private boolean originalAdditive;

  @BeforeEach
  void register_prompts_and_handlers() {
    Prompts bean = new Prompts();
    Arrays.stream(Prompts.class.getDeclaredMethods())
        .filter(m -> m.isAnnotationPresent(ClewPrompt.class))
        .sorted(Comparator.comparing(Method::getName))
        .map(m -> RegisteredPrompt.of(PromptSignature.of(m, Prompts.class, STRINGS), bean, STRINGS))
        .forEach(prompts::register);
    handlers(prompts).registerWith(methods);
    originalLevel = failuresLogger.getLevel();
    originalAdditive = failuresLogger.isAdditive();
    failuresLogger.setLevel(Level.DEBUG);
    failuresLogger.setAdditive(false);
    logs.start();
    failuresLogger.addAppender(logs);
  }

  @AfterEach
  void detach_log_appender() {
    failuresLogger.detachAppender(logs);
    failuresLogger.setLevel(originalLevel);
    failuresLogger.setAdditive(originalAdditive);
    logs.stop();
  }

  private PromptHandlers handlers(PromptRegistry registry) {
    ExceptionTranslators translators = new ExceptionTranslators(List.of());
    return new PromptHandlers(
        registry,
        new PromptResultMapper(json),
        new HandlerFailures(translators, json, json),
        json,
        TestReplays.replay(json));
  }

  private void send(String method, String params) {
    engine.handle(
        new JsonRpcRequest(json.getNodeFactory().numberNode(7), method, json.readTree(params)),
        CTX,
        sink);
  }

  private void get(String params) {
    send("prompts/get", params);
  }

  private JsonNode onlyResult() {
    assertThat(sink.responses()).hasSize(1);
    return asReceived(((JsonRpcResult) sink.responses().get(0)).result());
  }

  private JsonRpcError onlyError() {
    assertThat(sink.responses()).hasSize(1);
    return (JsonRpcError) sink.responses().get(0);
  }

  private List<ILoggingEvent> warnings() {
    return logs.list.stream().filter(e -> e.getLevel() == Level.WARN).toList();
  }

  private static List<Error> validate(String definition, JsonNode node) {
    return SpecSchema.definition(definition).validate(node.toString(), InputFormat.JSON);
  }

  private static String text(JsonNode result, int message) {
    return result.get("messages").get(message).get("content").get("text").asString();
  }

  @Nested
  class Listing {

    @Test
    void list_returns_prompts_validating_against_ListPromptsResult() {
      send("prompts/list", "{}");

      JsonNode result = onlyResult();
      assertThat(validate("ListPromptsResult", result)).isEmpty();
      assertThat(result.get("resultType").asString()).isEqualTo("complete");
      assertThat(result.get("ttlMs").asInt()).isZero();
      assertThat(result.get("cacheScope").asString()).isEqualTo("private");
      assertThat(result.has("nextCursor")).isFalse();
      assertThat(result.get("prompts")).hasSize(14);
      JsonNode greeting = result.get("prompts").get(4);
      assertThat(greeting.get("name").asString()).isEqualTo("greeting");
      assertThat(greeting.get("title").asString()).isEqualTo("Greeting");
      assertThat(greeting.get("description").asString()).isEqualTo("Greets someone");
      assertThat(greeting.get("arguments"))
          .hasToString(
              "[{\"name\":\"name\",\"description\":\"Who to greet\",\"required\":true},"
                  + "{\"name\":\"tone\",\"description\":\"The tone\",\"required\":false},"
                  + "{\"name\":\"times\",\"description\":\"The times\",\"required\":false}]");
    }

    @Test
    void a_context_parameter_is_never_listed_as_an_argument() {
      send("prompts/list", "{}");

      JsonNode contextual = onlyResult().get("prompts").get(1);
      assertThat(contextual.get("name").asString()).isEqualTo("contextual");
      assertThat(contextual.get("arguments"))
          .hasToString("[{\"name\":\"topic\",\"description\":\"The topic\",\"required\":true}]");
    }

    @Test
    void cursor_is_invalid_params() {
      send("prompts/list", "{\"cursor\":\"abc\"}");

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(error.message()).isEqualTo("Invalid cursor");
    }
  }

  @Nested
  class Getting {

    @Test
    void get_binds_arguments_and_validates_against_GetPromptResult() {
      get(
          "{\"name\":\"greeting\",\"arguments\":"
              + "{\"name\":\"Ada\",\"tone\":\"FORMAL\",\"times\":\"3\"}}");

      JsonNode result = onlyResult();
      assertThat(validate("GetPromptResult", result)).isEmpty();
      assertThat(result.get("resultType").asString()).isEqualTo("complete");
      assertThat(result.get("description").asString()).isEqualTo("Greets someone");
      assertThat(result.get("messages").get(0).get("role").asString()).isEqualTo("user");
      assertThat(text(result, 0)).isEqualTo("Hello, Ada (FORMAL, 3)");
    }

    @Test
    void optional_arguments_may_be_left_out() {
      get("{\"name\":\"greeting\",\"arguments\":{\"name\":\"Ada\"}}");

      assertThat(text(onlyResult(), 0)).isEqualTo("Hello, Ada (CASUAL, null)");
    }

    @Test
    void messages_are_sent_as_returned_and_validate() {
      get("{\"name\":\"embedded\",\"arguments\":{\"uri\":\"test://doc\"}}");

      JsonNode result = onlyResult();
      assertThat(validate("GetPromptResult", result)).isEmpty();
      assertThat(result.get("messages").get(0).get("content").get("resource").get("uri").asString())
          .isEqualTo("test://doc");
      assertThat(text(result, 1)).isEqualTo("Process it.");
    }

    @Test
    void a_whole_result_is_sent_as_it_is() {
      get("{\"name\":\"whole\"}");

      JsonNode result = onlyResult();
      assertThat(result.get("description").asString()).isEqualTo("its own");
      assertThat(result.get("messages").get(0).get("role").asString()).isEqualTo("assistant");
    }

    @Test
    void the_context_is_passed_and_never_bound_from_arguments() {
      get("{\"name\":\"contextual\",\"arguments\":{\"topic\":\"tides\",\"arg0\":\"forged\"}}");

      assertThat(text(onlyResult(), 0)).isEqualTo("About tides with a context");
    }

    static Stream<Arguments> non_string_arguments() {
      return Stream.of(
          arguments(named("a_number", "{\"name\":\"Ada\",\"times\":3}"), "times"),
          arguments(named("json_null", "{\"name\":null}"), "name"),
          arguments(named("an_object", "{\"name\":{\"first\":\"Ada\"}}"), "name"),
          arguments(named("an_undeclared_extra", "{\"name\":\"Ada\",\"extra\":true}"), "extra"),
          arguments(named("a_forged_name", "{\"name\":\"Ada\",\"a\\nb\":1}"), "ab"));
    }

    @ParameterizedTest
    @MethodSource("non_string_arguments")
    void a_non_string_argument_is_invalid_params_naming_it(String arguments, String named) {
      get("{\"name\":\"greeting\",\"arguments\":" + arguments + "}");

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(error.message()).isEqualTo("Argument '" + named + "' must be a string");
    }

    @Test
    void extra_argument_is_ignored() {
      get("{\"name\":\"greeting\",\"arguments\":{\"name\":\"Ada\",\"unknown\":\"x\"}}");

      assertThat(text(onlyResult(), 0)).isEqualTo("Hello, Ada (CASUAL, null)");
    }

    @Test
    void missing_required_argument_is_invalid_params_naming_it() {
      get("{\"name\":\"greeting\",\"arguments\":{}}");

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(error.message()).isEqualTo("No value for argument 'name'");
    }

    @Test
    void a_value_that_cannot_be_read_is_invalid_params_naming_it() {
      get("{\"name\":\"greeting\",\"arguments\":{\"name\":\"Ada\",\"tone\":\"LOUD\"}}");

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(error.message()).contains("'tone'");
    }

    @Test
    void arguments_are_converted_from_their_strings() {
      get(
          "{\"name\":\"with_id\",\"arguments\":"
              + "{\"id\":\"123e4567-e89b-12d3-a456-426614174000\",\"since\":\"2026-12-18\"}}");

      assertThat(text(onlyResult(), 0))
          .isEqualTo("Item 123e4567-e89b-12d3-a456-426614174000 since 2026-12-18");
    }

    @Test
    void a_value_that_fails_conversion_is_invalid_params_naming_it_without_the_value() {
      get("{\"name\":\"with_id\",\"arguments\":{\"id\":\"not-a-uuid\"}}");

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(error.message()).isEqualTo("Invalid value for argument 'id'");
      assertThat(error.toString()).doesNotContain("not-a-uuid");
    }

    @Test
    void unknown_prompt_is_invalid_params() {
      get("{\"name\":\"nope\"}");

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(error.message()).isEqualTo("Unknown prompt: nope");
    }

    @Test
    void an_unknown_prompt_name_is_echoed_without_control_characters() {
      get("{\"name\":\"no\\npe\\u0007\"}");

      assertThat(onlyError().message()).isEqualTo("Unknown prompt: nope");
    }

    static Stream<Arguments> malformed_params() {
      return Stream.of(
          arguments(named("a_missing_name", "{\"arguments\":{}}")),
          arguments(named("a_name_that_is_not_a_string", "{\"name\":7}")),
          arguments(named("null_arguments", "{\"name\":\"whole\",\"arguments\":null}")),
          arguments(
              named(
                  "arguments_that_are_not_an_object",
                  "{\"name\":\"greeting\",\"arguments\":[\"Ada\"]}")));
    }

    @ParameterizedTest
    @MethodSource("malformed_params")
    void malformed_params_are_invalid_params(String params) {
      get(params);

      assertThat(onlyError().code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
    }

    @Test
    void params_that_are_not_an_object_are_invalid_params() {
      get("[]");

      assertThat(onlyError().code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
    }
  }

  @Nested
  class Failures {

    @Test
    void runtime_exception_is_internal_error_without_its_message() {
      get("{\"name\":\"boom\"}");

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INTERNAL_ERROR);
      assertThat(error.message()).isEqualTo("Internal error");
      assertThat(error.toString()).doesNotContain("prompt secret");
      assertThat(warnings())
          .singleElement()
          .satisfies(event ->
              assertThat(event.getFormattedMessage())
                  .contains("prompt 'boom'")
                  .doesNotContain(HINT));
    }

    @Test
    void clew_tool_exception_is_internal_error_with_hint() {
      get("{\"name\":\"toolish\"}");

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INTERNAL_ERROR);
      assertThat(error.toString()).doesNotContain("tool secret");
      assertThat(warnings())
          .singleElement()
          .satisfies(event ->
              assertThat(event.getFormattedMessage()).contains("prompt 'toolish'").contains(HINT));
    }

    @Test
    void a_protocol_exception_is_sent_to_the_client() {
      get("{\"name\":\"rejects\"}");

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(error.message()).isEqualTo("Topic too long");
      assertThat(error.data().get("max").asInt()).isEqualTo(10);
      assertThat(warnings()).isEmpty();
    }

    @Test
    void a_null_result_is_internal_error_and_a_warning() {
      get("{\"name\":\"missing\"}");

      assertThat(onlyError().code()).isEqualTo(ErrorCodes.INTERNAL_ERROR);
      assertThat(warnings())
          .singleElement()
          .satisfies(event ->
              assertThat(event.getFormattedMessage())
                  .contains("prompt 'missing'")
                  .contains("returned null"));
    }
  }

  @Nested
  class Rendering {

    @Test
    void a_null_message_is_the_prompts_failure_and_a_warning() {
      get("{\"name\":\"holey\"}");

      assertThat(onlyError().code()).isEqualTo(ErrorCodes.INTERNAL_ERROR);
      assertThat(warnings())
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getLoggerName()).isEqualTo(HandlerFailures.class.getName());
            assertThat(event.getFormattedMessage())
                .contains("prompt 'holey'")
                .contains("null message");
          });
    }

    @Test
    void a_list_that_fails_while_read_is_the_prompts_failure_and_a_warning() {
      get("{\"name\":\"exploding_list\"}");

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INTERNAL_ERROR);
      assertThat(error.toString()).doesNotContain("list secret");
      assertThat(warnings())
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getLoggerName()).isEqualTo(HandlerFailures.class.getName());
            assertThat(event.getFormattedMessage()).contains("prompt 'exploding_list'");
          });
    }

    @Test
    void a_result_without_messages_is_the_prompts_failure_and_a_warning() {
      get("{\"name\":\"result_without_messages\"}");

      assertThat(onlyError().code()).isEqualTo(ErrorCodes.INTERNAL_ERROR);
      assertThat(warnings())
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getLoggerName()).isEqualTo(HandlerFailures.class.getName());
            assertThat(event.getFormattedMessage())
                .contains("prompt 'result_without_messages'")
                .contains("null messages");
          });
    }

    @Test
    void a_result_holding_a_null_message_is_the_prompts_failure_and_a_warning() {
      get("{\"name\":\"result_holding_null\"}");

      assertThat(onlyError().code()).isEqualTo(ErrorCodes.INTERNAL_ERROR);
      assertThat(warnings())
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getLoggerName()).isEqualTo(HandlerFailures.class.getName());
            assertThat(event.getFormattedMessage())
                .contains("prompt 'result_holding_null'")
                .contains("null message");
          });
    }

    @Test
    void a_meta_value_the_application_mapper_cannot_write_is_internal_error_and_a_warning() {
      get("{\"name\":\"unwritable_meta\"}");

      assertThat(onlyError().code()).isEqualTo(ErrorCodes.INTERNAL_ERROR);
      assertThat(warnings())
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getLoggerName()).isEqualTo(HandlerFailures.class.getName());
            assertThat(event.getFormattedMessage())
                .contains("prompt 'unwritable_meta'")
                .contains("could not be written");
            assertThat(event.getThrowableProxy()).isNotNull();
          });
    }
  }

  @Nested
  class Registration {

    @Test
    void empty_registry_registers_no_methods() {
      MethodRegistry empty = new MethodRegistry();

      handlers(new PromptRegistry()).registerWith(empty);

      assertThat(empty.find("prompts/list")).isEmpty();
      assertThat(empty.find("prompts/get")).isEmpty();
    }

    @Test
    void prompts_methods_on_an_empty_server_are_method_not_found() {
      MethodRegistry empty = new MethodRegistry();
      handlers(new PromptRegistry()).registerWith(empty);
      RecordingSink recorded = new RecordingSink();

      TestEngines.engine(empty)
          .handle(
              new JsonRpcRequest(
                  json.getNodeFactory().numberNode(1), "prompts/list", json.readTree("{}")),
              CTX,
              recorded);

      assertThat(((JsonRpcError) recorded.responses().get(0)).code())
          .isEqualTo(ErrorCodes.METHOD_NOT_FOUND);
    }
  }

  record Context(String context) {}

  /** Counts the runs of {@code swallowing}, which names its step after the run. */
  private static final AtomicInteger RUNS = new AtomicInteger();

  /** Prompts that ask the user a question. */
  public static class AskingPrompts {

    /**
     * Records a step named after its run, so every retry diverges, then asks. It catches whatever
     * the round throws, and then returns or, with {@code outcome} "throw", throws its own failure.
     */
    @ClewPrompt(description = "Swallowing")
    public String swallowing(
        ClewPromptContext ctx, @Schema(description = "The outcome") String outcome) {
      try {
        ctx.step("step-" + RUNS.getAndIncrement(), String.class, () -> "v");
        ctx.elicit("user_context", "More?", Context.class);
      } catch (RuntimeException e) {
        if ("throw".equals(outcome)) {
          throw new IllegalStateException("the prompt's own failure", e);
        }
        return "swallowed";
      }
      return "done";
    }

    @ClewPrompt(description = "Asks for context")
    public String ask(ClewPromptContext ctx) {
      return answer(
          ctx.elicit("user_context", "What context should the prompt use?", Context.class));
    }

    @ClewPrompt(description = "Ask about")
    public String askAbout(ClewPromptContext ctx, @Schema(description = "The topic") String topic) {
      return topic + ": " + answer(ctx.elicit("user_context", "More?", Context.class));
    }

    private static String answer(ElicitResult<Context> result) {
      return result instanceof Accepted<Context> accepted
          ? "Context " + accepted.value().context()
          : "No context";
    }
  }

  @Nested
  class Replay_of_prompts_get {

    private static final String ADA =
        "{\"user_context\":{\"action\":\"accept\",\"content\":{\"context\":\"billing\"}}}";

    private final MethodRegistry own = new MethodRegistry();
    private final ClewEngine ownEngine = TestEngines.engine(own);

    @BeforeEach
    void register_asking_prompts() {
      RUNS.set(0);
      PromptRegistry registry = new PromptRegistry();
      AskingPrompts bean = new AskingPrompts();
      Arrays.stream(AskingPrompts.class.getDeclaredMethods())
          .filter(m -> m.isAnnotationPresent(ClewPrompt.class))
          .forEach(m ->
              registry.register(
                  RegisteredPrompt.of(
                      PromptSignature.of(m, AskingPrompts.class, STRINGS), bean, STRINGS)));
      handlers(registry).registerWith(own);
    }

    private RequestContext elicitingClient() {
      return RequestContext.of(
          new RequestMeta(
              ProtocolVersion.CURRENT, (ObjectNode) json.readTree("{\"elicitation\":{}}"), null));
    }

    private void getAs(String params) {
      ownEngine.handle(
          new JsonRpcRequest(
              json.getNodeFactory().numberNode(7), "prompts/get", json.readTree(params)),
          elicitingClient(),
          sink);
    }

    private String firstState(String params) {
      getAs(params);
      String state = onlyResult().get("requestState").stringValue();
      sink.responses().clear();
      return state;
    }

    @Test
    void prompt_elicit_returns_input_required() {
      getAs("{\"name\":\"ask\"}");

      JsonNode result = onlyResult();
      assertThat(result.get("resultType").stringValue()).isEqualTo("input_required");
      JsonNode request = result.get("inputRequests").get("user_context");
      assertThat(request.get("method").stringValue()).isEqualTo("elicitation/create");
      assertThat(request.at("/params/message").stringValue())
          .isEqualTo("What context should the prompt use?");
      assertThat(request.at("/params/requestedSchema/properties/context/type").stringValue())
          .isEqualTo("string");
      assertThat(request.at("/params/requestedSchema/required").get(0).stringValue())
          .isEqualTo("context");
      assertThat(result.get("requestState").isString()).isTrue();
    }

    @Test
    void prompt_retry_without_arguments_matches_original_without_arguments() {
      String state = firstState("{\"name\":\"ask\"}");

      getAs(
          "{\"name\":\"ask\",\"requestState\":\"%s\",\"inputResponses\":%s}".formatted(state, ADA));

      assertThat(onlyResult().get("resultType").stringValue()).isEqualTo("complete");
    }

    @Test
    void prompt_retry_with_empty_arguments_matches_original_without_arguments() {
      String state = firstState("{\"name\":\"ask\"}");

      getAs(
          "{\"name\":\"ask\",\"arguments\":{},\"requestState\":\"%s\",\"inputResponses\":%s}"
              .formatted(state, ADA));

      assertThat(text(onlyResult(), 0)).isEqualTo("Context billing");
    }

    @Test
    void prompt_retry_without_arguments_matches_original_with_empty_arguments() {
      String state = firstState("{\"name\":\"ask\",\"arguments\":{}}");

      getAs(
          "{\"name\":\"ask\",\"requestState\":\"%s\",\"inputResponses\":%s}".formatted(state, ADA));

      assertThat(text(onlyResult(), 0)).isEqualTo("Context billing");
    }

    private String swallowing(String outcome, String state) {
      return "{\"name\":\"swallowing\",\"arguments\":{\"outcome\":\"%s\"}%s}"
          .formatted(
              outcome,
              state == null
                  ? ""
                  : ",\"requestState\":\"%s\",\"inputResponses\":%s".formatted(state, ADA));
    }

    @Test
    void a_swallowed_suspension_still_returns_input_required() {
      getAs(swallowing("return", null));

      assertThat(onlyResult().get("resultType").stringValue()).isEqualTo("input_required");
    }

    @Test
    void a_swallowed_suspension_then_the_prompts_own_failure_still_returns_input_required() {
      getAs(swallowing("throw", null));

      assertThat(onlyResult().get("resultType").stringValue()).isEqualTo("input_required");
      assertThat(warnings()).isEmpty();
    }

    @Test
    void a_swallowed_divergence_is_still_invalid_params() {
      String state = firstState(swallowing("return", null));

      getAs(swallowing("return", state));

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(error.message())
          .isEqualTo(
              "Replay diverged at journal entry 0: expected step 'step-0', reached step 'step-1'");
    }

    @Test
    void the_rounds_recorded_divergence_wins_over_the_prompts_own_failure() {
      String state = firstState(swallowing("throw", null));

      getAs(swallowing("throw", state));

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(error.message()).startsWith("Replay diverged at journal entry 0");
      assertThat(warnings()).isEmpty();
    }

    @Test
    void prompt_retry_returns_get_prompt_result_with_messages() {
      String state = firstState("{\"name\":\"ask_about\",\"arguments\":{\"topic\":\"tax\"}}");

      getAs(
          "{\"name\":\"ask_about\",\"arguments\":{\"topic\":\"tax\"},\"requestState\":\"%s\",\"inputResponses\":%s}"
              .formatted(state, ADA));

      JsonNode result = onlyResult();
      assertThat(validate("GetPromptResult", result)).isEmpty();
      assertThat(text(result, 0)).isEqualTo("tax: Context billing");
    }

    @Test
    void prompts_list_never_returns_input_required() {
      ownEngine.handle(
          new JsonRpcRequest(
              json.getNodeFactory().numberNode(7), "prompts/list", json.readTree("{}")),
          elicitingClient(),
          sink);

      JsonNode result = onlyResult();
      assertThat(result.get("resultType").stringValue()).isEqualTo("complete");
      assertThat(result.has("requestState")).isFalse();
      assertThat(result.has("inputRequests")).isFalse();
    }

    @Test
    void prompt_retry_with_other_arguments_is_rejected() {
      String state = firstState("{\"name\":\"ask_about\",\"arguments\":{\"topic\":\"tax\"}}");

      getAs(
          "{\"name\":\"ask_about\",\"arguments\":{\"topic\":\"fees\"},\"requestState\":\"%s\",\"inputResponses\":%s}"
              .formatted(state, ADA));

      assertThat(onlyError().code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
    }
  }
}
