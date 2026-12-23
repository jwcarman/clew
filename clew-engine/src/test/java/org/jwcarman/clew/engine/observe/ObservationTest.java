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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.spi.ILoggingEvent;
import io.micrometer.common.KeyValue;
import io.micrometer.core.instrument.observation.DefaultMeterObservationHandler;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.GlobalObservationConvention;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.tck.TestObservationRegistry;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.handler.PropagatingReceiverTracingObservationHandler;
import io.micrometer.tracing.propagation.Propagator;
import io.micrometer.tracing.test.simple.SimpleSpan;
import io.micrometer.tracing.test.simple.SimpleTracer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewClaims;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.tool.TakeoverPolicy;
import org.jwcarman.clew.engine.NetworkPeer;
import org.jwcarman.clew.engine.RecordingSink;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcError;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcRequest;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResult;
import org.jwcarman.clew.engine.observe.ClewTaskObservationContext.Kind;
import org.jwcarman.clew.engine.observe.ClewTaskObservationContext.Outcome;
import org.jwcarman.clew.engine.task.Lease;
import org.jwcarman.clew.engine.task.TaskIdentity;
import org.jwcarman.clew.engine.task.TaskIds;
import org.jwcarman.clew.engine.task.TaskRecord;
import org.jwcarman.clew.engine.task.TaskRequest;
import org.jwcarman.clew.engine.task.TaskState;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ObservationTest {

  private static final String NAME = DefaultClewRequestObservationConvention.NAME;

  private final List<ObservedServer> servers = new ArrayList<>();

  @AfterEach
  void close_servers() throws InterruptedException {
    for (ObservedServer server : servers) {
      server.close();
    }
  }

  private ObservedServer server(ObservationRegistry registry) {
    ObservedServer server = new ObservedServer(registry);
    servers.add(server);
    return server;
  }

  private static String low(Observation.Context context, String key) {
    KeyValue value = context.getLowCardinalityKeyValue(key);
    return value == null ? null : value.getValue();
  }

  private static String high(Observation.Context context, String key) {
    KeyValue value = context.getHighCardinalityKeyValue(key);
    return value == null ? null : value.getValue();
  }

  private static List<String> lowKeys(Observation.Context context) {
    return context.getLowCardinalityKeyValues().stream().map(KeyValue::getKey).toList();
  }

  private static List<String> allValues(Observation.Context context) {
    return Stream.concat(
            context.getLowCardinalityKeyValues().stream(),
            context.getHighCardinalityKeyValues().stream())
        .map(KeyValue::getValue)
        .toList();
  }

  private static ClewRequestObservationContext last(ObservedServer server) {
    List<ClewRequestObservationContext> requests =
        server.stopped(ClewRequestObservationContext.class);
    return requests.getLast();
  }

  @Nested
  class Requests {

    @Test
    void a_request_is_observed_once_with_method_and_target() {
      TestObservationRegistry registry = TestObservationRegistry.create();
      ObservedServer server = server(registry);

      server.result(
          "tools/call",
          "{\"name\":\"echo\",\"arguments\":{\"text\":\"hi\"}}",
          server.client(ObservedServer.PLAIN));

      assertThat(registry).hasNumberOfObservationsWithNameEqualTo(NAME, 1);
      ClewRequestObservationContext context = last(server);
      assertThat(context.getName()).isEqualTo(NAME);
      assertThat(context.getContextualName()).isEqualTo("tools/call echo");
      assertThat(low(context, "mcp.method.name")).isEqualTo("tools/call");
      assertThat(low(context, "gen_ai.tool.name")).isEqualTo("echo");
      assertThat(low(context, "gen_ai.operation.name")).isEqualTo("execute_tool");
      assertThat(low(context, "gen_ai.prompt.name")).isNull();
      assertThat(low(context, "error.type")).isNull();
      assertThat(low(context, "rpc.status_code")).isNull();
      assertThat(low(context, "network.transport")).isEqualTo("tcp");
      assertThat(low(context, "rpc.system.name")).isEqualTo("jsonrpc");
      assertThat(low(context, "mcp.protocol.version")).isEqualTo(context.getProtocolVersion());
      assertThat(high(context, "jsonrpc.request.id")).isEqualTo("7");
      assertThat(high(context, "mcp.resource.uri")).isNull();
      assertThat(context.getError()).isNull();
    }

    @Test
    void an_http_peer_adds_network_protocol_name_and_version() {
      ObservedServer server = server(TestObservationRegistry.create());

      server.result(
          "tools/call",
          "{\"name\":\"echo\",\"arguments\":{\"text\":\"hi\"}}",
          server
              .client(ObservedServer.PLAIN)
              .withPeer(NetworkPeer.http("HTTP/1.1", "10.0.0.7", 51234)));

      ClewRequestObservationContext context = last(server);
      assertThat(low(context, "network.protocol.name")).isEqualTo("http");
      assertThat(low(context, "network.protocol.version")).isEqualTo("1.1");
      assertThat(low(context, "client.address")).isNull();
      assertThat(high(context, "client.address")).isNull();
      assertThat(high(context, "client.port")).isNull();
    }

    @Test
    void stdio_has_no_network_protocol_keys() {
      ObservedServer server = server(TestObservationRegistry.create());

      server.result(
          "tools/call",
          "{\"name\":\"echo\",\"arguments\":{\"text\":\"hi\"}}",
          server.client(ObservedServer.PLAIN).withoutHeaders());

      ClewRequestObservationContext context = last(server);
      assertThat(low(context, "network.protocol.name")).isNull();
      assertThat(low(context, "network.protocol.version")).isNull();
    }

    @Test
    void the_peer_reaches_the_context_with_its_client_only_when_recording_it() {
      NetworkPeer peer = NetworkPeer.http("HTTP/2.0", "10.0.0.7", 51234);
      ObservedServer off = server(TestObservationRegistry.create());
      ObservedServer on =
          new ObservedServer(new ClewObservations(TestObservationRegistry.create(), true), 1);
      String params = "{\"name\":\"echo\",\"arguments\":{\"text\":\"hi\"}}";

      off.result("tools/call", params, off.client(ObservedServer.PLAIN).withPeer(peer));
      on.result("tools/call", params, on.client(ObservedServer.PLAIN).withPeer(peer));

      assertThat(last(off).getPeer().clientAddress()).isNull();
      assertThat(last(off).getPeer().protocolVersion()).isEqualTo("2");
      assertThat(last(on).getPeer().clientAddress()).isEqualTo("10.0.0.7");
      assertThat(last(on).getPeer().clientPort()).isEqualTo(51234);
    }

    @Test
    void a_prompt_is_named_by_its_registered_name() {
      ObservedServer server = server(TestObservationRegistry.create());

      server.result(
          "prompts/get",
          "{\"name\":\"greeting\",\"arguments\":{\"name\":\"Ada\"}}",
          server.client(ObservedServer.PLAIN));

      ClewRequestObservationContext context = last(server);
      assertThat(context.getContextualName()).isEqualTo("prompts/get greeting");
      assertThat(low(context, "gen_ai.prompt.name")).isEqualTo("greeting");
      assertThat(low(context, "gen_ai.tool.name")).isNull();
      assertThat(low(context, "gen_ai.operation.name")).isNull();
    }

    @Test
    void client_chosen_names_never_become_tag_values() {
      ObservedServer server = server(TestObservationRegistry.create());
      RequestContext client = server.client(ObservedServer.PLAIN);
      String random = "x".repeat(300) + System.nanoTime();

      server.send("made/" + random, "{}", client);
      ClewRequestObservationContext unknownMethod = last(server);
      server.send("tools/call", "{\"name\":\"" + random + "\"}", client);
      ClewRequestObservationContext unknownTool = last(server);

      assertThat(low(unknownMethod, "mcp.method.name")).isEqualTo("_OTHER");
      assertThat(unknownMethod.getContextualName()).isEqualTo("_OTHER");
      assertThat(unknownMethod.getMethod()).isNull();
      assertThat(low(unknownMethod, "rpc.status_code")).isEqualTo("-32601");
      assertThat(low(unknownMethod, "error.type")).isNull();
      assertThat(low(unknownTool, "mcp.method.name")).isEqualTo("tools/call");
      assertThat(low(unknownTool, "gen_ai.tool.name")).isNull();
      assertThat(unknownTool.getContextualName()).isEqualTo("tools/call");
      assertThat(unknownTool.getTarget()).isNull();
      for (ClewRequestObservationContext context : List.of(unknownMethod, unknownTool)) {
        assertThat(context.getLowCardinalityKeyValues().stream().map(KeyValue::getValue))
            .noneMatch(value -> value.contains(random));
      }
    }

    @Test
    void an_internal_error_is_an_error_with_its_message() {
      ObservedServer server = server(TestObservationRegistry.create());

      JsonRpcError error =
          (JsonRpcError)
              server.send(
                  "prompts/get", "{\"name\":\"crashing\"}", server.client(ObservedServer.PLAIN));

      assertThat(error.code()).isEqualTo(-32603);
      ClewRequestObservationContext context = last(server);
      assertThat(context.isResponded()).isTrue();
      assertThat(low(context, "error.type")).isEqualTo("-32603");
      assertThat(low(context, "rpc.status_code")).isEqualTo("-32603");
      assertThat(low(context, "gen_ai.prompt.name")).isEqualTo("crashing");
      assertThat(context.getError())
          .isInstanceOf(OperationFailed.class)
          .hasMessage("Internal error")
          .hasNoCause();
      assertThat(context.getError().getStackTrace()).isEmpty();
    }

    @Test
    void an_unknown_tool_is_not_an_error() {
      ObservedServer server = server(TestObservationRegistry.create());

      JsonRpcError error =
          (JsonRpcError)
              server.send(
                  "tools/call", "{\"name\":\"nothing\"}", server.client(ObservedServer.PLAIN));

      assertThat(error.code()).isEqualTo(-32602);
      ClewRequestObservationContext context = last(server);
      assertThat(low(context, "rpc.status_code")).isEqualTo("-32602");
      assertThat(lowKeys(context)).doesNotContain("error.type");
      assertThat(context.getError()).isNull();
    }

    @Test
    void a_refusing_tool_is_a_caller_error_too() {
      ObservedServer server = server(TestObservationRegistry.create());

      server.send("tools/call", "{\"name\":\"refusing\"}", server.client(ObservedServer.PLAIN));

      ClewRequestObservationContext context = last(server);
      assertThat(context.getErrorCode()).isEqualTo(-32602);
      assertThat(low(context, "rpc.status_code")).isEqualTo("-32602");
      assertThat(low(context, "gen_ai.tool.name")).isEqualTo("refusing");
      assertThat(lowKeys(context)).doesNotContain("error.type");
      assertThat(context.getError()).isNull();
    }

    @Test
    void a_forbidden_call_is_an_error() {
      ObservedServer server = server(TestObservationRegistry.create());

      server.send("tools/call", "{\"name\":\"forbidden\"}", server.client(ObservedServer.PLAIN));

      ClewRequestObservationContext context = last(server);
      assertThat(low(context, "error.type")).isEqualTo("-32001");
      assertThat(low(context, "rpc.status_code")).isEqualTo("-32001");
      assertThat(context.getError()).isInstanceOf(OperationFailed.class).hasMessage("Forbidden");
    }

    @Test
    void an_is_error_result_is_other_with_no_description() {
      ObservedServer server = server(TestObservationRegistry.create());

      JsonNode result =
          server.result(
              "tools/call", "{\"name\":\"failing\"}", server.client(ObservedServer.PLAIN));

      assertThat(result.get("isError").asBoolean()).isTrue();
      ClewRequestObservationContext context = last(server);
      assertThat(context.isError()).isTrue();
      assertThat(context.isResponded()).isTrue();
      assertThat(low(context, "error.type")).isEqualTo("_OTHER");
      assertThat(low(context, "rpc.status_code")).isNull();
      assertThat(context.getError()).isInstanceOf(OperationFailed.class).hasMessage(null);
      assertThat(allValues(context)).noneMatch(value -> value.contains("The order is gone"));
    }

    @Test
    void a_success_has_no_error_signal() {
      ObservedServer server = server(TestObservationRegistry.create());

      server.result(
          "tools/call",
          "{\"name\":\"echo\",\"arguments\":{\"text\":\"hi\"}}",
          server.client(ObservedServer.PLAIN));

      ClewRequestObservationContext context = last(server);
      assertThat(lowKeys(context)).doesNotContain("error.type");
      assertThat(context.getError()).isNull();
    }

    /** Thrown by a method nobody registered, to be named by its canonical name. */
    static final class Inner extends RuntimeException {
      private static final long serialVersionUID = 1L;

      Inner() {
        super("nested");
      }
    }

    @Test
    void an_escaping_exception_is_named_canonically() {
      ObservedServer server = server(TestObservationRegistry.create());
      server.methods.register(
          "test/nested",
          (params, ctx, sink) -> {
            throw new Inner();
          });
      RequestContext client = server.client(ObservedServer.PLAIN);

      assertThatThrownBy(() -> server.send("test/nested", "{}", client)).isInstanceOf(Inner.class);

      assertThat(low(last(server), "error.type"))
          .isEqualTo(ObservationTest.class.getCanonicalName() + ".Requests.Inner");
    }

    @Test
    void an_anonymous_exception_is_named_by_its_binary_name() {
      RuntimeException anonymous = new RuntimeException("x") {};

      assertThat(DefaultClewRequestObservationConvention.errorTypeOf(anonymous))
          .isEqualTo(anonymous.getClass().getName());
    }

    @Test
    void an_escaping_failure_is_recorded_as_the_error_and_leaves() {
      ObservedServer server = server(TestObservationRegistry.create());
      RequestContext client = server.client(ObservedServer.PLAIN);

      assertThatThrownBy(() -> server.send("test/boom", "{}", client))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("the vault is on fire");

      ClewRequestObservationContext context = last(server);
      assertThat(context.isResponded()).isFalse();
      assertThat(low(context, "mcp.method.name")).isEqualTo("test/boom");
      assertThat(context.getError())
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("the vault is on fire");
    }

    private ClewRequestObservationContext cancelled(RecordingSink sink) {
      ObservedServer server = server(TestObservationRegistry.create());
      server.methods.register(
          "test/cancelled",
          (params, ctx, handlerSink) -> {
            throw new JsonRpcException.InternalError("cancelled");
          });
      try {
        server.engine.handle(
            new JsonRpcRequest(
                server.json.getNodeFactory().numberNode(7),
                "test/cancelled",
                server.json.readTree("{}")),
            server.client(ObservedServer.PLAIN),
            sink);
      } finally {
        // The engine re-asserts the interrupt of a cancelled request.
        assertThat(Thread.interrupted()).isTrue();
      }
      assertThat(sink.responses()).isEmpty();
      return last(server);
    }

    @Test
    void a_timed_out_request_is_error_type_timeout() {
      RecordingSink sink = new RecordingSink();
      sink.timeOutByTransport();

      ClewRequestObservationContext context = cancelled(sink);

      assertThat(low(context, "error.type")).isEqualTo("timeout");
      assertThat(context.getError()).isInstanceOf(OperationFailed.class).hasMessage(null);
      assertThat(context.isResponded()).isFalse();
      assertThat(context.getErrorCode()).isNull();
    }

    @Test
    void a_disconnected_request_is_error_type_other() {
      RecordingSink sink = new RecordingSink();
      sink.cancelByTransport();

      ClewRequestObservationContext context = cancelled(sink);

      assertThat(low(context, "error.type")).isEqualTo("_OTHER");
      assertThat(context.getError()).isInstanceOf(OperationFailed.class).hasMessage(null);
      assertThat(context.isResponded()).isFalse();
      assertThat(context.getErrorCode()).isNull();
    }

    @Test
    void a_kept_open_request_is_observed_until_then_and_once() {
      TestObservationRegistry registry = TestObservationRegistry.create();
      ObservedServer server = server(registry);
      List<Integer> stoppedWhileOpen = new ArrayList<>();
      List<Observation> current = new ArrayList<>();
      RecordingSink sink = new RecordingSink();
      server.methods.register(
          "test/open",
          (params, ctx, handlerSink) -> {
            handlerSink.keepOpen();
            stoppedWhileOpen.add(server.stopped(ClewRequestObservationContext.class).size());
            current.add(registry.getCurrentObservation());
            sink.cancelByTransport();
            throw new IllegalStateException("the client went away");
          });
      JsonRpcRequest request =
          new JsonRpcRequest(
              server.json.getNodeFactory().numberNode(7), "test/open", server.json.readTree("{}"));
      RequestContext client = server.client(ObservedServer.PLAIN);

      assertThatThrownBy(() -> server.engine.handle(request, client, sink))
          .hasMessage("the client went away");

      assertThat(sink.keptOpen()).isTrue();
      assertThat(stoppedWhileOpen).containsExactly(1);
      assertThat(current).containsOnlyNulls();
      assertThat(server.stopped(ClewRequestObservationContext.class)).hasSize(1);
      ClewRequestObservationContext context = last(server);
      assertThat(low(context, "mcp.method.name")).isEqualTo("test/open");
      assertThat(low(context, "error.type")).isNull();
      assertThat(context.getError()).isNull();
    }

    @Test
    void a_timed_out_request_whose_handler_throws_is_still_error_type_timeout() {
      ObservedServer server = server(TestObservationRegistry.create());
      server.methods.register(
          "test/cancelled",
          (params, ctx, handlerSink) -> {
            throw new IllegalStateException("interrupted");
          });
      RecordingSink sink = new RecordingSink();
      sink.timeOutByTransport();

      JsonRpcRequest request =
          new JsonRpcRequest(
              server.json.getNodeFactory().numberNode(7),
              "test/cancelled",
              server.json.readTree("{}"));
      RequestContext client = server.client(ObservedServer.PLAIN);

      assertThatThrownBy(() -> server.engine.handle(request, client, sink))
          .isInstanceOf(IllegalStateException.class);

      assertThat(low(last(server), "error.type")).isEqualTo("timeout");
    }

    @Test
    void unknown_tool_names_share_one_timer() {
      SimpleMeterRegistry meters = new SimpleMeterRegistry();
      ObservationRegistry registry = ObservationRegistry.create();
      registry
          .observationConfig()
          .observationHandler(DefaultMeterObservationHandler.builder(meters).build());
      ObservedServer server = server(registry);
      RequestContext client = server.client(ObservedServer.PLAIN);

      for (String name : List.of("alpha", "beta", "gamma")) {
        server.send("tools/call", "{\"name\":\"" + name + "\"}", client);
      }

      assertThat(meters.find(NAME).timers()).hasSize(1);
      assertThat(meters.find(NAME).timer().count()).isEqualTo(3);
    }

    @Test
    void a_successful_tool_call_has_only_the_keys_that_apply() {
      ObservedServer server = server(TestObservationRegistry.create());

      server.result(
          "tools/call",
          "{\"name\":\"echo\",\"arguments\":{\"text\":\"hi\"}}",
          server.client(ObservedServer.PLAIN));

      assertThat(lowKeys(last(server)))
          .containsExactlyInAnyOrder(
              "mcp.method.name",
              "gen_ai.tool.name",
              "gen_ai.operation.name",
              "mcp.protocol.version",
              "network.transport",
              "rpc.system.name");
    }

    @Test
    void a_resource_read_has_no_tool_prompt_operation_or_error_keys() {
      ObservedServer server = server(TestObservationRegistry.create());

      server.result(
          "resources/read", "{\"uri\":\"docs://items/42\"}", server.client(ObservedServer.PLAIN));

      assertThat(lowKeys(last(server)))
          .doesNotContain(
              "gen_ai.tool.name",
              "gen_ai.prompt.name",
              "gen_ai.operation.name",
              "error.type",
              "rpc.status_code");
    }

    @Test
    void the_protocol_version_is_bounded() {
      ObservedServer server = server(TestObservationRegistry.create());
      ObjectNode caps = (ObjectNode) server.json.readTree(ObservedServer.PLAIN);

      server.send("tools/list", "{}", server.client(ObservedServer.PLAIN));
      ClewRequestObservationContext supported = last(server);
      server.send("tools/list", "{}", RequestContext.of(new RequestMeta("1999-01-01", caps, null)));
      ClewRequestObservationContext unsupported = last(server);
      server.send("tools/list", "{}", RequestContext.of(null));
      ClewRequestObservationContext none = last(server);

      assertThat(low(supported, "mcp.protocol.version")).isEqualTo("2026-07-28");
      assertThat(low(unsupported, "mcp.protocol.version")).isEqualTo("_OTHER");
      assertThat(lowKeys(none)).doesNotContain("mcp.protocol.version");
      assertThat(allValues(unsupported)).doesNotContain("1999-01-01");
    }

    @Test
    void a_json_rpc_error_carries_rpc_status_code() {
      ObservedServer server = server(TestObservationRegistry.create());

      server.send("prompts/get", "{\"name\":\"crashing\"}", server.client(ObservedServer.PLAIN));

      ClewRequestObservationContext context = last(server);
      assertThat(low(context, "rpc.status_code")).isEqualTo("-32603");
      assertThat(lowKeys(context)).doesNotContain("rpc.response.status_code");
    }

    @Test
    void jsonrpc_protocol_version_is_never_emitted() {
      ObservedServer server = server(TestObservationRegistry.create());

      server.result("tools/list", "{}", server.client(ObservedServer.PLAIN));

      ClewRequestObservationContext context = last(server);
      assertThat(lowKeys(context)).doesNotContain("jsonrpc.protocol.version");
      assertThat(context.getHighCardinalityKeyValue("jsonrpc.protocol.version")).isNull();
    }

    @Test
    void a_meta_traceparent_becomes_the_parent() {
      SimpleTracer tracer = new SimpleTracer();
      ObservationRegistry registry = ObservationRegistry.create();
      registry
          .observationConfig()
          .observationHandler(
              new PropagatingReceiverTracingObservationHandler<>(
                  tracer, new TraceparentPropagator(tracer)));
      ObservedServer server = server(registry);
      String traceId = "4bf92f3577b34da6a3ce929d0e0e4736";
      String parentId = "00f067aa0ba902b7";
      String params =
          "{\"name\":\"echo\",\"arguments\":{\"text\":\"hi\"},\"_meta\":{\"traceparent\":\"00-"
              + traceId
              + "-"
              + parentId
              + "-01\"}}";

      server.result("tools/call", params, server.client(ObservedServer.PLAIN).withoutHeaders());

      SimpleSpan span = tracer.onlySpan();
      assertThat(span.getKind()).isEqualTo(Span.Kind.SERVER);
      assertThat(span.getTraceId()).isEqualTo(traceId);
      assertThat(span.getParentId()).isEqualTo(parentId);
      assertThat(span.getName()).isEqualTo("tools/call echo");
      assertThat(span.getTags()).containsEntry("network.transport", "pipe");
    }

    @Test
    void the_request_id_and_resource_uri_are_sanitised() {
      ObservedServer server = server(TestObservationRegistry.create());
      String id = ("a\nb\u0000c\u2028d\u2029e" + "x".repeat(100)).repeat(5);

      server.send(
          server.json.getNodeFactory().stringNode(id),
          "resources/read",
          "{\"uri\":\"docs://items/a\\nb\\u0007c\"}",
          server.client(ObservedServer.PLAIN));

      ClewRequestObservationContext context = last(server);
      assertThat(context.getRequestId()).hasSizeLessThanOrEqualTo(64);
      assertThat(high(context, "jsonrpc.request.id")).isEqualTo(context.getRequestId());
      assertThat(context.getResourceUri()).isEqualTo("docs://items/abc");
      assertThat(high(context, "mcp.resource.uri")).isEqualTo("docs://items/abc");
      for (String value : List.of(context.getRequestId(), context.getResourceUri())) {
        assertThat(value.chars())
            .noneMatch(c -> Character.isISOControl(c) || c == '\u2028' || c == '\u2029');
      }
    }

    @Test
    void resource_target_is_the_template_not_the_uri() {
      ObservedServer server = server(TestObservationRegistry.create());

      server.result(
          "resources/read", "{\"uri\":\"docs://items/42\"}", server.client(ObservedServer.PLAIN));

      ClewRequestObservationContext context = last(server);
      assertThat(context.getTarget()).isEqualTo("docs://items/{id}");
      assertThat(context.getResourceUri()).isEqualTo("docs://items/42");
      assertThat(context.getContextualName()).isEqualTo("resources/read");
      assertThat(context.getLowCardinalityKeyValues().stream().map(KeyValue::getValue))
          .noneMatch(value -> value.contains("42"));
    }

    @Test
    void a_file_view_read_is_observed_under_its_uri() {
      ObservedServer server = server(TestObservationRegistry.create());

      server.result(
          "resources/read",
          "{\"uri\":\"" + ObservedServer.VIEW + "\"}",
          server.client(ObservedServer.PLAIN));

      ClewRequestObservationContext context = last(server);
      assertThat(context.getTarget()).isEqualTo(ObservedServer.VIEW);
      assertThat(context.getResourceUri()).isEqualTo(ObservedServer.VIEW);
      assertThat(context.getContextualName()).isEqualTo("resources/read");
    }

    @Test
    void request_context_carries_the_identity() {
      ObservedServer server = server(TestObservationRegistry.create());
      ClewIdentity alice = new ClewIdentity("https://issuer", "alice", ClewClaims.NONE);

      server.result(
          "tools/call",
          "{\"name\":\"echo\",\"arguments\":{\"text\":\"hi\"}}",
          server.client(ObservedServer.PLAIN).withIdentity(alice));

      assertThat(last(server).getIdentity()).isEqualTo(alice);
    }

    @Test
    void a_noop_registry_never_builds_a_request_context() {
      ObservedServer server = new ObservedServer(ClewObservations.NOOP);
      servers.add(server);

      assertThat(server.contextsBuiltForCounted()).isZero();
    }

    @Test
    void an_observing_registry_builds_one_request_context() {
      ObservedServer server = server(TestObservationRegistry.create());

      assertThat(server.contextsBuiltForCounted()).isEqualTo(1);
      assertThat(server.stopped(ClewRequestObservationContext.class)).hasSize(1);
    }
  }

  @Nested
  class Failing_handlers {

    /** Where a failing handler fails. */
    enum Phase {
      START,
      STOP
    }

    /** A handler of request observations that fails in the given phase. */
    private static ObservationHandler<ClewRequestObservationContext> failing(
        Phase phase, RuntimeException failure) {
      return new ObservationHandler<>() {
        @Override
        public void onStart(ClewRequestObservationContext context) {
          failIn(Phase.START);
        }

        @Override
        public void onStop(ClewRequestObservationContext context) {
          failIn(Phase.STOP);
        }

        private void failIn(Phase current) {
          if (current == phase) {
            throw failure;
          }
        }

        @Override
        public boolean supportsContext(Observation.Context context) {
          return context instanceof ClewRequestObservationContext;
        }
      };
    }

    private ObservedServer failingServer(Phase phase, RuntimeException failure) {
      ObservationRegistry registry = ObservationRegistry.create();
      ObservedServer server = server(registry);
      registry.observationConfig().observationHandler(failing(phase, failure));
      return server;
    }

    @Test
    void a_failing_start_leaves_the_engine_unanswered() {
      IllegalStateException failure = new IllegalStateException("the tracer is down");
      ObservedServer server = failingServer(Phase.START, failure);
      RecordingSink sink = new RecordingSink();
      JsonRpcRequest request = counted(server);
      RequestContext client = server.client(ObservedServer.PLAIN);

      assertThatThrownBy(() -> server.engine.handle(request, client, sink)).isSameAs(failure);
      assertThat(sink.responses()).isEmpty();
    }

    @Test
    void a_failing_stop_leaves_the_engine_after_the_one_response() {
      IllegalStateException failure = new IllegalStateException("the meter is full");
      ObservedServer server = failingServer(Phase.STOP, failure);
      RecordingSink sink = new RecordingSink();
      JsonRpcRequest request = counted(server);
      RequestContext client = server.client(ObservedServer.PLAIN);

      assertThatThrownBy(() -> server.engine.handle(request, client, sink)).isSameAs(failure);
      assertThat(sink.responses()).singleElement().isInstanceOf(JsonRpcResult.class);
    }

    private static JsonRpcRequest counted(ObservedServer server) {
      return new JsonRpcRequest(
          server.json.getNodeFactory().numberNode(7), "test/counted", server.json.readTree("{}"));
    }
  }

  @Nested
  class Targets {

    @Test
    void the_span_is_named_after_a_target_set_during_handling() {
      SimpleTracer tracer = new SimpleTracer();
      ObservationRegistry registry = ObservationRegistry.create();
      registry
          .observationConfig()
          .observationHandler(
              new PropagatingReceiverTracingObservationHandler<>(
                  tracer, new TraceparentPropagator(tracer)));
      ObservedServer server = server(registry);

      server.result(
          "prompts/get",
          "{\"name\":\"greeting\",\"arguments\":{\"name\":\"Ada\"}}",
          server.client(ObservedServer.PLAIN));

      // The span starts before the handler names the target; it is renamed when it stops.
      assertThat(tracer.onlySpan().getName()).isEqualTo("prompts/get greeting");
    }

    @Test
    void an_unknown_tool_leaves_the_target_unset() {
      ObservedServer server = server(TestObservationRegistry.create());

      server.send("tools/call", "{\"name\":\"nope\"}", server.client(ObservedServer.PLAIN));

      ClewRequestObservationContext context = last(server);
      assertThat(context.getTarget()).isNull();
      assertThat(low(context, "gen_ai.tool.name")).isNull();
      assertThat(allValues(context)).doesNotContain("nope");
    }

    @Test
    void a_refused_read_names_the_registered_template() {
      ObservedServer server = server(TestObservationRegistry.create());

      JsonRpcResponse response =
          server.send(
              "resources/read", "{\"uri\":\"vault://7\"}", server.client(ObservedServer.PLAIN));

      assertThat(response).isInstanceOf(JsonRpcError.class);
      ClewRequestObservationContext context = last(server);
      assertThat(context.getTarget()).isEqualTo("vault://{id}");
      assertThat(context.getResourceUri()).isEqualTo("vault://7");
    }

    @Test
    void a_completion_of_a_prompt_names_the_prompt() {
      ObservedServer server = server(TestObservationRegistry.create());

      server.result(
          "completion/complete",
          "{\"ref\":{\"type\":\"ref/prompt\",\"name\":\"greeting\"},"
              + "\"argument\":{\"name\":\"name\",\"value\":\"A\"}}",
          server.client(ObservedServer.PLAIN));

      ClewRequestObservationContext context = last(server);
      assertThat(context.getContextualName()).isEqualTo("completion/complete greeting");
      assertThat(low(context, "gen_ai.prompt.name")).isEqualTo("greeting");
      assertThat(lowKeys(context)).doesNotContain("gen_ai.tool.name", "gen_ai.operation.name");
    }

    @Test
    void a_completion_of_a_resource_template_names_no_prompt() {
      ObservedServer server = server(TestObservationRegistry.create());

      server.result(
          "completion/complete",
          "{\"ref\":{\"type\":\"ref/resource\",\"uri\":\"docs://items/{id}\"},"
              + "\"argument\":{\"name\":\"id\",\"value\":\"4\"}}",
          server.client(ObservedServer.PLAIN));

      ClewRequestObservationContext context = last(server);
      assertThat(context.getContextualName()).isEqualTo("completion/complete");
      assertThat(lowKeys(context)).doesNotContain("gen_ai.prompt.name");
    }

    @Test
    void a_resource_read_matches_the_template_once() {
      ObservedServer server = server(TestObservationRegistry.create());

      server.result(
          "resources/read", "{\"uri\":\"docs://items/42\"}", server.client(ObservedServer.PLAIN));

      assertThat(server.itemGate.visibilityChecks).hasValue(1);
      assertThat(last(server).getTarget()).isEqualTo("docs://items/{id}");
    }
  }

  @Nested
  class Steps {

    @Test
    void only_executed_steps_are_observed() {
      ObservedServer server = server(TestObservationRegistry.create());
      RequestContext client = server.client(ObservedServer.PLAIN);

      JsonNode asked = server.result("tools/call", "{\"name\":\"ticket\"}", client);
      String state = asked.get("requestState").asString();
      JsonNode done =
          server.result(
              "tools/call",
              "{\"name\":\"ticket\",\"requestState\":\""
                  + state
                  + "\",\"inputResponses\":"
                  + ObservedServer.ANSWER
                  + "}",
              client);

      assertThat(done.get("content").get(0).get("text").asString()).isEqualTo("ticket Ada");
      assertThat(server.seen.stepRuns).hasValue(1);
      List<ClewTaskObservationContext> steps = server.stopped(ClewTaskObservationContext.class);
      assertThat(steps).hasSize(1);
      ClewTaskObservationContext step = steps.getFirst();
      assertThat(step.getName()).isEqualTo("clew.step.duration");
      assertThat(step.getKind()).isEqualTo(Kind.STEP);
      assertThat(step.getStepName()).isEqualTo("a");
      assertThat(step.getToolName()).isEqualTo("ticket");
      assertThat(step.getShortTaskId()).isNull();
      assertThat(step.getOwner()).isEqualTo(ClewIdentity.ANONYMOUS);
      assertThat(low(step, "gen_ai.tool.name")).isEqualTo("ticket");
      assertThat(high(step, "clew.step.name")).isEqualTo("a");
      assertThat(step.getParentObservation().getContextView())
          .isInstanceOf(ClewRequestObservationContext.class);
    }
  }

  @Nested
  class Tasks {

    private List<ClewTaskObservationContext> rounds(ObservedServer server) {
      return server.stopped(ClewTaskObservationContext.class).stream()
          .filter(context -> context.getKind() == Kind.ROUND)
          .toList();
    }

    private String createTask(ObservedServer server, String tool) {
      JsonNode created =
          server.result(
              "tools/call", "{\"name\":\"" + tool + "\"}", server.client(ObservedServer.TASKS));
      assertThat(created.get("resultType").asString()).isEqualTo("task");
      return created.get("taskId").asString();
    }

    @Test
    void a_task_round_records_tool_short_id_and_outcome() throws InterruptedException {
      ObservedServer server = server(TestObservationRegistry.create());
      server.seen.release.countDown();

      String taskId = createTask(server, "blocking");
      server.awaitTasks();

      List<ClewTaskObservationContext> rounds = rounds(server);
      assertThat(rounds).hasSize(1);
      ClewTaskObservationContext round = rounds.getFirst();
      assertThat(round.getName()).isEqualTo("clew.task.round.duration");
      assertThat(round.getToolName()).isEqualTo("blocking");
      assertThat(round.getShortTaskId()).hasSize(8).isEqualTo(TaskIds.shortId(taskId));
      assertThat(round.getOwner()).isEqualTo(ClewIdentity.ANONYMOUS);
      assertThat(round.getOutcome()).isEqualTo(Outcome.COMPLETED);
      assertThat(low(round, "clew.task.outcome")).isEqualTo("completed");
      assertThat(low(round, "gen_ai.tool.name")).isEqualTo("blocking");
      assertThat(high(round, "clew.task.id")).isEqualTo(TaskIds.shortId(taskId));
      ClewTaskObservationContext step =
          server.stopped(ClewTaskObservationContext.class).stream()
              .filter(context -> context.getKind() == Kind.STEP)
              .findFirst()
              .orElseThrow();
      assertThat(step.getShortTaskId()).isEqualTo(TaskIds.shortId(taskId));
      assertThat(step.getToolName()).isEqualTo("blocking");
      assertThat(step.getParentObservation().getContextView()).isSameAs(round);
    }

    @Test
    void task_changes_are_on_the_observations() throws InterruptedException {
      ObservedServer server = server(TestObservationRegistry.create());
      RequestContext client = server.client(ObservedServer.TASKS);

      String taskId = createTask(server, "survey");
      ClewRequestObservationContext call = last(server);
      assertThat(call.getShortTaskId()).isEqualTo(TaskIds.shortId(taskId));
      assertThat(high(call, "clew.task.id")).isEqualTo(TaskIds.shortId(taskId));

      server.awaitTasks();
      assertThat(rounds(server))
          .extracting(ClewTaskObservationContext::getOutcome)
          .containsExactly(Outcome.INPUT_REQUIRED);

      server.result(
          "tasks/update",
          "{\"taskId\":\"" + taskId + "\",\"inputResponses\":" + ObservedServer.ANSWER + "}",
          client);
      ClewRequestObservationContext update = last(server);
      assertThat(update.getShortTaskId()).isEqualTo(TaskIds.shortId(taskId));

      server.awaitTasks();
      assertThat(rounds(server))
          .extracting(ClewTaskObservationContext::getOutcome)
          .containsExactly(Outcome.INPUT_REQUIRED, Outcome.COMPLETED);
      assertThat(server.store.get(taskId).orElseThrow().phase().state())
          .isEqualTo(TaskState.COMPLETED);
    }

    @Test
    void a_cancel_is_on_the_request_once_and_stops_the_round() throws InterruptedException {
      ObservedServer server = server(TestObservationRegistry.create());
      RequestContext client = server.client(ObservedServer.TASKS);
      String taskId = createTask(server, "blocking");
      assertThat(server.seen.blocked.await(10, TimeUnit.SECONDS)).isTrue();

      server.result("tasks/cancel", "{\"taskId\":\"" + taskId + "\"}", client);
      ClewRequestObservationContext cancel = last(server);
      server.result("tasks/cancel", "{\"taskId\":\"" + taskId + "\"}", client);
      ClewRequestObservationContext again = last(server);
      server.awaitTasks();

      assertThat(cancel.getShortTaskId()).isEqualTo(TaskIds.shortId(taskId));
      assertThat(again.getShortTaskId()).isNull();
      assertThat(rounds(server))
          .extracting(ClewTaskObservationContext::getOutcome)
          .containsExactly(Outcome.CANCELLED);
    }

    @Test
    void an_abandoned_task_failed_by_policy_is_a_failed_round() {
      ObservedServer server = server(TestObservationRegistry.create());
      String taskId = abandoned(server, "survey", TakeoverPolicy.FAIL);

      server.result(
          "tasks/get", "{\"taskId\":\"" + taskId + "\"}", server.client(ObservedServer.TASKS));

      assertThat(last(server).getShortTaskId()).isNull();
      List<ClewTaskObservationContext> rounds = rounds(server);
      assertThat(rounds).hasSize(1);
      assertThat(rounds.getFirst().getOutcome()).isEqualTo(Outcome.FAILED);
      assertThat(rounds.getFirst().getShortTaskId()).isEqualTo(TaskIds.shortId(taskId));
      assertThat(rounds.getFirst().getParentObservation().getContextView()).isSameAs(last(server));
      assertThat(server.store.get(taskId).orElseThrow().phase().state())
          .isEqualTo(TaskState.FAILED);
    }

    @Test
    void a_takeover_claim_is_no_change() throws InterruptedException {
      ObservedServer server = server(TestObservationRegistry.create());
      server.seen.release.countDown();
      String taskId = abandoned(server, "blocking", TakeoverPolicy.RESUME);

      server.result(
          "tasks/get", "{\"taskId\":\"" + taskId + "\"}", server.client(ObservedServer.TASKS));
      ClewRequestObservationContext get = last(server);
      server.awaitTasks();

      assertThat(get.getShortTaskId()).isNull();
      assertThat(rounds(server))
          .extracting(ClewTaskObservationContext::getOutcome)
          .containsExactly(Outcome.COMPLETED);
    }

    @Test
    void a_takeover_past_its_attempts_is_a_failed_round() {
      ObservedServer server =
          new ObservedServer(new ClewObservations(TestObservationRegistry.create()), 1);
      servers.add(server);
      String taskId = abandoned(server, "blocking", TakeoverPolicy.RESUME);

      server.result(
          "tasks/get", "{\"taskId\":\"" + taskId + "\"}", server.client(ObservedServer.TASKS));

      assertThat(last(server).getShortTaskId()).isNull();
      assertThat(rounds(server))
          .extracting(ClewTaskObservationContext::getOutcome)
          .containsExactly(Outcome.FAILED);
      assertThat(server.store.get(taskId).orElseThrow().phase().state())
          .isEqualTo(TaskState.FAILED);
    }

    @Test
    void a_closing_node_hands_its_task_off() throws InterruptedException {
      ObservedServer server = server(TestObservationRegistry.create());
      createTask(server, "blocking");
      assertThat(server.seen.blocked.await(10, TimeUnit.SECONDS)).isTrue();

      server.runner.close();
      server.awaitTasks();

      assertThat(rounds(server))
          .extracting(ClewTaskObservationContext::getOutcome)
          .containsExactly(Outcome.HANDED_OFF);
      assertThat(low(rounds(server).getFirst(), "clew.task.outcome")).isEqualTo("handed_off");
    }

    @Test
    void a_closing_node_keeps_the_lease_of_a_task_that_fails_if_lost() throws InterruptedException {
      ObservedServer server = server(TestObservationRegistry.create());
      createTask(server, "fragile");
      assertThat(server.seen.blocked.await(10, TimeUnit.SECONDS)).isTrue();

      server.runner.close();
      server.awaitTasks();

      assertThat(rounds(server))
          .extracting(ClewTaskObservationContext::getOutcome)
          .containsExactly(Outcome.LEASE_LOST);
    }

    /** Stores a working task of {@code tool} whose lease, of another node, has expired. */
    private String abandoned(ObservedServer server, String tool, TakeoverPolicy policy) {
      String taskId = TaskIds.newId();
      TaskRequest request =
          new TaskRequest(
              tool,
              server.json.createObjectNode(),
              (ObjectNode) server.json.readTree(ObservedServer.TASKS),
              null,
              TaskIdentity.attributes(ClewIdentity.ANONYMOUS, server.json),
              policy,
              ObservedServer.T0,
              Duration.ofHours(1));
      server.store.create(
          TaskRecord.of(taskId, "exec-1", request, server.json.createArrayNode())
              .withLease(new Lease("node-b", ObservedServer.T0.plusSeconds(30), "token")));
      server.clock.advance(Duration.ofMinutes(1));
      return taskId;
    }

    @Test
    void the_full_task_id_never_reaches_mdc_or_the_observation() throws InterruptedException {
      ObservedServer server = server(TestObservationRegistry.create());

      String taskId = createTask(server, "survey");
      server.awaitTasks();

      String shortId = TaskIds.shortId(taskId);
      assertThat(server.seen.mdc).hasSize(1);
      Map<String, String> mdc = server.seen.mdc.getFirst();
      assertThat(mdc).containsEntry(ClewMdc.TASK_ID, shortId);
      assertThat(mdc.values()).noneMatch(value -> value.contains(taskId));
      assertThat(server.logs.list)
          .map(ILoggingEvent::getFormattedMessage)
          .noneMatch(message -> message.contains(taskId));
      assertThat(server.recorder.stopped).isNotEmpty();
      for (Observation.Context context : server.recorder.stopped) {
        assertThat(allValues(context)).noneMatch(value -> value.contains(taskId));
        if (context instanceof ClewTaskObservationContext task) {
          assertThat(task.getShortTaskId()).isEqualTo(shortId);
        }
        if (context instanceof ClewRequestObservationContext request) {
          assertThat(request.getShortTaskId()).isEqualTo(shortId);
        }
      }
    }
  }

  @Nested
  class Conventions {

    @Test
    void a_global_convention_replaces_the_default_request_name() {
      TestObservationRegistry registry = TestObservationRegistry.create();
      registry.observationConfig().observationConvention(new TenantRequestConvention());
      ObservedServer server = server(registry);

      server.result(
          "tools/call",
          "{\"name\":\"echo\",\"arguments\":{\"text\":\"hi\"}}",
          server.client(ObservedServer.PLAIN));

      assertThat(registry).hasNumberOfObservationsWithNameEqualTo("tenant.requests", 1);
      ClewRequestObservationContext context = last(server);
      assertThat(context.getName()).isEqualTo("tenant.requests");
      assertThat(context.getContextualName()).isEqualTo("tools/call echo");
      assertThat(low(context, "gen_ai.tool.name")).isEqualTo("echo");
    }

    @Test
    void a_global_convention_replaces_the_default_round_name() throws InterruptedException {
      TestObservationRegistry registry = TestObservationRegistry.create();
      registry.observationConfig().observationConvention(new TenantRoundConvention());
      ObservedServer server = server(registry);
      server.seen.release.countDown();

      server.result("tools/call", "{\"name\":\"blocking\"}", server.client(ObservedServer.TASKS));
      server.awaitTasks();

      assertThat(server.stopped(ClewTaskObservationContext.class))
          .extracting(Observation.Context::getName)
          .containsExactlyInAnyOrder("clew.step.duration", "tenant.rounds");
      ClewTaskObservationContext round =
          server.stopped(ClewTaskObservationContext.class).stream()
              .filter(context -> context.getKind() == Kind.ROUND)
              .findFirst()
              .orElseThrow();
      assertThat(low(round, "clew.task.outcome")).isEqualTo("completed");
    }

    @Test
    void a_registry_without_handlers_observes_nothing() {
      ClewObservations observations = new ClewObservations(ObservationRegistry.create());

      assertThat(observations.isNoop()).isTrue();
      assertThat(observations.observeStep("a", () -> "ran")).isEqualTo("ran");
    }

    @Test
    void a_request_id_is_its_text() {
      assertThat(ClewObservations.requestId(null)).isNull();
      assertThat(ClewObservations.requestId(JsonNodeFactory.instance.numberNode(42)))
          .isEqualTo("42");
      assertThat(ClewObservations.requestId(JsonNodeFactory.instance.stringNode("abc")))
          .isEqualTo("abc");
      assertThat(ClewObservations.requestId(JsonNodeFactory.instance.stringNode("x".repeat(64))))
          .isEqualTo("x".repeat(64));
      assertThat(ClewObservations.requestId(JsonNodeFactory.instance.stringNode("x".repeat(65))))
          .isEqualTo("x".repeat(61) + "...");
      assertThat(ClewObservations.requestId(JsonNodeFactory.instance.stringNode("a\u2029b")))
          .isEqualTo("ab");
    }

    @Test
    void a_request_id_with_control_characters_is_sanitised() {
      assertThat(ClewObservations.requestId(JsonNodeFactory.instance.stringNode("a\r\nb\u0000c")))
          .isEqualTo("abc");
      assertThat(
              ClewObservations.requestId(
                  JsonNodeFactory.instance.stringNode("\n".repeat(10) + "y".repeat(70))))
          .isEqualTo("y".repeat(61) + "...");
    }

    @Test
    void a_64_character_request_id_is_kept_whole() {
      String sixtyTwo = "z".repeat(62);
      String sixtyFour = "z".repeat(64);

      assertThat(ClewObservations.requestId(JsonNodeFactory.instance.stringNode(sixtyTwo)))
          .isEqualTo(sixtyTwo);
      assertThat(ClewObservations.requestId(JsonNodeFactory.instance.stringNode(sixtyFour)))
          .isEqualTo(sixtyFour);
    }
  }

  /** Renames every request observation. */
  private static final class TenantRequestConvention extends DefaultClewRequestObservationConvention
      implements GlobalObservationConvention<ClewRequestObservationContext> {

    @Override
    public String getName() {
      return "tenant.requests";
    }
  }

  /** Renames round observations only; steps keep the default. */
  private static final class TenantRoundConvention extends DefaultClewTaskObservationConvention
      implements GlobalObservationConvention<ClewTaskObservationContext> {

    TenantRoundConvention() {
      super("tenant.rounds");
    }

    @Override
    public boolean supportsContext(Observation.Context context) {
      return context instanceof ClewTaskObservationContext task && task.getKind() == Kind.ROUND;
    }
  }

  /** Reads a W3C {@code traceparent} through the receiver context's getter. */
  private record TraceparentPropagator(SimpleTracer tracer) implements Propagator {

    @Override
    public List<String> fields() {
      return List.of("traceparent");
    }

    @Override
    public <C> void inject(TraceContext context, C carrier, Setter<C> setter) {
      throw new UnsupportedOperationException("inject");
    }

    @Override
    public <C> Span.Builder extract(C carrier, Getter<C> getter) {
      String traceparent = getter.get(carrier, "traceparent");
      if (traceparent == null) {
        return tracer.spanBuilder();
      }
      String[] parts = traceparent.split("-");
      TraceContext parent =
          tracer.traceContextBuilder().traceId(parts[1]).spanId(parts[2]).sampled(true).build();
      return tracer.spanBuilder().setParent(parent);
    }
  }
}
