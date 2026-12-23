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
package org.jwcarman.clew.engine.observe;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.common.KeyValue;
import io.micrometer.common.KeyValues;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.ClewClaims;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.RecordingSink;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcError;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcRequest;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResult;
import org.jwcarman.clew.engine.observe.ClewTaskObservationContext.Kind;
import org.jwcarman.clew.engine.observe.ClewTaskObservationContext.Outcome;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ObservationEdgesTest {

  private static final ClewIdentity ADA = new ClewIdentity(null, "ada", ClewClaims.NONE);

  private final ObservationRegistry registry = ObservationRegistry.create();
  private final ObservedServer.Recorder recorder = new ObservedServer.Recorder();
  private final ClewObservations observations = new ClewObservations(registry);

  private static ClewRequestObservationContext request(String method, String target) {
    ClewRequestObservationContext context =
        new ClewRequestObservationContext(
            null,
            new ClewRequestObservationContext.Subject(method, null),
            "7",
            "2026-07-28",
            ADA,
            ClewRequestObservationContext.TCP);
    context.setTarget(target);
    return context;
  }

  private static String value(KeyValues values, String key) {
    return values.stream()
        .filter(keyValue -> keyValue.getKey().equals(key))
        .map(KeyValue::getValue)
        .findFirst()
        .orElse(null);
  }

  private List<ClewTaskObservationContext> steps() {
    return recorder.stopped.stream()
        .filter(ClewTaskObservationContext.class::isInstance)
        .map(ClewTaskObservationContext.class::cast)
        .toList();
  }

  @Nested
  class Steps {

    Steps observing() {
      registry.observationConfig().observationHandler(recorder);
      return this;
    }

    @Test
    void a_step_returns_what_its_work_returns() {
      observing();

      String result = observations.observeStep("lookup", () -> "found");

      assertThat(result).isEqualTo("found");
    }

    @Test
    void a_step_outside_any_request_names_nothing_but_itself() {
      observing();

      observations.observeStep("lookup", () -> "found");

      assertThat(steps())
          .singleElement()
          .satisfies(step -> {
            assertThat(step.getKind()).isEqualTo(Kind.STEP);
            assertThat(step.getStepName()).isEqualTo("lookup");
            assertThat(step.getToolName()).isNull();
            assertThat(step.getOwner()).isNull();
          });
    }

    @Test
    void a_step_in_a_tool_call_names_the_tool_and_the_caller() {
      observing();

      observations
          .request(request("tools/call", "echo"))
          .observe(() -> observations.observeStep("lookup", () -> "found"));

      assertThat(steps())
          .singleElement()
          .satisfies(step -> {
            assertThat(step.getToolName()).isEqualTo("echo");
            assertThat(step.getOwner()).isEqualTo(ADA);
          });
    }

    @Test
    void a_step_in_another_request_names_no_tool() {
      observing();

      observations
          .request(request("prompts/get", "greeting"))
          .observe(() -> observations.observeStep("lookup", () -> "found"));

      assertThat(steps())
          .singleElement()
          .satisfies(step -> {
            assertThat(step.getToolName()).isNull();
            assertThat(step.getOwner()).isEqualTo(ADA);
          });
    }

    @Test
    void a_step_under_another_observation_finds_the_request_above_it() {
      observing();

      observations
          .request(request("tools/call", "echo"))
          .observe(() ->
              Observation.createNotStarted("other", registry)
                  .observe(() -> observations.observeStep("lookup", () -> "found")));

      assertThat(steps())
          .singleElement()
          .extracting(ClewTaskObservationContext::getToolName)
          .isEqualTo("echo");
    }

    @Test
    void a_step_under_another_observation_with_no_request_above_names_nothing() {
      observing();

      Observation.createNotStarted("other", registry)
          .observe(() -> observations.observeStep("lookup", () -> "found"));

      assertThat(steps())
          .singleElement()
          .satisfies(step -> assertThat(step.getToolName()).isNull());
    }

    @Test
    void a_step_in_a_round_names_the_round_s_tool() {
      observing();
      ClewTaskObservationContext round =
          new ClewTaskObservationContext(Kind.ROUND, "slow", "abcd1234", ADA, null);

      observations.task(round).observe(() -> observations.observeStep("lookup", () -> "found"));

      assertThat(steps().stream().filter(step -> step.getKind() == Kind.STEP))
          .singleElement()
          .satisfies(step -> {
            assertThat(step.getToolName()).isEqualTo("slow");
            assertThat(step.getShortTaskId()).isEqualTo("abcd1234");
          });
    }
  }

  @Nested
  class Request_ids {

    @Test
    void a_structured_id_is_its_json_text() {
      JsonMapper json = JsonMapper.builder().build();

      assertThat(ClewObservations.requestId(json.readTree("{\"a\":1}"))).isEqualTo("{\"a\":1}");
    }
  }

  @Nested
  class The_request_convention {

    private final DefaultClewRequestObservationConvention convention =
        new DefaultClewRequestObservationConvention();

    @Test
    void it_supports_only_request_contexts() {
      assertThat(convention.supportsContext(request("tools/list", null))).isTrue();
      assertThat(convention.supportsContext(new Observation.Context())).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"events/poll", "events/stream"})
    void a_request_for_events_carries_the_events_name(String method) {
      assertThat(
              value(
                  convention.getLowCardinalityKeyValues(request(method, "shipped")),
                  "clew.event.name"))
          .isEqualTo("shipped");
    }

    @Test
    void the_protocol_version_is_a_bounded_low_cardinality_tag_only_when_there_is_one() {
      ClewRequestObservationContext without =
          new ClewRequestObservationContext(
              null,
              new ClewRequestObservationContext.Subject("tools/list", null),
              "7",
              null,
              ADA,
              ClewRequestObservationContext.TCP);
      ClewRequestObservationContext unsupported =
          new ClewRequestObservationContext(
              null,
              new ClewRequestObservationContext.Subject("tools/list", null),
              "7",
              "1999-01-01",
              ADA,
              ClewRequestObservationContext.TCP);

      assertThat(value(convention.getLowCardinalityKeyValues(without), "mcp.protocol.version"))
          .isNull();
      assertThat(
              value(
                  convention.getLowCardinalityKeyValues(request("tools/list", null)),
                  "mcp.protocol.version"))
          .isEqualTo("2026-07-28");
      assertThat(value(convention.getLowCardinalityKeyValues(unsupported), "mcp.protocol.version"))
          .isEqualTo("_OTHER");
      assertThat(
              value(
                  convention.getHighCardinalityKeyValues(request("tools/list", null)),
                  "mcp.protocol.version"))
          .isNull();
      assertThat(request("tools/list", null).getProtocolVersion()).isEqualTo("2026-07-28");
    }

    @Test
    void an_escaping_error_is_the_error_type() {
      ClewRequestObservationContext context = request("tools/list", null);
      context.setError(new IllegalStateException("boom"));

      assertThat(value(convention.getLowCardinalityKeyValues(context), "error.type"))
          .isEqualTo(IllegalStateException.class.getName());
    }
  }

  @Nested
  class The_task_convention {

    private final DefaultClewTaskObservationConvention convention =
        new DefaultClewTaskObservationConvention("clew.task");

    @Test
    void it_supports_only_task_contexts() {
      assertThat(
              convention.supportsContext(
                  new ClewTaskObservationContext(Kind.ROUND, null, null, null, null)))
          .isTrue();
      assertThat(convention.supportsContext(new Observation.Context())).isFalse();
    }

    @Test
    void a_step_has_no_outcome_key() {
      ClewTaskObservationContext step =
          new ClewTaskObservationContext(Kind.STEP, "slow", null, null, "s");

      assertThat(convention.getLowCardinalityKeyValues(step).stream().map(KeyValue::getKey))
          .containsExactly("gen_ai.tool.name");
    }

    @Test
    void a_round_without_a_tool_has_no_tool_key() {
      ClewTaskObservationContext round =
          new ClewTaskObservationContext(Kind.ROUND, null, null, null, null);
      round.setOutcome(Outcome.COMPLETED);

      assertThat(convention.getLowCardinalityKeyValues(round).stream().map(KeyValue::getKey))
          .containsExactly("clew.task.outcome");
    }

    @Test
    void rounds_and_steps_have_duration_meter_names() {
      assertThat(DefaultClewTaskObservationConvention.ROUND.getName())
          .isEqualTo("clew.task.round.duration");
      assertThat(DefaultClewTaskObservationConvention.STEP.getName())
          .isEqualTo("clew.step.duration");
    }

    @Test
    void a_step_span_is_named_after_the_step() {
      ClewTaskObservationContext step =
          new ClewTaskObservationContext(Kind.STEP, "slow", null, null, "forecast");

      assertThat(DefaultClewTaskObservationConvention.STEP.getContextualName(step))
          .isEqualTo("clew.step forecast");
    }

    @Test
    void a_round_span_is_named_after_its_tool() {
      ClewTaskObservationContext round =
          new ClewTaskObservationContext(Kind.ROUND, "survey", null, null, null);

      assertThat(DefaultClewTaskObservationConvention.ROUND.getContextualName(round))
          .isEqualTo("clew.task.round survey");
    }

    @Test
    void a_round_without_a_tool_is_clew_task_round() {
      ClewTaskObservationContext round =
          new ClewTaskObservationContext(Kind.ROUND, null, null, null, null);

      assertThat(DefaultClewTaskObservationConvention.ROUND.getContextualName(round))
          .isEqualTo("clew.task.round");
    }

    @Test
    void a_finished_round_carries_its_outcome() {
      ClewTaskObservationContext round =
          new ClewTaskObservationContext(Kind.ROUND, "slow", null, null, null);
      round.setOutcome(Outcome.COMPLETED);

      assertThat(value(convention.getLowCardinalityKeyValues(round), "gen_ai.tool.name"))
          .isEqualTo("slow");
      assertThat(value(convention.getLowCardinalityKeyValues(round), "clew.task.outcome"))
          .isEqualTo("completed");
    }
  }

  @Nested
  class Engine_requests {

    private final ObservedServer server = new ObservedServer(ObservationRegistry.create());
    private final RecordingSink sink = new RecordingSink();
    private final JsonNode id = JsonNodeFactory.instance.numberNode(7);

    @AfterEach
    void close_server() throws InterruptedException {
      server.close();
    }

    private ClewRequestObservationContext only() {
      return server.stopped(ClewRequestObservationContext.class).getLast();
    }

    @Test
    void a_request_without_params_is_observed_and_answered() {
      server.engine.handle(
          new JsonRpcRequest(id, "test/counted", null), server.client(ObservedServer.PLAIN), sink);

      assertThat(sink.responses()).singleElement().isInstanceOf(JsonRpcResult.class);
      assertThat(server.stopped(ClewRequestObservationContext.class)).hasSize(1);
    }

    @Test
    void the_protocol_version_of_the_request_is_observed() {
      server.engine.handle(
          new JsonRpcRequest(id, "test/counted", null), server.client(ObservedServer.PLAIN), sink);

      assertThat(only().getProtocolVersion()).isEqualTo(ProtocolVersion.CURRENT);
    }

    @Test
    void a_request_without_meta_has_no_protocol_version_to_observe() {
      server.engine.handle(
          new JsonRpcRequest(id, "test/counted", null), RequestContext.of(null), sink);

      assertThat(sink.responses()).singleElement().isInstanceOf(JsonRpcError.class);
      assertThat(only().getProtocolVersion()).isNull();
    }

    @Test
    void a_resource_read_without_params_names_no_uri() {
      server.engine.handle(
          new JsonRpcRequest(id, "resources/read", null),
          server.client(ObservedServer.PLAIN),
          sink);

      assertThat(sink.responses()).singleElement().isInstanceOf(JsonRpcError.class);
      assertThat(only().getResourceUri()).isNull();
    }

    @Test
    void a_resource_read_the_engine_does_not_serve_names_no_uri() {
      ObservationRegistry observing = ObservationRegistry.create();
      ObservedServer.Recorder own = new ObservedServer.Recorder();
      observing.observationConfig().observationHandler(own);
      ClewEngine engine =
          new ClewEngine(new MethodRegistry(), null, new ClewObservations(observing));

      engine.handle(
          new JsonRpcRequest(
              id,
              "resources/read",
              JsonMapper.builder().build().readTree("{\"uri\":\"test://x\"}")),
          server.client(ObservedServer.PLAIN),
          sink);

      assertThat(own.stopped)
          .singleElement()
          .satisfies(context -> {
            ClewRequestObservationContext request = (ClewRequestObservationContext) context;
            assertThat(request.getResourceUri()).isNull();
            assertThat(request.getMethod()).isNull();
          });
    }
  }

  @Nested
  class Notifications {

    @Test
    void a_notification_is_ignored_with_a_debug_line() {
      Logger logger = (Logger) LoggerFactory.getLogger(ClewEngine.class);
      ListAppender<ILoggingEvent> logs = new ListAppender<>();
      Level original = logger.getLevel();
      logs.start();
      logger.addAppender(logs);
      logger.setLevel(Level.DEBUG);
      RecordingSink sink = new RecordingSink();
      try {
        new ClewEngine(new MethodRegistry(), null, ClewObservations.NOOP)
            .handle(
                new JsonRpcNotification("notifications/x", null), RequestContext.of(null), sink);
      } finally {
        logger.detachAppender(logs);
        logger.setLevel(original);
        logs.stop();
      }

      assertThat(sink.events()).isEmpty();
      assertThat(logs.list)
          .anyMatch(
              event -> event.getFormattedMessage().equals("Ignoring notification notifications/x"));
    }
  }
}
