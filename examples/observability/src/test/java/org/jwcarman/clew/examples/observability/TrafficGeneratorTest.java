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

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.examples.support.TestKeys;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** The traffic generator's client spans: the parent of the server's span, keyed as a client. */
@SpringBootTest(
    webEnvironment = RANDOM_PORT,
    properties = {
      "spring.main.banner-mode=off",
      "logging.level.root=WARN",
      "trailhead.traffic.enabled=true",
      "trailhead.traffic.interval=20ms",
      "management.otlp.metrics.export.enabled=false",
      "management.tracing.export.otlp.enabled=false",
      "management.logging.export.otlp.enabled=false",
      "management.opentelemetry.tracing.export.schedule-delay=10ms"
    })
@AutoConfigureTracing
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class TrafficGeneratorTest {

  private static final Duration DEADLINE = Duration.ofSeconds(20);
  private static final int KINDS_OF_CALL = 10;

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

  @Autowired private InMemorySpanExporter exporter;

  @Test
  void the_first_calls_are_one_of_each_kind_in_a_client_span() {
    List<SpanData> first =
        await().atMost(DEADLINE).until(this::openingCalls, spans -> spans.size() == KINDS_OF_CALL);

    assertThat(first)
        .extracting(SpanData::getName)
        .containsExactlyInAnyOrder(
            "tools/call check_conditions",
            "tools/call read_gauge",
            "tools/call check_conditions",
            "tools/call read_gauge",
            "tools/call summon_helicopter",
            "tools/call plan_route",
            "prompts/get trip_briefing",
            "completion/complete trip_briefing",
            "resources/read",
            "resources/read");
  }

  @Test
  void a_client_tool_call_is_the_parent_of_the_server_span_and_keyed_as_a_client() {
    SpanData[] pair =
        await()
            .atMost(DEADLINE)
            .until(() -> clientAndServer("tools/call check_conditions"), Optional::isPresent)
            .orElseThrow();
    SpanData client = pair[0];
    SpanData server = pair[1];

    assertThat(server.getParentSpanId()).isEqualTo(client.getSpanId());
    assertThat(server.getTraceId()).isEqualTo(client.getTraceId());
    assertThat(attribute(client, "mcp.method.name")).isEqualTo("tools/call");
    assertThat(attribute(client, "gen_ai.tool.name")).isEqualTo("check_conditions");
    assertThat(attribute(client, "gen_ai.operation.name")).isEqualTo("execute_tool");
    assertThat(attribute(client, "jsonrpc.request.id")).isNotBlank();
    assertThat(attribute(client, "mcp.protocol.version")).isNotBlank();
    assertThat(attribute(client, "network.transport")).isEqualTo("tcp");
    assertThat(attribute(client, "network.protocol.name")).isEqualTo("http");
    assertThat(attribute(client, "server.address")).isEqualTo("localhost");
    assertThat(client.getAttributes().get(AttributeKey.longKey("server.port"))).isPositive();
  }

  @Test
  void a_failed_call_marks_its_client_span_as_the_server_does() {
    SpanData failed =
        awaitSpan(span ->
            span.getKind() == SpanKind.CLIENT
                && "tools/call read_gauge".equals(span.getName())
                && attribute(span, "error.type") != null);

    assertThat(failed.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
    assertThat(failed.getStatus().getDescription()).isEqualTo("Gauge offline");
    assertThat(attribute(failed, "error.type")).isEqualTo("1001");
    assertThat(attribute(failed, "rpc.status_code")).isEqualTo("1001");
  }

  @Test
  void a_caller_error_is_not_an_error_on_the_client_span() {
    SpanData refused =
        awaitSpan(span ->
            span.getKind() == SpanKind.CLIENT
                && "tools/call summon_helicopter".equals(span.getName()));

    assertThat(refused.getStatus().getStatusCode()).isEqualTo(StatusCode.UNSET);
    assertThat(attribute(refused, "rpc.status_code")).isEqualTo("-32602");
    assertThat(attribute(refused, "error.type")).isNull();
  }

  /** The client spans of the generator's first requests, whose ids count up from 1. */
  private List<SpanData> openingCalls() {
    return exporter.getFinishedSpanItems().stream()
        .filter(span -> span.getKind() == SpanKind.CLIENT)
        .filter(span -> attribute(span, "jsonrpc.request.id") != null)
        .filter(span -> Long.parseLong(attribute(span, "jsonrpc.request.id")) <= KINDS_OF_CALL)
        .toList();
  }

  private Optional<SpanData[]> clientAndServer(String name) {
    List<SpanData> spans = exporter.getFinishedSpanItems();
    for (SpanData client : spans) {
      if (client.getKind() != SpanKind.CLIENT || !name.equals(client.getName())) {
        continue;
      }
      for (SpanData server : spans) {
        if (server.getKind() == SpanKind.SERVER
            && name.equals(server.getName())
            && server.getParentSpanId().equals(client.getSpanId())) {
          return Optional.of(new SpanData[] {client, server});
        }
      }
    }
    return Optional.empty();
  }

  private SpanData awaitSpan(Predicate<SpanData> match) {
    return await()
        .atMost(DEADLINE)
        .until(
            () -> exporter.getFinishedSpanItems().stream().filter(match).findFirst(),
            Optional::isPresent)
        .orElseThrow();
  }

  private static String attribute(SpanData span, String key) {
    return span.getAttributes().get(AttributeKey.stringKey(key));
  }
}
