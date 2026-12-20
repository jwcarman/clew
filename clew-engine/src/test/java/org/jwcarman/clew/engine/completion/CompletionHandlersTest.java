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
package org.jwcarman.clew.engine.completion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.networknt.schema.Error;
import com.networknt.schema.InputFormat;
import io.swagger.v3.oas.annotations.media.Schema;
import java.lang.reflect.Method;
import java.util.AbstractList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;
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
import org.jwcarman.clew.api.ClewCompletion;
import org.jwcarman.clew.api.ClewContext;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.ClewPrompt;
import org.jwcarman.clew.api.ClewProtocolException;
import org.jwcarman.clew.api.ClewResource;
import org.jwcarman.clew.api.ClewResourceTemplate;
import org.jwcarman.clew.api.ClewToolException;
import org.jwcarman.clew.api.ProtocolError;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.RecordingSink;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.TestEngines;
import org.jwcarman.clew.engine.TestReplays;
import org.jwcarman.clew.engine.access.SubjectGate;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.handler.DefaultStringConverter;
import org.jwcarman.clew.engine.handler.ExceptionTranslators;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.handler.StringConverter;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcError;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcRequest;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResult;
import org.jwcarman.clew.engine.prompt.PromptRegistry;
import org.jwcarman.clew.engine.prompt.PromptSignature;
import org.jwcarman.clew.engine.prompt.RegisteredPrompt;
import org.jwcarman.clew.engine.resource.RegisteredResource;
import org.jwcarman.clew.engine.resource.RegisteredResourceTemplate;
import org.jwcarman.clew.engine.resource.ResourceRegistry;
import org.jwcarman.clew.engine.resource.ResourceSignature;
import org.jwcarman.clew.engine.resource.ResourceTemplateSignature;
import org.jwcarman.clew.model.ResultType;
import org.jwcarman.clew.model.SpecSchema;
import org.jwcarman.clew.model.completion.CompleteResult;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class CompletionHandlersTest {

  private static final String PARIS = "paris";
  private static final StringConverter STRINGS = new DefaultStringConverter();
  private static final List<String> CITIES = List.of(PARIS, "park", "party");
  private static final String HINT = "Throw ClewProtocolException to send a protocol error";
  private static final String TEMPLATE = "files://{bucket}/{+path}";

  public static class Primitives {
    @ClewPrompt(description = "Greeting")
    public String greeting(
        @Schema(description = "The name") String name,
        @Schema(description = "The tone") Optional<String> tone) {
      return name + tone;
    }

    @ClewPrompt(description = "Many")
    public String many(
        @Schema(description = "The empty") String empty,
        @Schema(description = "The holey") String holey,
        @Schema(description = "The boom") String boom,
        @Schema(description = "The toolish") String toolish,
        @Schema(description = "The rejects") String rejects,
        @Schema(description = "The lots") String lots,
        @Schema(description = "The count") String count,
        @Schema(description = "The uncompleted") String uncompleted,
        @Schema(description = "The exploding") String exploding,
        @Schema(description = "The unwritable") String unwritable,
        @Schema(description = "The no completion") String noCompletion,
        @Schema(description = "The no values") String noValues,
        @Schema(description = "The null value") String nullValue) {
      return empty
          + holey
          + boom
          + toolish
          + rejects
          + lots
          + count
          + uncompleted
          + exploding
          + unwritable
          + noCompletion
          + noValues
          + nullValue;
    }

    @ClewPrompt(description = "Asks")
    public String asks(
        @Schema(description = "The eliciting") String eliciting,
        @Schema(description = "The stepping") String stepping) {
      return eliciting + stepping;
    }

    @ClewResourceTemplate(uriTemplate = TEMPLATE, description = "File")
    public String file(
        @Schema(description = "The bucket") String bucket,
        @Schema(description = "The path") String path) {
      return bucket + path;
    }

    @ClewResource(uri = "files://readme", description = "Readme")
    public String readme() {
      return "Read me";
    }
  }

  record Context(String context) {}

  public static class Completers {
    @ClewCompletion(prompt = "greeting", argument = "name")
    public List<String> names(String name, @Nullable String tone) {
      return CITIES.stream()
          .filter(city -> city.startsWith(name))
          .map(city -> tone == null ? city : tone + ":" + city)
          .toList();
    }

    @ClewCompletion(prompt = "asks", argument = "eliciting")
    public List<String> eliciting(String eliciting, ClewContext ctx) {
      ctx.elicit("user_context", "What context?", Context.class);
      return List.of(eliciting);
    }

    @ClewCompletion(prompt = "asks", argument = "stepping")
    public List<String> stepping(String stepping, ClewContext ctx) {
      return List.of(ctx.step("suffix", String.class, () -> stepping + "-step"));
    }

    @ClewCompletion(prompt = "greeting", argument = "tone")
    public CompleteResult tones(String tone, ClewContext context) {
      return CompleteResult.of(List.of(tone + (context == null ? " without" : " with")))
          .withTotal(9)
          .withHasMore(true);
    }

    @ClewCompletion(resourceTemplate = TEMPLATE, argument = "path")
    public List<String> paths(String path, Optional<String> bucket) {
      return List.of(bucket.orElse("none") + "/" + path);
    }

    @ClewCompletion(prompt = "many", argument = "empty")
    public List<String> empty(String empty) {
      return null;
    }

    @ClewCompletion(prompt = "many", argument = "holey")
    public List<String> holey(String holey) {
      return Arrays.asList("a", null);
    }

    @ClewCompletion(prompt = "many", argument = "boom")
    public List<String> boom(String boom) {
      throw new IllegalStateException("completer secret");
    }

    @ClewCompletion(prompt = "many", argument = "toolish")
    public List<String> toolish(String toolish) {
      throw new ClewToolException("tool secret");
    }

    @ClewCompletion(prompt = "many", argument = "rejects")
    public List<String> rejects(String rejects) {
      throw new ClewProtocolException(
          ProtocolError.invalidParams("Too short").withData(Map.of("min", 2)));
    }

    @ClewCompletion(prompt = "many", argument = "lots")
    public List<String> lots(String lots) {
      return IntStream.range(0, 150).mapToObj(i -> lots + i).toList();
    }

    @ClewCompletion(prompt = "many", argument = "count")
    public List<String> count(int count) {
      return List.of(String.valueOf(count + 1));
    }

    @ClewCompletion(prompt = "many", argument = "exploding")
    public List<String> exploding(String exploding) {
      return new ExplodingList();
    }

    @ClewCompletion(prompt = "many", argument = "noCompletion")
    public CompleteResult noCompletion(String noCompletion) {
      return new CompleteResult(null, ResultType.COMPLETE, null);
    }

    @ClewCompletion(prompt = "many", argument = "noValues")
    public CompleteResult noValues(String noValues) {
      return new CompleteResult(
          null, ResultType.COMPLETE, new CompleteResult.Completion(null, null, null));
    }

    @ClewCompletion(prompt = "many", argument = "nullValue")
    public CompleteResult nullValue(String nullValue) {
      return new CompleteResult(
          null,
          ResultType.COMPLETE,
          new CompleteResult.Completion(Arrays.asList("a", null), null, null));
    }

    @ClewCompletion(prompt = "many", argument = "unwritable")
    public CompleteResult unwritable(String unwritable) {
      return CompleteResult.of(List.of(unwritable)).withMeta(Map.of("bad", new Unwritable()));
    }
  }

  /** A bean the application mapper cannot write: its one property fails when read. */
  public static final class Unwritable {
    public String getValue() {
      throw new IllegalStateException("meta secret");
    }
  }

  /** A list that fails as soon as it is read. */
  static final class ExplodingList extends AbstractList<String> {
    @Override
    public String get(int index) {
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
  private final ResourceRegistry resources = new ResourceRegistry();
  private final CompletionRegistry completions = new CompletionRegistry(prompts, resources);
  private final MethodRegistry methods = new MethodRegistry();
  private final ClewEngine engine = TestEngines.engine(methods);
  private final RecordingSink sink = new RecordingSink();
  private final Logger failuresLogger = (Logger) LoggerFactory.getLogger(HandlerFailures.class);
  private final Logger handlersLogger = (Logger) LoggerFactory.getLogger(CompletionHandlers.class);
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
  private Level originalLevel;
  private boolean originalAdditive;
  private boolean originalHandlersAdditive;

  @BeforeEach
  void register_primitives_completers_and_handlers() {
    Primitives primitives = new Primitives();
    for (String name : List.of("greeting", "many", "asks")) {
      prompts.register(
          RegisteredPrompt.of(
              PromptSignature.of(method(Primitives.class, name), Primitives.class, STRINGS),
              primitives,
              STRINGS));
    }
    resources.register(
        RegisteredResourceTemplate.of(
            ResourceTemplateSignature.of(
                method(Primitives.class, "file"), Primitives.class, STRINGS),
            primitives,
            STRINGS));
    resources.register(
        RegisteredResource.of(
            ResourceSignature.of(method(Primitives.class, "readme"), Primitives.class),
            primitives));
    Completers completers = new Completers();
    Arrays.stream(Completers.class.getDeclaredMethods())
        .filter(m -> m.isAnnotationPresent(ClewCompletion.class))
        .map(m ->
            RegisteredCompletion.of(
                CompletionSignature.of(m, Completers.class, STRINGS), completers, STRINGS))
        .forEach(completions::register);
    handlers(completions).registerWith(methods);
    originalLevel = failuresLogger.getLevel();
    originalAdditive = failuresLogger.isAdditive();
    failuresLogger.setLevel(Level.DEBUG);
    failuresLogger.setAdditive(false);
    originalHandlersAdditive = handlersLogger.isAdditive();
    handlersLogger.setAdditive(false);
    logs.start();
    failuresLogger.addAppender(logs);
    handlersLogger.addAppender(logs);
  }

  @AfterEach
  void detach_log_appender() {
    failuresLogger.detachAppender(logs);
    handlersLogger.detachAppender(logs);
    handlersLogger.setAdditive(originalHandlersAdditive);
    failuresLogger.setLevel(originalLevel);
    failuresLogger.setAdditive(originalAdditive);
    logs.stop();
  }

  private static Method method(Class<?> type, String name) {
    for (Method m : type.getDeclaredMethods()) {
      if (m.getName().equals(name)) {
        return m;
      }
    }
    throw new IllegalArgumentException(name);
  }

  private CompletionHandlers handlers(CompletionRegistry registry) {
    return new CompletionHandlers(
        registry,
        new CompletionResultMapper(json),
        new HandlerFailures(new ExceptionTranslators(List.of()), json, json),
        json,
        TestReplays.replay(json));
  }

  private void complete(String params) {
    engine.handle(
        new JsonRpcRequest(
            json.getNodeFactory().numberNode(7), "completion/complete", json.readTree(params)),
        CTX,
        sink);
  }

  private void completePrompt(String prompt, String argument, String value) {
    complete(
        "{\"ref\":{\"type\":\"ref/prompt\",\"name\":\"%s\"},\"argument\":{\"name\":\"%s\",\"value\":\"%s\"}}"
            .formatted(prompt, argument, value));
  }

  private JsonNode onlyResult() {
    assertThat(sink.responses()).hasSize(1);
    return ((JsonRpcResult) sink.responses().get(0)).result();
  }

  private JsonRpcError onlyError() {
    assertThat(sink.responses()).hasSize(1);
    return (JsonRpcError) sink.responses().get(0);
  }

  private List<ILoggingEvent> warnings() {
    return logs.list.stream().filter(e -> e.getLevel() == Level.WARN).toList();
  }

  private static List<Error> validate(JsonNode node) {
    return SpecSchema.definition("CompleteResult").validate(node.toString(), InputFormat.JSON);
  }

  private static List<String> values(JsonNode result) {
    return result.get("completion").get("values").valueStream().map(JsonNode::asString).toList();
  }

  @Nested
  class Completing {

    @Test
    void completes_a_prompt_argument_validating_against_CompleteResult() {
      completePrompt("greeting", "name", "par");

      JsonNode result = onlyResult();
      assertThat(validate(result)).isEmpty();
      assertThat(result.get("resultType").asString()).isEqualTo("complete");
      assertThat(values(result)).isEqualTo(CITIES);
      assertThat(result.get("completion").has("total")).isFalse();
      assertThat(result.get("completion").has("hasMore")).isFalse();
    }

    @Test
    void the_partial_value_filters() {
      completePrompt("greeting", "name", "pari");

      assertThat(values(onlyResult())).containsExactly(PARIS);
    }

    @Test
    void context_arguments_bind_other_parameters() {
      complete(
          "{\"ref\":{\"type\":\"ref/prompt\",\"name\":\"greeting\"},"
              + "\"argument\":{\"name\":\"name\",\"value\":\"park\"},"
              + "\"context\":{\"arguments\":{\"tone\":\"warm\"}}}");

      assertThat(values(onlyResult())).containsExactly("warm:park");
    }

    @Test
    void the_argument_value_wins_over_a_context_argument_of_the_same_name() {
      complete(
          "{\"ref\":{\"type\":\"ref/prompt\",\"name\":\"greeting\"},"
              + "\"argument\":{\"name\":\"name\",\"value\":\"party\"},"
              + "\"context\":{\"arguments\":{\"name\":\"x\",\"extra\":\"ignored\"}}}");

      assertThat(values(onlyResult())).containsExactly("party");
    }

    @Test
    void a_context_without_arguments_is_accepted() {
      complete(
          "{\"ref\":{\"type\":\"ref/prompt\",\"name\":\"greeting\"},"
              + "\"argument\":{\"name\":\"name\",\"value\":\"park\"},\"context\":{}}");

      assertThat(values(onlyResult())).containsExactly("park");
    }

    @Test
    void completes_a_template_variable_with_the_other_variables_as_context() {
      complete(
          "{\"ref\":{\"type\":\"ref/resource\",\"uri\":\"files://{bucket}/{+path}\"},"
              + "\"argument\":{\"name\":\"path\",\"value\":\"gu\"},"
              + "\"context\":{\"arguments\":{\"bucket\":\"docs\"}}}");

      JsonNode result = onlyResult();
      assertThat(validate(result)).isEmpty();
      assertThat(values(result)).containsExactly("docs/gu");
    }

    @Test
    void a_whole_result_keeps_its_paging_hints_and_the_context_parameter_is_passed() {
      completePrompt("greeting", "tone", "wa");

      JsonNode result = onlyResult();
      assertThat(validate(result)).isEmpty();
      assertThat(values(result)).containsExactly("wa with");
      assertThat(result.get("completion").get("total").asInt()).isEqualTo(9);
      assertThat(result.get("completion").get("hasMore").asBoolean()).isTrue();
    }

    @Test
    void known_argument_without_completer_is_empty() {
      completePrompt("many", "uncompleted", "x");

      JsonNode result = onlyResult();
      assertThat(validate(result)).isEmpty();
      assertThat(values(result)).isEmpty();
    }

    @Test
    void a_known_template_variable_without_completer_is_empty() {
      complete(
          "{\"ref\":{\"type\":\"ref/resource\",\"uri\":\"files://{bucket}/{+path}\"},"
              + "\"argument\":{\"name\":\"bucket\",\"value\":\"d\"}}");

      assertThat(values(onlyResult())).isEmpty();
    }

    @Test
    void over_one_hundred_values_are_cut_to_one_hundred_and_still_validate() {
      completePrompt("many", "lots", "v");

      JsonNode result = onlyResult();
      assertThat(validate(result)).isEmpty();
      assertThat(values(result)).hasSize(100).startsWith("v0").endsWith("v99");
      assertThat(result.get("completion").get("total").asInt()).isEqualTo(150);
      assertThat(result.get("completion").get("hasMore").asBoolean()).isTrue();
    }

    @Test
    void the_partial_value_is_converted_from_its_string() {
      completePrompt("many", "count", "41");

      assertThat(values(onlyResult())).containsExactly("42");
    }

    @Test
    void a_value_that_fails_conversion_is_invalid_params_naming_it_without_the_value() {
      completePrompt("many", "count", "forty");

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(error.message()).isEqualTo("Invalid value for argument 'count'");
      assertThat(error.toString()).doesNotContain("forty");
    }
  }

  @Nested
  class Rejecting {

    @Test
    void unknown_prompt_is_invalid_params() {
      completePrompt("nope", "name", "x");

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(error.message()).isEqualTo("Unknown prompt: nope");
    }

    @Test
    void an_unknown_prompt_name_is_echoed_log_safe() {
      String name = "a\nb" + "x".repeat(150);
      complete(
          "{\"ref\":{\"type\":\"ref/prompt\",\"name\":\"%s\"},\"argument\":{\"name\":\"n\",\"value\":\"x\"}}"
              .formatted(name.replace("\n", "\\n")));

      assertThat(onlyError().message()).isEqualTo("Unknown prompt: ab" + "x".repeat(98) + "...");
    }

    @Test
    void an_unknown_argument_name_is_echoed_log_safe() {
      String argument = "n\u2028\tame" + "y".repeat(150);
      complete(
          "{\"ref\":{\"type\":\"ref/prompt\",\"name\":\"greeting\"},\"argument\":{\"name\":\"%s\",\"value\":\"x\"}}"
              .formatted(argument.replace("\u2028", "\\u2028").replace("\t", "\\t")));

      assertThat(onlyError().message())
          .isEqualTo("Unknown argument 'name" + "y".repeat(96) + "...' of prompt 'greeting'");
    }

    @Test
    void a_hidden_prompt_is_completed_as_unknown() {
      PromptRegistry gated = new PromptRegistry();
      gated.register(
          RegisteredPrompt.of(
                  PromptSignature.of(
                      method(Primitives.class, "greeting"), Primitives.class, STRINGS),
                  new Primitives(),
                  STRINGS)
              .withGate(SubjectGate.allowing("alice")));
      CompletionRegistry hidden = new CompletionRegistry(gated, new ResourceRegistry());
      hidden.register(
          RegisteredCompletion.of(
              CompletionSignature.of(method(Completers.class, "names"), Completers.class, STRINGS),
              new Completers(),
              STRINGS));
      MethodRegistry hiddenMethods = new MethodRegistry();
      handlers(hidden).registerWith(hiddenMethods);

      TestEngines.engine(hiddenMethods)
          .handle(
              new JsonRpcRequest(
                  json.getNodeFactory().numberNode(7),
                  "completion/complete",
                  json.readTree(
                      "{\"ref\":{\"type\":\"ref/prompt\",\"name\":\"greeting\"},"
                          + "\"argument\":{\"name\":\"name\",\"value\":\"x\"}}")),
              CTX.withIdentity(new ClewIdentity(null, "bob", Map.of())),
              sink);

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(error.message()).isEqualTo("Unknown prompt: greeting");
    }

    @Test
    void a_static_resource_is_refused_before_an_unknown_ref_and_that_before_an_unknown_argument() {
      complete(
          "{\"ref\":{\"type\":\"ref/resource\",\"uri\":\"files://readme\"},"
              + "\"argument\":{\"name\":\"nope\",\"value\":\"x\"}}");
      completePrompt("nope", "nope", "x");
      completePrompt("greeting", "nope", "x");

      assertThat(sink.responses())
          .extracting(response -> ((JsonRpcError) response).message())
          .containsExactly(
              "Resource 'files://readme' has no arguments to complete",
              "Unknown prompt: nope",
              "Unknown argument 'nope' of prompt 'greeting'");
    }

    @Test
    void unknown_argument_is_invalid_params() {
      completePrompt("greeting", "nickname", "x");

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(error.message()).isEqualTo("Unknown argument 'nickname' of prompt 'greeting'");
    }

    static Stream<Arguments> refs_to_nothing_completable() {
      return Stream.of(
          arguments(
              named(
                  "an_unknown_template",
                  "{\"ref\":{\"type\":\"ref/resource\",\"uri\":\"files://{id}\"},"
                      + "\"argument\":{\"name\":\"id\",\"value\":\"x\"}}"),
              "Unknown resource template: files://{id}"),
          arguments(
              named(
                  "a_static_resource_which_has_no_arguments",
                  "{\"ref\":{\"type\":\"ref/resource\",\"uri\":\"files://readme\"},"
                      + "\"argument\":{\"name\":\"id\",\"value\":\"x\"}}"),
              "Resource 'files://readme' has no arguments to complete"),
          arguments(
              named(
                  "an_unknown_ref_type",
                  "{\"ref\":{\"type\":\"ref/tool\",\"name\":\"greeting\"},"
                      + "\"argument\":{\"name\":\"name\",\"value\":\"x\"}}"),
              "Unknown reference type: ref/tool"));
    }

    @ParameterizedTest
    @MethodSource("refs_to_nothing_completable")
    void a_ref_to_nothing_completable_is_invalid_params(String params, String message) {
      complete(params);

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(error.message()).isEqualTo(message);
    }

    static Stream<Arguments> malformed_params() {
      String argument = "\"argument\":{\"name\":\"name\",\"value\":\"x\"}";
      String ref = "\"ref\":{\"type\":\"ref/prompt\",\"name\":\"greeting\"}";
      return Stream.of(
          arguments(named("params_that_are_not_an_object", "[]")),
          arguments(named("a_missing_ref", "{" + argument + "}")),
          arguments(
              named("a_ref_that_is_not_an_object", "{\"ref\":\"greeting\"," + argument + "}")),
          arguments(
              named("a_ref_without_a_type", "{\"ref\":{\"name\":\"greeting\"}," + argument + "}")),
          arguments(
              named(
                  "a_prompt_ref_without_a_name",
                  "{\"ref\":{\"type\":\"ref/prompt\"}," + argument + "}")),
          arguments(
              named(
                  "a_prompt_ref_with_a_numeric_name",
                  "{\"ref\":{\"type\":\"ref/prompt\",\"name\":7}," + argument + "}")),
          arguments(
              named(
                  "a_resource_ref_without_a_uri",
                  "{\"ref\":{\"type\":\"ref/resource\",\"name\":\"x\"}," + argument + "}")),
          arguments(named("a_missing_argument", "{" + ref + "}")),
          arguments(named("an_argument_that_is_not_an_object", "{" + ref + ",\"argument\":\"x\"}")),
          arguments(
              named("an_argument_without_a_name", "{" + ref + ",\"argument\":{\"value\":\"x\"}}")),
          arguments(
              named(
                  "an_argument_without_a_value", "{" + ref + ",\"argument\":{\"name\":\"name\"}}")),
          arguments(
              named(
                  "a_numeric_argument_value",
                  "{" + ref + ",\"argument\":{\"name\":\"name\",\"value\":3}}")),
          arguments(
              named(
                  "a_context_that_is_not_an_object",
                  "{" + ref + "," + argument + ",\"context\":[]}")),
          arguments(
              named(
                  "context_arguments_that_are_not_an_object",
                  "{" + ref + "," + argument + ",\"context\":{\"arguments\":[]}}")),
          arguments(
              named(
                  "a_non_string_context_argument",
                  "{" + ref + "," + argument + ",\"context\":{\"arguments\":{\"tone\":1}}}")));
    }

    @ParameterizedTest
    @MethodSource("malformed_params")
    void malformed_params_are_invalid_params(String params) {
      complete(params);

      assertThat(onlyError().code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(warnings()).isEmpty();
    }

    @Test
    void a_non_string_context_argument_is_named() {
      complete(
          "{\"ref\":{\"type\":\"ref/prompt\",\"name\":\"greeting\"},"
              + "\"argument\":{\"name\":\"name\",\"value\":\"x\"},"
              + "\"context\":{\"arguments\":{\"tone\":1}}}");

      assertThat(onlyError().message()).isEqualTo("Context argument 'tone' must be a string");
    }
  }

  @Nested
  class Replay_of_completion_complete {

    @Test
    void completion_elicit_is_internal_error_with_warn() {
      completePrompt("asks", "eliciting", "x");

      assertThat(onlyError().code()).isEqualTo(ErrorCodes.INTERNAL_ERROR);
      assertThat(warnings())
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getLoggerName()).isEqualTo(HandlerFailures.class.getName());
            assertThat(event.getFormattedMessage())
                .contains("completer of argument 'eliciting' of prompt 'asks'");
          });
    }

    @Test
    void completion_step_runs() {
      completePrompt("asks", "stepping", "x");

      assertThat(values(onlyResult())).containsExactly("x-step");
    }
  }

  @Nested
  class Failures {

    @Test
    void a_null_result_is_internal_error_and_a_warning() {
      completePrompt("many", "empty", "x");

      assertThat(onlyError().code()).isEqualTo(ErrorCodes.INTERNAL_ERROR);
      assertThat(warnings())
          .singleElement()
          .satisfies(event ->
              assertThat(event.getFormattedMessage())
                  .contains("completer of argument 'empty' of prompt 'many'")
                  .contains("returned null"));
    }

    @Test
    void a_null_value_is_the_completers_failure_and_a_warning() {
      completePrompt("many", "holey", "x");

      assertThat(onlyError().code()).isEqualTo(ErrorCodes.INTERNAL_ERROR);
      assertThat(warnings())
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getLoggerName()).isEqualTo(HandlerFailures.class.getName());
            assertThat(event.getFormattedMessage())
                .contains("argument 'holey' of prompt 'many'")
                .contains("null value");
          });
    }

    @Test
    void a_list_that_fails_while_read_is_the_completers_failure_and_a_warning() {
      completePrompt("many", "exploding", "x");

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INTERNAL_ERROR);
      assertThat(error.toString()).doesNotContain("list secret");
      assertThat(warnings())
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getLoggerName()).isEqualTo(HandlerFailures.class.getName());
            assertThat(event.getFormattedMessage()).contains("argument 'exploding'");
          });
    }

    @Test
    void a_meta_value_the_application_mapper_cannot_write_is_internal_error_and_a_warning() {
      completePrompt("many", "unwritable", "x");

      assertThat(onlyError().code()).isEqualTo(ErrorCodes.INTERNAL_ERROR);
      assertThat(warnings())
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getLoggerName()).isEqualTo(HandlerFailures.class.getName());
            assertThat(event.getFormattedMessage())
                .contains("argument 'unwritable' of prompt 'many'")
                .contains("could not be written");
            assertThat(event.getThrowableProxy()).isNotNull();
          });
    }

    @Test
    void runtime_exception_is_internal_error_without_its_message() {
      completePrompt("many", "boom", "x");

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INTERNAL_ERROR);
      assertThat(error.message()).isEqualTo("Internal error");
      assertThat(error.toString()).doesNotContain("completer secret");
      assertThat(warnings())
          .singleElement()
          .satisfies(event ->
              assertThat(event.getFormattedMessage())
                  .contains("argument 'boom' of prompt 'many'")
                  .doesNotContain(HINT));
    }

    @Test
    void clew_tool_exception_is_internal_error_with_hint() {
      completePrompt("many", "toolish", "x");

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INTERNAL_ERROR);
      assertThat(error.toString()).doesNotContain("tool secret");
      assertThat(warnings())
          .singleElement()
          .satisfies(event -> assertThat(event.getFormattedMessage()).contains(HINT));
    }

    @Test
    void a_protocol_exception_is_sent_to_the_client() {
      completePrompt("many", "rejects", "x");

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(error.message()).isEqualTo("Too short");
      assertThat(error.data().get("min").asInt()).isEqualTo(2);
      assertThat(warnings()).isEmpty();
    }
  }

  @Nested
  class Registration {

    @Test
    void without_completers_no_method_is_registered() {
      MethodRegistry empty = new MethodRegistry();

      handlers(new CompletionRegistry(prompts, resources)).registerWith(empty);

      assertThat(empty.find("completion/complete")).isEmpty();
    }

    @Test
    void completion_on_a_server_without_completers_is_method_not_found() {
      MethodRegistry empty = new MethodRegistry();
      handlers(new CompletionRegistry(prompts, resources)).registerWith(empty);
      RecordingSink recorded = new RecordingSink();

      TestEngines.engine(empty)
          .handle(
              new JsonRpcRequest(
                  json.getNodeFactory().numberNode(1), "completion/complete", json.readTree("{}")),
              CTX,
              recorded);

      assertThat(((JsonRpcError) recorded.responses().get(0)).code())
          .isEqualTo(ErrorCodes.METHOD_NOT_FOUND);
    }

    @Test
    void with_a_completer_the_method_is_registered() {
      assertThat(methods.find("completion/complete")).isPresent();
    }
  }

  @Nested
  class Results_that_are_not_well_formed {

    private void assertCompleterFailure(String argument, String problem) {
      completePrompt("many", argument, "x");

      assertThat(onlyError().code()).isEqualTo(ErrorCodes.INTERNAL_ERROR);
      assertThat(warnings())
          .singleElement()
          .satisfies(event ->
              assertThat(event.getFormattedMessage())
                  .contains("argument '" + argument + "' of prompt 'many'")
                  .contains(problem));
    }

    @Test
    void a_result_without_a_completion_is_the_completers_failure() {
      assertCompleterFailure("noCompletion", "null completion");
    }

    @Test
    void a_result_without_values_is_the_completers_failure() {
      assertCompleterFailure("noValues", "null values");
    }

    @Test
    void a_result_holding_a_null_value_is_the_completers_failure() {
      assertCompleterFailure("nullValue", "holding a null value");
    }
  }

  @Nested
  class Requests_without_params_or_meta {

    @Test
    void absent_params_are_invalid_params() {
      engine.handle(
          new JsonRpcRequest(json.getNodeFactory().numberNode(7), "completion/complete", null),
          CTX,
          sink);

      assertThat(onlyError().code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
    }

    @Test
    void a_context_without_meta_still_completes() {
      JsonNode params =
          json.readTree(
              "{\"ref\":{\"type\":\"ref/prompt\",\"name\":\"greeting\"},"
                  + "\"argument\":{\"name\":\"name\",\"value\":\"pa\"}}");

      JsonNode result =
          methods
              .find("completion/complete")
              .orElseThrow()
              .handle(params, RequestContext.of(null), sink);

      assertThat(values(result)).contains(PARIS);
    }
  }
}
