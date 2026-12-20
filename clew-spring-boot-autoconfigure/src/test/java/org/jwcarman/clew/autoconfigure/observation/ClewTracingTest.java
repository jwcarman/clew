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
package org.jwcarman.clew.autoconfigure.observation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.handler.PropagatingReceiverTracingObservationHandler;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.servlet.Filter;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Predicate;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewContext;
import org.jwcarman.clew.api.ClewPrompt;
import org.jwcarman.clew.api.ClewTask;
import org.jwcarman.clew.api.ClewTool;
import org.jwcarman.clew.api.ClewToolException;
import org.jwcarman.clew.autoconfigure.ClewEngineAutoConfiguration;
import org.jwcarman.clew.autoconfigure.ClewTestRunners;
import org.jwcarman.clew.autoconfigure.http.ClewHttpAutoConfiguration;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.jwcarman.clew.stdio.StdioSettings;
import org.jwcarman.clew.stdio.StdioTransport;
import org.slf4j.LoggerFactory;
import org.slf4j.bridge.SLF4JBridgeHandler;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.micrometer.observation.autoconfigure.ObservationAutoConfiguration;
import org.springframework.boot.micrometer.tracing.autoconfigure.MicrometerTracingAutoConfiguration;
import org.springframework.boot.micrometer.tracing.opentelemetry.autoconfigure.OpenTelemetryTracingAutoConfiguration;
import org.springframework.boot.opentelemetry.autoconfigure.OpenTelemetrySdkAutoConfiguration;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.WebMvcObservationAutoConfiguration;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * clew's MCP spans on Boot's real OpenTelemetry tracing, read back from an in-memory exporter. The
 * harness here (the runners, {@link #spansNamed}, {@link #post}) is shared by every tracing test.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewTracingTest {

  private static final String TOOL_SPAN = "tools/call greet";

  /** The client's trace context, as a client would put it in {@code _meta} or a header. */
  private static final String CLIENT_TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";

  private static final String CLIENT_SPAN_ID = "00f067aa0ba902b7";

  private static final String TRACEPARENT = "00-" + CLIENT_TRACE_ID + "-" + CLIENT_SPAN_ID + "-01";

  /** A trace context in an HTTP header, unrelated to the one in {@code _meta}. */
  private static final String HEADER_TRACE_ID = "0af7651916cd43dd8448eb211c80319c";

  private static final String HEADER_SPAN_ID = "b7ad6b7169203331";

  private static final String HEADER_TRACEPARENT =
      "00-" + HEADER_TRACE_ID + "-" + HEADER_SPAN_ID + "-01";

  /** Boot's own receiver handler bean, which clew's must not switch off. */
  private static final String BOOTS_RECEIVER_HANDLER =
      "propagatingReceiverTracingObservationHandler";

  @BeforeAll
  static void routeJulToLogback() {
    // The OpenTelemetry SDK logs through java.util.logging: an INFO each time a context closes and
    // its tracer provider is shut down a second time. Route it to logback, which shows WARN and up.
    SLF4JBridgeHandler.removeHandlersForRootLogger();
    SLF4JBridgeHandler.install();
  }

  @AfterAll
  static void restoreJul() {
    SLF4JBridgeHandler.uninstall();
  }

  /** A tool to call. */
  public static class Greeter {
    @ClewTool(description = "Greet")
    public String greet(@Schema(description = "The name") String name) {
      return "Hello, " + name;
    }
  }

  /** A tool that fails as the model can see, and a prompt that fails as it cannot. */
  public static class Failers {
    @ClewTool(description = "Failing")
    public String failing() {
      throw new ClewToolException("The order is gone");
    }

    @ClewPrompt(description = "Crashing")
    public String crashing() {
      throw new IllegalStateException("the cause stays in the log");
    }
  }

  /** A task tool of two steps, which logs from its round. */
  public static class Surveyor {
    @ClewTool(description = "Survey")
    @ClewTask
    public String survey(ClewContext ctx) {
      LoggerFactory.getLogger(Surveyor.class).warn("surveying");
      String first = ctx.step("forecast", String.class, () -> "rain");
      return first + ctx.step("tides", String.class, () -> "high");
    }
  }

  /** A {@code tools/call greet} whose {@code _meta} also carries {@code extraMeta}, if any. */
  private static String call(String extraMeta) {
    return "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"greet\","
        + "\"arguments\":{\"name\":\"obs\"},\"_meta\":{"
        + extraMeta
        + "\"io.modelcontextprotocol/protocolVersion\":\""
        + ProtocolVersion.CURRENT
        + "\",\"io.modelcontextprotocol/clientCapabilities\":{}}}}\n";
  }

  private static final String CALL = call("");

  private static final String CALL_WITH_TRACEPARENT =
      call("\"traceparent\":\"" + TRACEPARENT + "\",");

  private static final String CALL_WITH_BAGGAGE_ONLY = call("\"baggage\":\"tenant=acme\",");

  /** Boot's observation registry, its OpenTelemetry SDK and tracing, and clew's tracing. */
  private static final AutoConfigurations TRACING =
      AutoConfigurations.of(
          ObservationAutoConfiguration.class,
          OpenTelemetrySdkAutoConfiguration.class,
          OpenTelemetryTracingAutoConfiguration.class,
          MicrometerTracingAutoConfiguration.class,
          ClewEngineAutoConfiguration.class,
          ClewMetricsAutoConfiguration.class,
          ClewTracingAutoConfiguration.class);

  /** Every span sampled, and exported soon after it ends rather than after the 5s default. */
  private static final String[] TRACING_PROPERTIES = {
    "management.tracing.sampling.probability=1.0",
    "management.opentelemetry.tracing.export.schedule-delay=10ms",
    "clew.replay.active-key=" + "A".repeat(43) + "="
  };

  /**
   * A web application traced end to end: Boot's server observation filter makes the HTTP span, and
   * clew serves {@code /mcp} with one tool. Every span is exported to the {@link
   * InMemorySpanExporter} bean.
   */
  private WebApplicationContextRunner traced() {
    return ClewTestRunners.webApplicationContext()
        .withConfiguration(TRACING)
        .withConfiguration(
            AutoConfigurations.of(
                ClewHttpAutoConfiguration.class,
                DispatcherServletAutoConfiguration.class,
                WebMvcAutoConfiguration.class,
                WebMvcObservationAutoConfiguration.class))
        .withPropertyValues(TRACING_PROPERTIES)
        .withBean(InMemorySpanExporter.class, InMemorySpanExporter::create)
        .withBean(Greeter.class);
  }

  /**
   * The traced application without a web server; its stdio transport is served by {@link #serve}.
   */
  private ApplicationContextRunner tracedStdio() {
    return ClewTestRunners.applicationContext()
        .withConfiguration(TRACING)
        .withPropertyValues(TRACING_PROPERTIES)
        .withBean(InMemorySpanExporter.class, InMemorySpanExporter::create)
        .withBean(Greeter.class);
  }

  /** MockMvc on the context, behind Boot's server observation filter, as a servlet container is. */
  private static MockMvc mockMvc(WebApplicationContext context) {
    Filter filter = context.getBean(FilterRegistrationBean.class).getFilter();
    return MockMvcBuilders.webAppContextSetup(context).addFilters(filter).build();
  }

  /** A POST of {@code body} to {@code /mcp}, as a client sends it. */
  private static MockHttpServletRequestBuilder request(String body) {
    return request("tools/call", "greet", body);
  }

  /** A POST of {@code body}, which names {@code method} and {@code name}, to {@code /mcp}. */
  private static MockHttpServletRequestBuilder request(String method, String name, String body) {
    return MockMvcRequestBuilders.post("/mcp")
        .contentType(MediaType.APPLICATION_JSON)
        .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
        .header("MCP-Protocol-Version", ProtocolVersion.CURRENT)
        .header("Mcp-Method", method)
        .header("Mcp-Name", name)
        .content(body);
  }

  /** POSTs {@code body} to {@code /mcp} and follows the async dispatch to the end. */
  private static MvcResult post(MockMvc mvc, String body) throws Exception {
    return perform(mvc, request(body));
  }

  /** Performs the request and follows the async dispatch to the end. */
  private static MvcResult perform(MockMvc mvc, MockHttpServletRequestBuilder request)
      throws Exception {
    MvcResult result = mvc.perform(request).andReturn();
    while (result.getRequest().isAsyncStarted()) {
      result.getAsyncResult(TimeUnit.SECONDS.toMillis(5));
      result = mvc.perform(asyncDispatch(result)).andReturn();
    }
    return result;
  }

  /** Serves {@code input} over a stdio transport on the context's own engine, until it ends. */
  private static void serve(AssertableApplicationContext context, String input) {
    StdioTransport transport =
        new StdioTransport(
            context.getBean(ClewEngine.class),
            JsonRpcCodec.wireMapper(),
            new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)),
            new ByteArrayOutputStream(),
            new StdioSettings(1_000_000, Duration.ofSeconds(5)));
    transport.run();
    transport.close();
  }

  /** The exported spans named {@code name}, once there is at least one: export is batched. */
  private static List<SpanData> spansNamed(InMemorySpanExporter exporter, String name) {
    return spansWhere(exporter, name::equals);
  }

  /** The exported spans whose names match, once there is at least one. */
  private static List<SpanData> spansWhere(InMemorySpanExporter exporter, Predicate<String> name) {
    return await()
        .atMost(Duration.ofSeconds(10))
        .until(
            () ->
                exporter.getFinishedSpanItems().stream()
                    .filter(span -> name.test(span.getName()))
                    .toList(),
            spans -> !spans.isEmpty());
  }

  /** The one span named {@code name}. */
  private static SpanData one(InMemorySpanExporter exporter, String name) {
    List<SpanData> spans = spansNamed(exporter, name);
    assertThat(spans).hasSize(1);
    return spans.getFirst();
  }

  /** The one HTTP server span of a POST, which Boot's filter makes. */
  private static SpanData httpSpan(InMemorySpanExporter exporter) {
    List<SpanData> spans = spansWhere(exporter, name -> name.startsWith("http post"));
    assertThat(spans).hasSize(1);
    return spans.getFirst();
  }

  @Nested
  class Parent_and_link {

    @Test
    void without_meta_context_the_http_span_is_the_parent_and_there_is_no_link() {
      traced()
          .run(context -> {
            post(mockMvc(context), CALL);
            InMemorySpanExporter exporter = context.getBean(InMemorySpanExporter.class);

            SpanData mcp = one(exporter, TOOL_SPAN);
            SpanData http = httpSpan(exporter);
            assertThat(mcp.getTraceId()).isEqualTo(http.getTraceId());
            assertThat(mcp.getParentSpanId()).isEqualTo(http.getSpanId());
            assertThat(mcp.getLinks()).isEmpty();
          });
    }

    @Test
    void with_meta_context_the_client_span_is_the_parent_and_the_http_span_is_linked() {
      traced()
          .run(context -> {
            post(mockMvc(context), CALL_WITH_TRACEPARENT);
            InMemorySpanExporter exporter = context.getBean(InMemorySpanExporter.class);

            SpanData mcp = one(exporter, TOOL_SPAN);
            SpanData http = httpSpan(exporter);
            assertThat(mcp.getTraceId()).isEqualTo(CLIENT_TRACE_ID);
            assertThat(mcp.getParentSpanId()).isEqualTo(CLIENT_SPAN_ID);
            assertThat(mcp.getLinks())
                .singleElement()
                .satisfies(link -> {
                  assertThat(link.getSpanContext().getTraceId()).isEqualTo(http.getTraceId());
                  assertThat(link.getSpanContext().getSpanId()).isEqualTo(http.getSpanId());
                });
          });
    }

    @Test
    void the_http_span_still_joins_a_traceparent_header() {
      traced()
          .run(context -> {
            perform(mockMvc(context), request(CALL).header("traceparent", HEADER_TRACEPARENT));
            InMemorySpanExporter exporter = context.getBean(InMemorySpanExporter.class);

            SpanData http = httpSpan(exporter);
            assertThat(http.getTraceId()).isEqualTo(HEADER_TRACE_ID);
            assertThat(http.getParentSpanId()).isEqualTo(HEADER_SPAN_ID);
            assertThat(one(exporter, TOOL_SPAN).getParentSpanId()).isEqualTo(http.getSpanId());
          });
    }

    @Test
    void boots_receiver_handler_and_clews_are_both_registered() {
      traced()
          .run(context ->
              assertThat(context.getBeansOfType(PropagatingReceiverTracingObservationHandler.class))
                  .containsOnlyKeys(
                      BOOTS_RECEIVER_HANDLER, "clewReceiverTracingObservationHandler"));
    }

    @Test
    void a_baggage_only_meta_has_the_http_span_as_parent_and_no_link() {
      traced()
          .run(context -> {
            post(mockMvc(context), CALL_WITH_BAGGAGE_ONLY);
            InMemorySpanExporter exporter = context.getBean(InMemorySpanExporter.class);

            SpanData mcp = one(exporter, TOOL_SPAN);
            assertThat(mcp.getParentSpanId()).isEqualTo(httpSpan(exporter).getSpanId());
            assertThat(mcp.getLinks()).isEmpty();
          });
    }
  }

  /** A call of {@code method} on {@code name}, with the arguments of {@code params}. */
  private static String callOf(String method, String name) {
    return "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\""
        + method
        + "\",\"params\":{\"name\":\""
        + name
        + "\",\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\""
        + ProtocolVersion.CURRENT
        + "\",\"io.modelcontextprotocol/clientCapabilities\":{}}}}\n";
  }

  /** The one span of a call of {@code method} on {@code name}, exported. */
  private SpanData spanOf(String method, String name) throws Exception {
    return spanOf(method, name, method + " " + name);
  }

  /** The one span, named {@code spanName}, of a call of {@code method} on {@code name}. */
  private SpanData spanOf(String method, String name, String spanName) throws Exception {
    AtomicReference<SpanData> span = new AtomicReference<>();
    traced()
        .withBean(Failers.class)
        .run(context -> {
          perform(mockMvc(context), request(method, name, callOf(method, name)));
          span.set(one(context.getBean(InMemorySpanExporter.class), spanName));
        });
    return span.get();
  }

  @Nested
  class Status {

    @Test
    void an_internal_error_is_status_error_described_by_its_message() throws Exception {
      SpanData span = spanOf("prompts/get", "crashing");

      assertThat(span.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
      assertThat(span.getStatus().getDescription()).isEqualTo("Internal error");
      assertThat(span.getAttributes().get(AttributeKey.stringKey("error.type")))
          .isEqualTo("-32603");
      assertThat(span.getAttributes().get(AttributeKey.stringKey("rpc.status_code")))
          .isEqualTo("-32603");
    }

    @Test
    void an_is_error_result_is_status_error_without_a_description() throws Exception {
      SpanData span = spanOf("tools/call", "failing");

      assertThat(span.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
      assertThat(span.getStatus().getDescription()).isEmpty();
      assertThat(span.getAttributes().get(AttributeKey.stringKey("error.type")))
          .isEqualTo("_OTHER");
    }

    @Test
    void an_unknown_tool_leaves_the_status_unset() throws Exception {
      SpanData span = spanOf("tools/call", "nothing", "tools/call");

      assertThat(span.getStatus().getStatusCode()).isEqualTo(StatusCode.UNSET);
      assertThat(span.getAttributes().get(AttributeKey.stringKey("rpc.status_code")))
          .isEqualTo("-32602");
      assertThat(span.getAttributes().get(AttributeKey.stringKey("error.type"))).isNull();
    }

    @Test
    void a_success_leaves_the_status_unset_and_has_no_error_type() {
      traced()
          .run(context -> {
            post(mockMvc(context), CALL);

            SpanData span = one(context.getBean(InMemorySpanExporter.class), TOOL_SPAN);
            assertThat(span.getStatus().getStatusCode()).isEqualTo(StatusCode.UNSET);
            assertThat(span.getAttributes().get(AttributeKey.stringKey("error.type"))).isNull();
          });
    }
  }

  @Nested
  class Client_address {

    private static final AttributeKey<String> ADDRESS = AttributeKey.stringKey("client.address");
    private static final AttributeKey<Long> PORT = AttributeKey.longKey("client.port");

    @Test
    void the_http_span_has_network_protocol_name_and_version() {
      traced()
          .run(context -> {
            post(mockMvc(context), CALL);

            SpanData span = one(context.getBean(InMemorySpanExporter.class), TOOL_SPAN);
            assertThat(span.getAttributes().get(AttributeKey.stringKey("network.protocol.name")))
                .isEqualTo("http");
            assertThat(span.getAttributes().get(AttributeKey.stringKey("network.protocol.version")))
                .isEqualTo("1.1");
          });
    }

    @Test
    void off_by_default_no_client_attributes() {
      traced()
          .run(context -> {
            post(mockMvc(context), CALL);

            SpanData span = one(context.getBean(InMemorySpanExporter.class), TOOL_SPAN);
            assertThat(span.getAttributes().get(ADDRESS)).isNull();
            assertThat(span.getAttributes().get(PORT)).isNull();
            assertThat(span.getAttributes().get(AttributeKey.stringKey("client.port"))).isNull();
          });
    }

    @Test
    void opted_in_the_span_has_client_address_and_an_integer_port() {
      traced()
          .withPropertyValues("clew.observability.record-client-address=true")
          .run(context -> {
            post(mockMvc(context), CALL);

            SpanData span = one(context.getBean(InMemorySpanExporter.class), TOOL_SPAN);
            assertThat(span.getAttributes().get(ADDRESS)).isEqualTo("127.0.0.1");
            assertThat(span.getAttributes().get(PORT)).isNotNull();
            assertThat(span.getAttributes().get(AttributeKey.stringKey("client.port"))).isNull();
          });
    }

    @Test
    void opted_in_an_unknown_port_leaves_client_port_absent() {
      traced()
          .withPropertyValues("clew.observability.record-client-address=true")
          .run(context -> {
            perform(
                mockMvc(context),
                request(CALL)
                    .with(request -> {
                      request.setRemotePort(-1);
                      return request;
                    }));

            SpanData span = one(context.getBean(InMemorySpanExporter.class), TOOL_SPAN);
            assertThat(span.getAttributes().get(ADDRESS)).isEqualTo("127.0.0.1");
            assertThat(span.getAttributes().get(PORT)).isNull();
          });
    }

    @Test
    void opted_in_stdio_still_has_no_client_attributes() {
      tracedStdio()
          .withPropertyValues("clew.observability.record-client-address=true")
          .run(context -> {
            serve(context, CALL);

            SpanData span = one(context.getBean(InMemorySpanExporter.class), TOOL_SPAN);
            assertThat(span.getAttributes().get(ADDRESS)).isNull();
            assertThat(span.getAttributes().get(PORT)).isNull();
            assertThat(span.getAttributes().get(AttributeKey.stringKey("network.protocol.name")))
                .isNull();
            assertThat(span.getAttributes().get(AttributeKey.stringKey("network.protocol.version")))
                .isNull();
            assertThat(span.getAttributes().get(AttributeKey.stringKey("network.transport")))
                .isEqualTo("pipe");
          });
    }
  }

  @Nested
  class Stdio {

    @Test
    void without_meta_context_the_span_is_a_root() {
      tracedStdio()
          .run(context -> {
            serve(context, CALL);

            SpanData mcp = one(context.getBean(InMemorySpanExporter.class), TOOL_SPAN);
            assertThat(mcp.getParentSpanContext().isValid()).isFalse();
            assertThat(mcp.getLinks()).isEmpty();
          });
    }

    @Test
    void with_meta_context_the_client_span_is_the_parent_and_nothing_is_linked() {
      tracedStdio()
          .run(context -> {
            serve(context, CALL_WITH_TRACEPARENT);

            SpanData mcp = one(context.getBean(InMemorySpanExporter.class), TOOL_SPAN);
            assertThat(mcp.getTraceId()).isEqualTo(CLIENT_TRACE_ID);
            assertThat(mcp.getParentSpanId()).isEqualTo(CLIENT_SPAN_ID);
            assertThat(mcp.getLinks()).isEmpty();
          });
    }
  }

  @Nested
  class Tasks {

    private static final String TASKS = "io.modelcontextprotocol/tasks";

    private static final String SURVEY =
        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"survey\","
            + "\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\""
            + ProtocolVersion.CURRENT
            + "\",\"io.modelcontextprotocol/clientCapabilities\":{\"extensions\":{\""
            + TASKS
            + "\":{}}}}}}\n";

    /** Runs the survey task over HTTP, and checks the exported spans once its round has ended. */
    private void surveyed(Consumer<List<SpanData>> check) {
      traced()
          .withBean(Surveyor.class)
          .run(context -> {
            perform(mockMvc(context), request("tools/call", "survey", SURVEY));
            InMemorySpanExporter exporter = context.getBean(InMemorySpanExporter.class);
            spansNamed(exporter, "clew.task.round survey");
            spansWhere(exporter, name -> name.equals("clew.step tides"));
            check.accept(exporter.getFinishedSpanItems());
          });
    }

    @Test
    void a_round_is_a_root_span() {
      surveyed(spans -> {
        SpanData round = named(spans, "clew.task.round survey").getFirst();
        assertThat(round.getParentSpanContext().isValid()).isFalse();
      });
    }

    @Test
    void steps_are_children_of_their_round() {
      surveyed(spans -> {
        SpanData round = named(spans, "clew.task.round survey").getFirst();
        List<SpanData> steps =
            spans.stream().filter(s -> s.getName().startsWith("clew.step ")).toList();
        assertThat(steps)
            .extracting(SpanData::getName)
            .containsExactlyInAnyOrder("clew.step forecast", "clew.step tides");
        assertThat(steps)
            .allSatisfy(step -> {
              assertThat(step.getParentSpanId()).isEqualTo(round.getSpanId());
              assertThat(step.getTraceId()).isEqualTo(round.getTraceId());
            });
      });
    }

    @Test
    void the_round_logs_with_the_new_mdc_keys() {
      Logger logger = (Logger) LoggerFactory.getLogger(Surveyor.class);
      ListAppender<ILoggingEvent> logs = new ListAppender<>();
      logs.start();
      logger.addAppender(logs);
      try {
        surveyed(spans -> {});
      } finally {
        logger.detachAppender(logs);
      }

      // The tool's first execution starts on the request, which has no task keys; the round
      // that runs it as a task is the one without request keys.
      List<ILoggingEvent> roundEvents =
          logs.list.stream()
              .filter(event -> !event.getMDCPropertyMap().containsKey("jsonrpc.request.id"))
              .toList();
      assertThat(roundEvents)
          .isNotEmpty()
          .allSatisfy(event ->
              assertThat(event.getMDCPropertyMap())
                  .containsKey("clew.task.id")
                  .containsEntry("gen_ai.tool.name", "survey"));
      assertThat(logs.list)
          .allSatisfy(event ->
              assertThat(event.getMDCPropertyMap().keySet())
                  .noneMatch(key -> key.startsWith("mcp.task")));
    }

    private static List<SpanData> named(List<SpanData> spans, String name) {
      List<SpanData> found = spans.stream().filter(s -> s.getName().equals(name)).toList();
      assertThat(found).hasSize(1);
      return found;
    }
  }

  @Nested
  class Without_a_tracer {

    @Test
    void no_handler_without_a_tracer() {
      ClewTestRunners.applicationContext()
          .withConfiguration(
              AutoConfigurations.of(
                  ObservationAutoConfiguration.class,
                  ClewEngineAutoConfiguration.class,
                  ClewTracingAutoConfiguration.class))
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(ClewReceiverTracingObservationHandler.class);
          });
    }

    @Test
    void no_handler_without_micrometer_tracing() {
      ClewTestRunners.applicationContext()
          .withConfiguration(
              AutoConfigurations.of(
                  ObservationAutoConfiguration.class,
                  ClewEngineAutoConfiguration.class,
                  ClewTracingAutoConfiguration.class))
          .withClassLoader(new FilteredClassLoader(Tracer.class))
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean("clewReceiverTracingObservationHandler");
          });
    }
  }
}
