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
package org.jwcarman.clew.engine.resource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
import java.util.AbstractList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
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
import org.jwcarman.clew.api.elicit.ElicitResult;
import org.jwcarman.clew.api.elicit.ElicitResult.Accepted;
import org.jwcarman.clew.api.error.ClewProtocolException;
import org.jwcarman.clew.api.error.ClewToolException;
import org.jwcarman.clew.api.error.ProtocolError;
import org.jwcarman.clew.api.resource.ClewResource;
import org.jwcarman.clew.api.resource.ClewResourceContext;
import org.jwcarman.clew.api.resource.ClewResourceTemplate;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.RecordingSink;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.TestEngines;
import org.jwcarman.clew.engine.TestReplays;
import org.jwcarman.clew.engine.apps.AppViews;
import org.jwcarman.clew.engine.dispatch.MethodHandler;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.handler.DefaultStringConverter;
import org.jwcarman.clew.engine.handler.ExceptionTranslators;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.handler.StringConverter;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcError;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcRequest;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResult;
import org.jwcarman.clew.model.CacheScope;
import org.jwcarman.clew.model.ResultType;
import org.jwcarman.clew.model.SpecSchema;
import org.jwcarman.clew.model.resource.ReadResourceResult;
import org.jwcarman.clew.model.resource.ResourceContents;
import org.jwcarman.clew.model.resource.TextResourceContents;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.DefaultTyping;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.jsontype.BasicPolymorphicTypeValidator;
import tools.jackson.databind.jsontype.TypeSerializer;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.ser.std.StdSerializer;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ResourceHandlersTest {

  private static final StringConverter STRINGS = new DefaultStringConverter();
  private static final String HINT = "Throw ClewProtocolException to send a protocol error";
  private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0, (byte) 0xff};

  public static class Resources {
    @ClewResource(
        uri = "test://text",
        title = "Text",
        description = "Some text",
        mimeType = "text/plain")
    public String text() {
      return "hello";
    }

    @ClewResource(
        uri = "test://bytes",
        name = "picture",
        mimeType = "image/png",
        description = "Bytes")
    public byte[] bytes() {
      return PNG.clone();
    }

    @ClewResource(uri = "test://whole", description = "Whole")
    public ReadResourceResult whole() {
      return ReadResourceResult.of(TextResourceContents.of("test://whole", "as is"))
          .withTtlMs(1000)
          .withCacheScope(CacheScope.PUBLIC);
    }

    @ClewResource(uri = "test://contextual", description = "Contextual")
    public String contextual(ClewResourceContext arg0) {
      return arg0 == null ? "without a context" : "with a context";
    }

    @ClewResource(uri = "test://boom", description = "Boom")
    public String boom() {
      throw new IllegalStateException("resource secret");
    }

    @ClewResource(uri = "test://toolish", description = "Toolish")
    public String toolish() {
      throw new ClewToolException("tool secret");
    }

    @ClewResource(uri = "test://rejects", description = "Rejects")
    public String rejects() {
      throw new ClewProtocolException(
          ProtocolError.invalidParams("Too big").withData(Map.of("max", 10)));
    }

    @ClewResource(uri = "test://missing", description = "Missing")
    public String missing() {
      return null;
    }

    @ClewResource(uri = "test://holey", description = "Holey")
    public List<ResourceContents> holey() {
      return Arrays.asList(TextResourceContents.of("test://holey", "a"), null);
    }

    @ClewResource(uri = "test://exploding-list", description = "Exploding list")
    public List<ResourceContents> explodingList() {
      return new ExplodingList();
    }

    @ClewResource(uri = "test://exploding-meta", description = "Exploding meta")
    public TextResourceContents explodingMeta() {
      return TextResourceContents.of("test://exploding-meta", "x")
          .withMeta(Map.of("bad", new Exploding()));
    }

    @ClewResource(uri = "test://result-without-contents", description = "Result without contents")
    public ReadResourceResult resultWithoutContents() {
      return new ReadResourceResult(null, ResultType.COMPLETE, 0L, CacheScope.PRIVATE, null);
    }

    @ClewResource(uri = "test://result-holding-null", description = "Result holding null")
    public ReadResourceResult resultHoldingNull() {
      return new ReadResourceResult(
          null,
          ResultType.COMPLETE,
          0L,
          CacheScope.PRIVATE,
          Arrays.asList(TextResourceContents.of("test://result-holding-null", "a"), null));
    }
  }

  public static class Templates {
    @ClewResourceTemplate(
        uriTemplate = "test://template/{id}/data",
        title = "Data",
        description = "Data by id",
        mimeType = "application/json")
    public String data(@Schema(description = "The id") String id, ClewResourceContext ctx) {
      return "{\"id\":\"%s\",\"context\":%s}".formatted(id, ctx != null);
    }

    @ClewResourceTemplate(uriTemplate = "files://{bucket}/{+path}", description = "File")
    public String file(
        @Schema(description = "The bucket") String bucket,
        @Schema(description = "The path") String path) {
      return bucket + "|" + path;
    }

    @ClewResourceTemplate(uriTemplate = "numbers://{n}", description = "Number")
    public String number(@Schema(description = "The n") int n) {
      return "n=" + n;
    }

    @ClewResourceTemplate(uriTemplate = "missing://{id}", description = "Missing")
    public String missing(@Schema(description = "The id") String id) {
      return null;
    }

    @ClewResourceTemplate(uriTemplate = "boom://{id}", description = "Boom")
    public String boom(@Schema(description = "The id") String id) {
      throw new IllegalStateException("template secret " + id);
    }

    @ClewResource(uri = "test://template/fixed/data", description = "Fixed")
    public String fixed() {
      return "static";
    }
  }

  /** A list that fails as soon as it is read. */
  static final class ExplodingList extends AbstractList<ResourceContents> {
    @Override
    public ResourceContents get(int index) {
      throw new IllegalStateException("list secret");
    }

    @Override
    public int size() {
      return 1;
    }
  }

  /** A value whose only property cannot be read, so it cannot be serialized. */
  public static final class Exploding {
    public String getValue() {
      throw new IllegalStateException("meta secret");
    }
  }

  private static final RequestContext CTX =
      RequestContext.of(
          new RequestMeta(ProtocolVersion.CURRENT, JsonNodeFactory.instance.objectNode(), null));

  private final JsonMapper json = JsonMapper.builder().build();
  private final ResourceRegistry resources = new ResourceRegistry();
  private final MethodRegistry methods = new MethodRegistry();
  private final ClewEngine engine = TestEngines.engine(methods);
  private final RecordingSink sink = new RecordingSink();
  private final Logger failuresLogger = (Logger) LoggerFactory.getLogger(HandlerFailures.class);
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
  private Level originalLevel;
  private boolean originalAdditive;

  @BeforeEach
  void register_resources_and_handlers() {
    Resources bean = new Resources();
    Arrays.stream(Resources.class.getDeclaredMethods())
        .filter(m -> m.isAnnotationPresent(ClewResource.class))
        .sorted(Comparator.comparing(Method::getName))
        .map(m -> RegisteredResource.of(ResourceSignature.of(m, Resources.class), bean))
        .forEach(resources::register);
    Templates templates = new Templates();
    for (Method m : sorted(Templates.class)) {
      if (m.isAnnotationPresent(ClewResource.class)) {
        resources.register(
            RegisteredResource.of(ResourceSignature.of(m, Templates.class), templates));
      } else if (m.isAnnotationPresent(ClewResourceTemplate.class)) {
        resources.register(
            RegisteredResourceTemplate.of(
                ResourceTemplateSignature.of(m, Templates.class, STRINGS), templates, STRINGS));
      }
    }
    handlers(resources).registerWith(methods);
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

  private static List<Method> sorted(Class<?> type) {
    return Arrays.stream(type.getDeclaredMethods())
        .sorted(Comparator.comparing(Method::getName))
        .toList();
  }

  private ResourceHandlers handlers(ResourceRegistry registry) {
    ExceptionTranslators translators = new ExceptionTranslators(List.of());
    return new ResourceHandlers(
        registry,
        new ResourceResultMapper(json),
        new HandlerFailures(translators, json, json),
        json,
        TestReplays.replay(json),
        AppViews.none());
  }

  private void send(String method, String params) {
    engine.handle(
        new JsonRpcRequest(json.getNodeFactory().numberNode(7), method, json.readTree(params)),
        CTX,
        sink);
  }

  private void read(String uri) {
    send("resources/read", "{\"uri\":\"" + uri + "\"}");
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

  private static JsonNode onlyContents(JsonNode result) {
    assertThat(result.get("contents")).hasSize(1);
    return result.get("contents").get(0);
  }

  private void assertResourceNotFound(String uri) {
    JsonRpcError error = onlyError();
    assertThat(error.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
    assertThat(error.message()).isEqualTo("Resource not found");
    assertThat(error.data().get("uri").asString()).isEqualTo(uri);
  }

  @Nested
  class Listing {

    @Test
    void list_validates_against_ListResourcesResult() {
      send("resources/list", "{}");

      JsonNode result = onlyResult();
      assertThat(validate("ListResourcesResult", result)).isEmpty();
      assertThat(result.get("resultType").asString()).isEqualTo("complete");
      assertThat(result.get("ttlMs").asInt()).isZero();
      assertThat(result.get("cacheScope").asString()).isEqualTo("private");
      assertThat(result.has("nextCursor")).isFalse();
      assertThat(result.get("resources")).hasSize(14);
      JsonNode bytes = result.get("resources").get(1);
      assertThat(bytes)
          .hasToString(
              "{\"uri\":\"test://bytes\",\"name\":\"picture\",\"description\":\"Bytes\","
                  + "\"mimeType\":\"image/png\"}");
      JsonNode text = result.get("resources").get(10);
      assertThat(text)
          .hasToString(
              "{\"uri\":\"test://text\",\"name\":\"text\",\"title\":\"Text\","
                  + "\"description\":\"Some text\",\"mimeType\":\"text/plain\"}");
    }

    @Test
    void cursor_is_invalid_params() {
      send("resources/list", "{\"cursor\":\"abc\"}");

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(error.message()).isEqualTo("Invalid cursor");
    }
  }

  @Nested
  class Reading {

    @Test
    void read_text_validates_against_ReadResourceResult() {
      read("test://text");

      JsonNode result = onlyResult();
      assertThat(validate("ReadResourceResult", result)).isEmpty();
      assertThat(result.get("resultType").asString()).isEqualTo("complete");
      assertThat(result.get("ttlMs").asInt()).isZero();
      assertThat(result.get("cacheScope").asString()).isEqualTo("private");
      assertThat(onlyContents(result))
          .hasToString("{\"uri\":\"test://text\",\"mimeType\":\"text/plain\",\"text\":\"hello\"}");
    }

    @Test
    void read_bytes_is_base64_blob() {
      read("test://bytes");

      JsonNode result = onlyResult();
      assertThat(validate("ReadResourceResult", result)).isEmpty();
      JsonNode contents = onlyContents(result);
      assertThat(contents.get("uri").asString()).isEqualTo("test://bytes");
      assertThat(contents.get("mimeType").asString()).isEqualTo("image/png");
      assertThat(Base64.getDecoder().decode(contents.get("blob").asString())).isEqualTo(PNG);
      assertThat(contents.has("text")).isFalse();
    }

    @Test
    void a_whole_result_is_sent_as_it_is() {
      read("test://whole");

      JsonNode result = onlyResult();
      assertThat(validate("ReadResourceResult", result)).isEmpty();
      assertThat(result.get("ttlMs").asInt()).isEqualTo(1000);
      assertThat(result.get("cacheScope").asString()).isEqualTo("public");
      assertThat(onlyContents(result).get("text").asString()).isEqualTo("as is");
    }

    @Test
    void the_context_is_passed() {
      read("test://contextual");

      assertThat(onlyContents(onlyResult()).get("text").asString()).isEqualTo("with a context");
    }

    @Test
    void unknown_uri_is_invalid_params_with_data_uri() {
      read("test://nope");

      assertResourceNotFound("test://nope");
    }

    @Test
    void resource_not_found_data_is_clews_own_whatever_the_application_mapper() {
      JsonMapper hostile =
          JsonMapper.builder()
              .activateDefaultTyping(
                  BasicPolymorphicTypeValidator.builder().allowIfBaseType(Object.class).build(),
                  DefaultTyping.NON_FINAL)
              .addModule(new SimpleModule().addSerializer(String.class, new Shouting()))
              .build();
      ExceptionTranslators none = new ExceptionTranslators(List.of());
      MethodRegistry own = new MethodRegistry();
      new ResourceHandlers(
              resources,
              new ResourceResultMapper(hostile),
              new HandlerFailures(none, json, hostile),
              json,
              TestReplays.replay(json),
              AppViews.none())
          .registerWith(own);
      MethodHandler read = own.find("resources/read").orElseThrow();
      JsonNode params = json.readTree("{\"uri\":\"test://missing\"}");

      assertThatThrownBy(() -> read.handle(params, CTX, sink))
          .isInstanceOfSatisfying(
              JsonRpcException.class,
              e -> assertThat(e.data()).isEqualTo(json.readTree("{\"uri\":\"test://missing\"}")));
    }

    @Test
    void a_null_return_is_resource_not_found_with_the_requested_uri() {
      read("test://missing");

      assertResourceNotFound("test://missing");
      assertThat(warnings()).isEmpty();
    }

    static Stream<Arguments> malformed_params() {
      return Stream.of(
          arguments(named("a_missing_uri", "{}")),
          arguments(named("a_null_uri", "{\"uri\":null}")),
          arguments(named("a_uri_that_is_not_a_string", "{\"uri\":7}")),
          arguments(named("params_that_are_not_an_object", "[]")));
    }

    @ParameterizedTest
    @MethodSource("malformed_params")
    void malformed_params_are_invalid_params(String params) {
      send("resources/read", params);

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(error.data()).isNull();
    }
  }

  @Nested
  class Templates_listing {

    @Test
    void templates_list_validates_against_ListResourceTemplatesResult() {
      send("resources/templates/list", "{}");

      JsonNode result = onlyResult();
      assertThat(validate("ListResourceTemplatesResult", result)).isEmpty();
      assertThat(result.get("resultType").asString()).isEqualTo("complete");
      assertThat(result.get("ttlMs").asInt()).isZero();
      assertThat(result.get("cacheScope").asString()).isEqualTo("private");
      assertThat(result.has("nextCursor")).isFalse();
      JsonNode templates = result.get("resourceTemplates");
      assertThat(templates).hasSize(5);
      assertThat(templates.get(0))
          .hasToString(
              "{\"uriTemplate\":\"test://template/{id}/data\",\"name\":\"data\","
                  + "\"title\":\"Data\",\"description\":\"Data by id\","
                  + "\"mimeType\":\"application/json\"}");
      assertThat(templates)
          .extracting(t -> t.get("uriTemplate").asString())
          .containsExactly(
              "test://template/{id}/data",
              "missing://{id}",
              "numbers://{n}",
              "files://{bucket}/{+path}",
              "boom://{id}");
    }

    @Test
    void cursor_is_invalid_params() {
      send("resources/templates/list", "{\"cursor\":\"abc\"}");

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(error.message()).isEqualTo("Invalid cursor");
    }
  }

  @Nested
  class Template_reading {

    @Test
    void read_through_template_binds_variables_and_uses_the_requested_uri() {
      read("test://template/123/data");

      JsonNode result = onlyResult();
      assertThat(validate("ReadResourceResult", result)).isEmpty();
      assertThat(onlyContents(result))
          .hasToString(
              "{\"uri\":\"test://template/123/data\",\"mimeType\":\"application/json\","
                  + "\"text\":\"{\\\"id\\\":\\\"123\\\",\\\"context\\\":true}\"}");
    }

    @Test
    void a_reserved_variable_reads_a_multi_segment_path() {
      read("files://docs/guides/setup/install.md");

      assertThat(onlyContents(onlyResult()).get("text").asString())
          .isEqualTo("docs|guides/setup/install.md");
    }

    @Test
    void an_escaped_slash_binds_decoded() {
      read("test://template/a%2Fb/data");

      JsonNode contents = onlyContents(onlyResult());
      assertThat(contents.get("uri").asString()).isEqualTo("test://template/a%2Fb/data");
      assertThat(contents.get("text").asString()).isEqualTo("{\"id\":\"a/b\",\"context\":true}");
    }

    @Test
    void a_static_resource_wins_over_a_template_match() {
      read("test://template/fixed/data");

      assertThat(onlyContents(onlyResult()).get("text").asString()).isEqualTo("static");
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "test://template//data",
          "test://template/%zz/data",
          "test://template/%/data",
          "test://template/%C3/data",
          "test://template/a/b/data"
        })
    void an_awkward_uri_is_resource_not_found_never_internal_error(String uri) {
      read(uri);

      assertResourceNotFound(uri);
      assertThat(warnings()).isEmpty();
    }

    @Test
    void an_over_length_uri_is_resource_not_found() {
      String uri = "files://docs/" + "a".repeat(ResourceRegistry.MAX_TEMPLATE_URI_LENGTH);

      read(uri);

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(error.message()).isEqualTo("Resource not found");
      assertThat(warnings()).isEmpty();
    }

    @Test
    void a_template_returning_null_is_resource_not_found() {
      read("missing://7");

      assertResourceNotFound("missing://7");
      assertThat(warnings()).isEmpty();
    }

    @Test
    void a_value_that_fails_conversion_is_invalid_params_naming_the_variable() {
      read("numbers://twelve");

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(error.message()).isEqualTo("Invalid value for argument 'n'");
      assertThat(error.toString()).doesNotContain("twelve");
      assertThat(warnings()).isEmpty();
    }

    @Test
    void a_converted_value_is_bound() {
      read("numbers://12");

      assertThat(onlyContents(onlyResult()).get("text").asString()).isEqualTo("n=12");
    }

    @Test
    void a_template_failure_is_internal_error_naming_the_template() {
      read("boom://x");

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INTERNAL_ERROR);
      assertThat(error.toString()).doesNotContain("template secret");
      assertThat(warnings())
          .singleElement()
          .satisfies(event ->
              assertThat(event.getFormattedMessage()).contains("resource template 'boom://{id}'"));
    }
  }

  @Nested
  class Failures {

    @Test
    void protocol_exception_from_a_resource_is_sent_as_is() {
      read("test://rejects");

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(error.message()).isEqualTo("Too big");
      assertThat(error.data().get("max").asInt()).isEqualTo(10);
      assertThat(warnings()).isEmpty();
    }

    @Test
    void runtime_exception_is_internal_error_without_its_message() {
      read("test://boom");

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INTERNAL_ERROR);
      assertThat(error.message()).isEqualTo("Internal error");
      assertThat(error.toString()).doesNotContain("resource secret");
      assertThat(warnings())
          .singleElement()
          .satisfies(event ->
              assertThat(event.getFormattedMessage())
                  .contains("resource 'test://boom'")
                  .doesNotContain(HINT));
    }

    @Test
    void clew_tool_exception_is_internal_error_with_hint() {
      read("test://toolish");

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INTERNAL_ERROR);
      assertThat(error.toString()).doesNotContain("tool secret");
      assertThat(warnings())
          .singleElement()
          .satisfies(event ->
              assertThat(event.getFormattedMessage())
                  .contains("resource 'test://toolish'")
                  .contains(HINT));
    }
  }

  @Nested
  class Rendering {

    static Stream<Arguments> null_contents() {
      return Stream.of(
          arguments(named("a_null_contents", "test://holey")),
          arguments(named("a_result_without_contents", "test://result-without-contents")),
          arguments(named("a_result_holding_null_contents", "test://result-holding-null")));
    }

    @ParameterizedTest
    @MethodSource("null_contents")
    void null_contents_are_the_resources_failure_and_a_warning(String uri) {
      read(uri);

      assertThat(onlyError().code()).isEqualTo(ErrorCodes.INTERNAL_ERROR);
      assertThat(warnings())
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getLoggerName()).isEqualTo(HandlerFailures.class.getName());
            assertThat(event.getFormattedMessage())
                .contains("resource '" + uri + "'")
                .contains("null contents");
          });
    }

    @Test
    void a_list_that_fails_while_read_is_the_resources_failure_and_a_warning() {
      read("test://exploding-list");

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INTERNAL_ERROR);
      assertThat(error.toString()).doesNotContain("list secret");
      assertThat(warnings())
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getLoggerName()).isEqualTo(HandlerFailures.class.getName());
            assertThat(event.getFormattedMessage()).contains("resource 'test://exploding-list'");
          });
    }

    @Test
    void a_value_the_wire_cannot_write_is_internal_error_and_a_warning() {
      read("test://exploding-meta");

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INTERNAL_ERROR);
      assertThat(error.toString()).doesNotContain("meta secret");
      assertThat(warnings())
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getLoggerName()).isEqualTo(HandlerFailures.class.getName());
            assertThat(event.getFormattedMessage())
                .contains("resource 'test://exploding-meta'")
                .contains("could not be written");
          });
    }
  }

  @Nested
  class Registration {

    @Test
    void empty_registry_registers_no_methods() {
      MethodRegistry empty = new MethodRegistry();

      handlers(new ResourceRegistry()).registerWith(empty);

      assertThat(empty.find("resources/list")).isEmpty();
      assertThat(empty.find("resources/read")).isEmpty();
    }

    @Test
    void empty_registry_registers_no_templates_list() {
      MethodRegistry empty = new MethodRegistry();

      handlers(new ResourceRegistry()).registerWith(empty);

      assertThat(empty.find("resources/templates/list")).isEmpty();
    }

    @Test
    void a_template_only_server_registers_all_three_methods() {
      ResourceRegistry onlyTemplates = new ResourceRegistry();
      Method m =
          sorted(Templates.class).stream()
              .filter(candidate -> candidate.getName().equals("file"))
              .findFirst()
              .orElseThrow();
      onlyTemplates.register(
          RegisteredResourceTemplate.of(
              ResourceTemplateSignature.of(m, Templates.class, STRINGS), new Templates(), STRINGS));
      MethodRegistry registered = new MethodRegistry();

      handlers(onlyTemplates).registerWith(registered);

      assertThat(registered.find("resources/list")).isPresent();
      assertThat(registered.find("resources/read")).isPresent();
      assertThat(registered.find("resources/templates/list")).isPresent();
    }

    @Test
    void a_resource_only_server_lists_no_templates() {
      ResourceRegistry onlyResources = new ResourceRegistry();
      Method m =
          sorted(Resources.class).stream()
              .filter(candidate -> candidate.getName().equals("text"))
              .findFirst()
              .orElseThrow();
      onlyResources.register(
          RegisteredResource.of(ResourceSignature.of(m, Resources.class), new Resources()));
      MethodRegistry registered = new MethodRegistry();
      handlers(onlyResources).registerWith(registered);
      RecordingSink recorded = new RecordingSink();

      TestEngines.engine(registered)
          .handle(
              new JsonRpcRequest(
                  json.getNodeFactory().numberNode(1),
                  "resources/templates/list",
                  json.readTree("{}")),
              CTX,
              recorded);

      JsonNode result = ((JsonRpcResult) recorded.responses().get(0)).result();
      assertThat(validate("ListResourceTemplatesResult", result)).isEmpty();
      assertThat(result.get("resourceTemplates")).isEmpty();
    }

    @Test
    void resources_methods_on_an_empty_server_are_method_not_found() {
      MethodRegistry empty = new MethodRegistry();
      handlers(new ResourceRegistry()).registerWith(empty);
      RecordingSink recorded = new RecordingSink();

      TestEngines.engine(empty)
          .handle(
              new JsonRpcRequest(
                  json.getNodeFactory().numberNode(1),
                  "resources/read",
                  json.readTree("{\"uri\":\"test://text\"}")),
              CTX,
              recorded);

      assertThat(((JsonRpcError) recorded.responses().get(0)).code())
          .isEqualTo(ErrorCodes.METHOD_NOT_FOUND);
    }
  }

  /** An application serializer that changes every string it writes. */
  static final class Shouting extends StdSerializer<String> {
    Shouting() {
      super(String.class);
    }

    @Override
    public void serialize(String value, JsonGenerator generator, SerializationContext context) {
      generator.writeString(value.toUpperCase(Locale.ROOT));
    }

    @Override
    public void serializeWithType(
        String value,
        JsonGenerator generator,
        SerializationContext context,
        TypeSerializer typeSerializer) {
      serialize(value, generator, context);
    }
  }

  record Context(String context) {}

  /** Counts the reads of {@code swallow://}, which names its step after the read. */
  private static final AtomicInteger READS = new AtomicInteger();

  /** Resources that ask the user a question. */
  public static class AskingResources {

    /**
     * Records a step named after its read, so every retry diverges, then asks. It catches whatever
     * the round throws, and then returns or, with {@code outcome} "throw", throws its own failure.
     */
    @ClewResourceTemplate(uriTemplate = "swallow://{outcome}", description = "Swallowing")
    public String swallowing(
        @Schema(description = "The outcome") String outcome, ClewResourceContext ctx) {
      try {
        ctx.step("step-" + READS.getAndIncrement(), String.class, () -> "v");
        ctx.elicit("user_context", "What context?", Context.class);
      } catch (RuntimeException e) {
        if ("throw".equals(outcome)) {
          throw new IllegalStateException("the resource's own failure", e);
        }
        return "swallowed";
      }
      return "done";
    }

    @ClewResource(uri = "ask://doc", description = "Doc")
    public String doc(ClewResourceContext ctx) {
      return answer(ctx.elicit("user_context", "What context?", Context.class));
    }

    @ClewResource(uri = "ask://other", description = "Other")
    public String other(ClewResourceContext ctx) {
      return answer(ctx.elicit("user_context", "What context?", Context.class));
    }

    @ClewResourceTemplate(uriTemplate = "ask://item/{id}", description = "Item")
    public String item(@Schema(description = "The id") String id, ClewResourceContext ctx) {
      return id + ": " + answer(ctx.elicit("user_context", "What context?", Context.class));
    }

    private static String answer(ElicitResult<Context> result) {
      return result instanceof Accepted<Context> accepted
          ? "Context " + accepted.value().context()
          : "No context";
    }
  }

  @Nested
  class Replay_of_resources_read {

    private static final String ANSWER =
        "{\"user_context\":{\"action\":\"accept\",\"content\":{\"context\":\"billing\"}}}";

    private final MethodRegistry own = new MethodRegistry();
    private final ClewEngine ownEngine = TestEngines.engine(own);

    @BeforeEach
    void register_asking_resources() {
      READS.set(0);
      ResourceRegistry registry = new ResourceRegistry();
      AskingResources bean = new AskingResources();
      for (Method m : sorted(AskingResources.class)) {
        if (m.isAnnotationPresent(ClewResource.class)) {
          registry.register(
              RegisteredResource.of(ResourceSignature.of(m, AskingResources.class), bean));
        } else if (m.isAnnotationPresent(ClewResourceTemplate.class)) {
          registry.register(
              RegisteredResourceTemplate.of(
                  ResourceTemplateSignature.of(m, AskingResources.class, STRINGS), bean, STRINGS));
        }
      }
      handlers(registry).registerWith(own);
    }

    private void readAs(String params) {
      ownEngine.handle(
          new JsonRpcRequest(
              json.getNodeFactory().numberNode(7), "resources/read", json.readTree(params)),
          RequestContext.of(
              new RequestMeta(
                  ProtocolVersion.CURRENT,
                  (ObjectNode) json.readTree("{\"elicitation\":{}}"),
                  null)),
          sink);
    }

    private String retry(String uri, String state) {
      return "{\"uri\":\"%s\",\"requestState\":\"%s\",\"inputResponses\":%s}"
          .formatted(uri, state, ANSWER);
    }

    private String firstState(String uri) {
      readAs("{\"uri\":\"" + uri + "\"}");
      String state = onlyResult().get("requestState").stringValue();
      sink.responses().clear();
      return state;
    }

    @Test
    void resource_elicit_returns_input_required_and_retry_reads() {
      readAs("{\"uri\":\"ask://doc\"}");
      JsonNode first = onlyResult();
      assertThat(first.get("resultType").stringValue()).isEqualTo("input_required");
      assertThat(first.get("inputRequests").get("user_context").get("method").stringValue())
          .isEqualTo("elicitation/create");
      String state = first.get("requestState").stringValue();
      sink.responses().clear();

      readAs(retry("ask://doc", state));

      JsonNode result = onlyResult();
      assertThat(validate("ReadResourceResult", result)).isEmpty();
      assertThat(result.at("/contents/0/text").stringValue()).isEqualTo("Context billing");
    }

    @Test
    void a_template_resource_keeps_its_variables_across_the_retry() {
      String state = firstState("ask://item/42");

      readAs(retry("ask://item/42", state));

      assertThat(onlyResult().at("/contents/0/text").stringValue())
          .isEqualTo("42: Context billing");
    }

    @Test
    void a_swallowed_suspension_still_returns_input_required() {
      readAs("{\"uri\":\"swallow://return\"}");

      assertThat(onlyResult().get("resultType").stringValue()).isEqualTo("input_required");
    }

    @Test
    void a_swallowed_suspension_then_the_resources_own_failure_still_returns_input_required() {
      readAs("{\"uri\":\"swallow://throw\"}");

      assertThat(onlyResult().get("resultType").stringValue()).isEqualTo("input_required");
      assertThat(warnings()).isEmpty();
    }

    @Test
    void a_swallowed_divergence_is_still_invalid_params() {
      String state = firstState("swallow://return");

      readAs(retry("swallow://return", state));

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(error.message())
          .isEqualTo(
              "Replay diverged at journal entry 0: expected step 'step-0', reached step 'step-1'");
    }

    @Test
    void the_rounds_recorded_divergence_wins_over_the_resources_own_failure() {
      String state = firstState("swallow://throw");

      readAs(retry("swallow://throw", state));

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(error.message()).startsWith("Replay diverged at journal entry 0");
      assertThat(warnings()).isEmpty();
    }

    @Test
    void resource_state_for_other_uri_is_rejected() {
      String state = firstState("ask://doc");

      readAs(retry("ask://other", state));

      JsonRpcError error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(error.message()).isEqualTo("requestState does not match this request");
    }
  }
}
