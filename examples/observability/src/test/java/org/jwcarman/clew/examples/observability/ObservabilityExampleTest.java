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
package org.jwcarman.clew.examples.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.boot.test.context.SpringBootTest.WebEnvironment.RANDOM_PORT;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.data.LinkData;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.net.URI;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.examples.support.McpResponse;
import org.jwcarman.clew.examples.support.McpTestClient;
import org.jwcarman.clew.examples.support.TestKeys;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The spans and meters of each shape of request the dashboard shows, read from an in-memory span
 * exporter and the meter registry. No Docker: nothing is exported over OTLP.
 */
@SpringBootTest(
    webEnvironment = RANDOM_PORT,
    properties = {
      "spring.main.banner-mode=off",
      "logging.level.root=WARN",
      "management.otlp.metrics.export.enabled=false",
      "management.tracing.export.otlp.enabled=false",
      "management.logging.export.otlp.enabled=false",
      "management.opentelemetry.tracing.export.schedule-delay=10ms"
    })
@AutoConfigureTracing
@AutoConfigureMetrics
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ObservabilityExampleTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Duration DEADLINE = Duration.ofSeconds(10);
  private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
  private static final String PARENT_SPAN_ID = "00f067aa0ba902b7";

  private static final AttributeKey<String> TOOL = AttributeKey.stringKey("gen_ai.tool.name");
  private static final AttributeKey<String> PROMPT = AttributeKey.stringKey("gen_ai.prompt.name");
  private static final AttributeKey<String> OPERATION =
      AttributeKey.stringKey("gen_ai.operation.name");
  private static final AttributeKey<String> ERROR_TYPE = AttributeKey.stringKey("error.type");
  private static final AttributeKey<String> STATUS_CODE = AttributeKey.stringKey("rpc.status_code");
  private static final AttributeKey<String> URI_KEY = AttributeKey.stringKey("mcp.resource.uri");

  @TestConfiguration
  static class Spans {
    @Bean
    InMemorySpanExporter spanExporter() {
      return InMemorySpanExporter.create();
    }
  }

  @DynamicPropertySource
  static void replayKey(DynamicPropertyRegistry registry) {
    registry.add(TestKeys.ENCRYPTION_KEY_PROPERTY, () -> TestKeys.ENCRYPTION_KEY);
  }

  @LocalServerPort private int port;

  @Autowired private InMemorySpanExporter exporter;

  @Autowired private MeterRegistry meters;

  private McpTestClient client;

  @BeforeEach
  void connect() {
    exporter.reset();
    client = new McpTestClient(URI.create("http://localhost:" + port + "/mcp"));
  }

  @Nested
  class Tools {

    @Test
    void a_success_is_unset_with_tool_keys_and_no_error_type() {
      client.callTool("check_conditions", Map.of("trailId", "heron-marsh"));

      SpanData span = awaitSpan("tools/call check_conditions");

      assertThat(span.getKind()).isEqualTo(SpanKind.SERVER);
      assertThat(span.getStatus().getStatusCode()).isEqualTo(StatusCode.UNSET);
      assertThat(attribute(span, TOOL)).isEqualTo("check_conditions");
      assertThat(attribute(span, OPERATION)).isEqualTo("execute_tool");
      assertThat(attribute(span, "network.transport")).isEqualTo("tcp");
      assertThat(attribute(span, "network.protocol.name")).isEqualTo("http");
      assertThat(attribute(span, "mcp.protocol.version")).isNotBlank();
      assertThat(span.getAttributes().asMap().keySet())
          .extracting(AttributeKey::getKey)
          .doesNotContain("error.type", "jsonrpc.protocol.version", "client.address");
    }

    @Test
    void an_is_error_result_is_error_other() {
      JsonNode result = client.callTool("check_conditions", Map.of("trailId", "nowhere")).result();

      SpanData span = awaitSpan("tools/call check_conditions");

      assertThat(result.path("isError").asBoolean()).isTrue();
      assertThat(span.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
      assertThat(span.getStatus().getDescription()).isEmpty();
      assertThat(attribute(span, ERROR_TYPE)).isEqualTo("_OTHER");
    }

    @Test
    void a_protocol_error_is_error_with_its_code_and_message() {
      McpResponse response = client.callTool("read_gauge", Map.of("gaugeId", "broken"));

      SpanData span = awaitSpan("tools/call read_gauge");

      assertThat(response.error().path("code").asInt()).isEqualTo(ConditionTools.GAUGE_OFFLINE);
      assertThat(span.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
      assertThat(span.getStatus().getDescription()).isEqualTo("Gauge offline");
      assertThat(attribute(span, ERROR_TYPE)).isEqualTo("1001");
      assertThat(attribute(span, STATUS_CODE)).isEqualTo("1001");
    }

    @Test
    void an_unknown_tool_is_unset_with_status_code_only() {
      McpResponse response = client.callTool("summon_helicopter", Map.of());

      SpanData span = awaitSpan("tools/call");

      assertThat(response.error().path("code").asInt()).isEqualTo(-32602);
      assertThat(span.getStatus().getStatusCode()).isEqualTo(StatusCode.UNSET);
      assertThat(attribute(span, STATUS_CODE)).isEqualTo("-32602");
      assertThat(span.getAttributes().get(ERROR_TYPE)).isNull();
      assertThat(span.getAttributes().get(TOOL)).isNull();
    }

    @Test
    void steps_are_named_children_of_the_call() {
      client.callTool("plan_route", Map.of("trailId", "cinder-ridge"));

      SpanData call = awaitSpan("tools/call plan_route");
      SpanData forecast = awaitSpan("clew.step forecast");
      SpanData route = awaitSpan("clew.step route");

      assertThat(forecast.getParentSpanId()).isEqualTo(call.getSpanId());
      assertThat(route.getParentSpanId()).isEqualTo(call.getSpanId());
      assertThat(attribute(route, "clew.step.name")).isEqualTo("route");
    }
  }

  @Nested
  class Prompts_and_resources {

    @Test
    void a_prompt_is_named() {
      client.getPrompt("trip_briefing", Map.of("trailId", "heron-marsh"));

      SpanData span = awaitSpan("prompts/get trip_briefing");

      assertThat(attribute(span, PROMPT)).isEqualTo("trip_briefing");
      assertThat(span.getAttributes().get(OPERATION)).isNull();
    }

    @Test
    void a_completion_names_its_prompt() {
      ObjectNode params = JSON.createObjectNode();
      params.putObject("ref").put("type", "ref/prompt").put("name", "trip_briefing");
      params.putObject("argument").put("name", "trailId").put("value", "he");

      JsonNode result = client.send("completion/complete", null, params).result();

      assertThat(result.at("/completion/values/0").asString()).isEqualTo("heron-marsh");
      assertThat(attribute(awaitSpan("completion/complete trip_briefing"), PROMPT))
          .isEqualTo("trip_briefing");
    }

    @Test
    void a_resource_read_carries_its_uri_not_in_its_name() {
      client.readResource("trailhead://notices");

      assertThat(attribute(awaitSpan("resources/read"), URI_KEY)).isEqualTo("trailhead://notices");
    }

    @Test
    void a_template_read_carries_its_uri_not_in_its_name() {
      client.readResource("trailhead://trails/cinder-ridge");

      assertThat(attribute(awaitSpan("resources/read"), URI_KEY))
          .isEqualTo("trailhead://trails/cinder-ridge");
    }
  }

  @Nested
  class Tasks {

    @Test
    void a_round_is_a_root_with_step_children() {
      String taskId =
          client
              .callTool("survey_trail", Map.of("trailId", "heron-marsh", "checkpoints", 2))
              .result()
              .path("taskId")
              .asString();
      assertThat(client.awaitTask(taskId).path("status").asString()).isEqualTo("completed");

      SpanData round = awaitSpan("clew.task.round survey_trail");
      List<SpanData> steps =
          awaitSpans(span -> span.getName().startsWith("clew.step checkpoint-"), 2);

      assertThat(round.getParentSpanContext().isValid()).isFalse();
      assertThat(attribute(round, TOOL)).isEqualTo("survey_trail");
      assertThat(steps)
          .extracting(SpanData::getName)
          .containsExactlyInAnyOrder("clew.step checkpoint-1", "clew.step checkpoint-2");
      assertThat(steps)
          .allSatisfy(step -> assertThat(step.getParentSpanId()).isEqualTo(round.getSpanId()));
    }

    @Test
    void a_survey_of_an_unknown_trail_ends_its_round_failed() {
      String taskId =
          client
              .callTool("survey_trail", Map.of("trailId", "lost-canyon", "checkpoints", 2))
              .result()
              .path("taskId")
              .asString();

      JsonNode task = client.awaitTask(taskId);

      assertThat(task.path("status").asString()).isEqualTo("failed");
      await()
          .atMost(DEADLINE)
          .until(
              () ->
                  meters
                      .find("clew.task.round.duration")
                      .tag("clew.task.outcome", "failed")
                      .timer(),
              timer -> timer != null && timer.count() > 0);
    }
  }

  @Nested
  class Trace_context {

    @Test
    void a_meta_parent_is_used_and_the_http_span_is_linked() {
      ObjectNode params = JSON.createObjectNode();
      params.put("name", "check_conditions");
      params.putObject("arguments").put("trailId", "heron-marsh");
      params.putObject("_meta").put("traceparent", "00-" + TRACE_ID + "-" + PARENT_SPAN_ID + "-01");

      client.send("tools/call", "check_conditions", params);

      SpanData span = awaitSpan("tools/call check_conditions");
      assertThat(span.getTraceId()).isEqualTo(TRACE_ID);
      assertThat(span.getParentSpanId()).isEqualTo(PARENT_SPAN_ID);
      assertThat(span.getLinks()).hasSize(1);
      SpanContext linked = span.getLinks().getFirst().getSpanContext();
      SpanData http = awaitSpan(candidate -> candidate.getSpanId().equals(linked.getSpanId()));
      assertThat(http.getKind()).isEqualTo(SpanKind.SERVER);
      assertThat(http.getName()).startsWith("http post");
      assertThat(http.getTraceId()).isNotEqualTo(TRACE_ID);
    }

    @Test
    void without_meta_the_http_span_is_the_parent() {
      client.callTool("check_conditions", Map.of("trailId", "heron-marsh"));

      SpanData span = awaitSpan("tools/call check_conditions");
      SpanData http = awaitSpan(candidate -> candidate.getSpanId().equals(span.getParentSpanId()));

      assertThat(http.getName()).startsWith("http post");
      assertThat(span.getLinks()).extracting(LinkData::getSpanContext).isEmpty();
    }
  }

  @Nested
  class Metrics {

    @Test
    void the_timers_carry_no_error_tag_and_success_no_error_type() {
      client.callTool("check_conditions", Map.of("trailId", "heron-marsh"));
      client.callTool("check_conditions", Map.of("trailId", "nowhere"));

      Collection<Timer> timers =
          await()
              .atMost(DEADLINE)
              .until(
                  () -> meters.find("mcp.server.operation.duration").timers(),
                  found -> found.stream().anyMatch(isErrorType("_OTHER")));

      assertThat(timers).allSatisfy(timer -> assertThat(timer.getId().getTag("error")).isNull());
      assertThat(timers)
          .filteredOn(timer -> "check_conditions".equals(timer.getId().getTag("gen_ai.tool.name")))
          .anySatisfy(timer -> assertThat(timer.getId().getTag("error.type")).isNull());
    }

    private static Predicate<Timer> isErrorType(String errorType) {
      return timer -> errorType.equals(timer.getId().getTag("error.type"));
    }
  }

  private SpanData awaitSpan(String name) {
    return awaitSpan(span -> span.getName().equals(name));
  }

  private SpanData awaitSpan(Predicate<SpanData> match) {
    return awaitSpans(match, 1).getFirst();
  }

  private List<SpanData> awaitSpans(Predicate<SpanData> match, int count) {
    return await()
        .atMost(DEADLINE)
        .until(
            () -> exporter.getFinishedSpanItems().stream().filter(match).toList(),
            found -> found.size() >= count);
  }

  private static String attribute(SpanData span, AttributeKey<String> key) {
    return span.getAttributes().get(key);
  }

  private static String attribute(SpanData span, String key) {
    return attribute(span, AttributeKey.stringKey(key));
  }
}
