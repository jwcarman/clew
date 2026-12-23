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

import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.observation.DefaultMeterObservationHandler;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewClaims;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.engine.NetworkPeer;
import org.jwcarman.clew.engine.observe.ClewObservations;
import org.jwcarman.clew.engine.observe.ClewRequestObservationContext;
import org.jwcarman.clew.engine.observe.ClewTaskObservationContext;
import org.jwcarman.clew.engine.observe.ClewTaskObservationContext.Kind;
import org.jwcarman.clew.engine.observe.ClewTaskObservationContext.Outcome;
import org.jwcarman.clew.engine.observe.DefaultClewRequestObservationConvention;
import org.jwcarman.clew.engine.observe.OperationFailed;
import org.jwcarman.clew.model.server.ProtocolVersion;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewMeterTagsTest {

  private static final String DURATION = DefaultClewRequestObservationConvention.NAME;
  private static final String DURATION_SERIES = "mcp_server_operation_duration_seconds_count";
  private static final ClewIdentity ADA = new ClewIdentity(null, "ada", ClewClaims.NONE);

  private final PrometheusMeterRegistry meters =
      new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
  private final ObservationRegistry registry = ObservationRegistry.create();
  private final ClewObservations observations = new ClewObservations(registry);

  ClewMeterTagsTest() {
    meters.config().meterFilter(ClewMeterTags.dropMicrometerErrorTag());
    registry
        .observationConfig()
        .observationHandler(DefaultMeterObservationHandler.builder(meters).build());
  }

  private static ClewRequestObservationContext request(String method, String target) {
    ClewRequestObservationContext context =
        new ClewRequestObservationContext(
            null,
            new ClewRequestObservationContext.Subject(method, null),
            "7",
            ProtocolVersion.CURRENT,
            ADA,
            ClewRequestObservationContext.TCP);
    context.setTarget(target);
    return context;
  }

  private static Set<String> tagKeys(Meter meter) {
    return meter.getId().getTags().stream().map(Tag::getKey).collect(Collectors.toSet());
  }

  private List<String> series(String scrape) {
    return scrape.lines().filter(line -> line.startsWith(DURATION_SERIES)).toList();
  }

  @Nested
  class Prometheus {

    @Test
    void operations_with_different_tag_keys_scrape_as_separate_series() {
      // Tool-call keys and list keys differ: Micrometer's Prometheus registry keeps both. If a
      // Micrometer upgrade starts losing one, clew has to pad the missing keys again.
      observations.request(request("tools/call", "echo")).observe(() -> {});
      observations.request(request("tools/list", null)).observe(() -> {});

      assertThat(series(meters.scrape()))
          .hasSize(2)
          .anySatisfy(line -> assertThat(line).contains("gen_ai_tool_name=\"echo\""))
          .anySatisfy(line ->
              assertThat(line)
                  .contains("mcp_method_name=\"tools/list\"")
                  .doesNotContain("gen_ai_tool_name"));
    }

    @Test
    void a_success_an_error_and_a_step_outside_a_request_all_reach_the_scrape() {
      observations.request(request("tools/call", "echo")).observe(() -> {});
      ClewRequestObservationContext failed = request("tools/call", "echo");
      failed.setErrorCode(-32603);
      observations.request(failed).observe(() -> {});
      observations.observeStep("lookup", () -> "found");

      String scrape = meters.scrape();

      assertThat(series(scrape))
          .hasSize(2)
          .anySatisfy(line -> assertThat(line).contains("error_type=\"-32603\""))
          .anySatisfy(line -> assertThat(line).doesNotContain("error_type"));
      // A step outside any request has no tool, so no tag at all.
      assertThat(scrape).contains("clew_step_duration_seconds_count 1");
    }
  }

  @Nested
  class The_error_tag {

    @Test
    void micrometer_s_error_tag_is_dropped_from_clew_meters_only() {
      Observation clew = observations.request(request("tools/call", "echo"));
      clew.start();
      clew.error(new IllegalStateException("boom"));
      clew.stop();
      Observation other = Observation.createNotStarted("other", registry);
      other.start();
      other.error(new IllegalStateException("boom"));
      other.stop();

      assertThat(meters.find(DURATION).timer().getId().getTag("error")).isNull();
      assertThat(meters.find("other").timer().getId().getTag("error"))
          .isEqualTo(IllegalStateException.class.getSimpleName());
    }

    @Test
    void the_timer_of_a_failed_request_has_no_error_tag() {
      Observation failed = observations.request(request("tools/call", "echo"));
      failed.start();
      failed.error(new OperationFailed("Internal error"));
      failed.stop();

      assertThat(meters.find(DURATION).timer().getId().getTag("error")).isNull();
    }
  }

  @Nested
  class Tag_keys {

    @Test
    void meter_tags_never_carry_a_high_cardinality_key() {
      ClewRequestObservationContext read =
          new ClewRequestObservationContext(
              null,
              new ClewRequestObservationContext.Subject("resources/read", "docs://items/42"),
              "42",
              ProtocolVersion.CURRENT,
              ADA,
              ClewRequestObservationContext.TCP);
      read.setTarget("docs://items/{id}");
      read.setShortTaskId("abcd1234");
      Observation failing = observations.request(read);
      failing.start();
      failing.error(new IllegalStateException("boom"));
      failing.stop();
      observations
          .task(new ClewTaskObservationContext(Kind.STEP, "echo", "abcd1234", ADA, "a"))
          .observe(() -> {});
      observations
          .task(new ClewTaskObservationContext(Kind.ROUND, "echo", "abcd1234", ADA, null))
          .observe(() -> {});

      Map<String, List<String>> allowed = ClewMeterTags.keysByMeter();
      List<Meter> clewMeters =
          meters.getMeters().stream()
              .filter(m -> allowed.containsKey(m.getId().getName()))
              .toList();
      assertThat(clewMeters).isNotEmpty();
      for (Meter meter : clewMeters) {
        assertThat(allowed.get(meter.getId().getName())).containsAll(tagKeys(meter));
        assertThat(tagKeys(meter))
            .doesNotContain(
                "jsonrpc.request.id",
                "mcp.resource.uri",
                "clew.task.id",
                "clew.step.name",
                "error");
      }
    }

    @Test
    void opted_in_meters_still_carry_no_client_key() {
      ClewObservations recording = new ClewObservations(registry, true);
      NetworkPeer peer = NetworkPeer.http("HTTP/1.1", "10.0.0.7", 51234);
      ClewRequestObservationContext context =
          new ClewRequestObservationContext(
              null,
              new ClewRequestObservationContext.Subject("tools/call", null),
              "7",
              ProtocolVersion.CURRENT,
              ADA,
              ClewRequestObservationContext.TCP,
              peer);
      context.setTarget("echo");

      recording.request(context).observe(() -> {});

      Meter meter = meters.find(DURATION).timer();
      assertThat(tagKeys(meter))
          .contains("network.protocol.name", "network.protocol.version")
          .doesNotContain("client.address", "client.port");
      assertThat(ClewMeterTags.keysByMeter().get(DURATION))
          .doesNotContain("client.address", "client.port");
      assertThat(meters.scrape()).doesNotContain("10.0.0.7").doesNotContain("51234");
    }

    @Test
    void task_meters_carry_only_their_applicable_keys_under_their_new_names() {
      observations
          .task(new ClewTaskObservationContext(Kind.STEP, "echo", "abcd1234", ADA, "a"))
          .observe(() -> {});
      ClewTaskObservationContext round =
          new ClewTaskObservationContext(Kind.ROUND, "echo", "abcd1234", ADA, null);
      round.setOutcome(Outcome.COMPLETED);
      observations.task(round).observe(() -> {});

      assertThat(tagKeys(meters.find("clew.step.duration").timer()))
          .containsExactly("gen_ai.tool.name");
      assertThat(tagKeys(meters.find("clew.task.round.duration").timer()))
          .containsExactlyInAnyOrder("gen_ai.tool.name", "clew.task.outcome");
    }

    @Test
    void event_meters_carry_the_event_and_no_count() {
      observations.observeEventAppend(Map.of("shipped", 2), () -> {});
      observations.observeEventTrim("shipped", () -> {});

      assertThat(tagKeys(meters.find("clew.event.append.duration").timer()))
          .containsExactly("clew.event.name");
      assertThat(tagKeys(meters.find("clew.event.trim.duration").timer()))
          .containsExactly("clew.event.name");
    }

    @Test
    void every_clew_meter_name_is_listed_with_its_active_twin() {
      assertThat(ClewMeterTags.keysByMeter())
          .containsOnlyKeys(
              DURATION,
              DURATION + ".active",
              "clew.task.round.duration",
              "clew.task.round.duration.active",
              "clew.step.duration",
              "clew.step.duration.active",
              "clew.event.append.duration",
              "clew.event.append.duration.active",
              "clew.event.trim.duration",
              "clew.event.trim.duration.active");
    }
  }
}
