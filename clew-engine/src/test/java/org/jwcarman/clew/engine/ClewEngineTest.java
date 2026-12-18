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
package org.jwcarman.clew.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.handler.internal.HandlerContext;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcError;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcRequest;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResult;
import org.jwcarman.clew.model.ProtocolVersion;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewEngineTest {

  private static final JsonNodeFactory NODES = JsonNodeFactory.instance;
  private static final RequestContext CTX = context(ProtocolVersion.CURRENT);

  private final MethodRegistry registry = new MethodRegistry();
  private final ClewEngine engine = new ClewEngine(registry);
  private final RecordingSink sink = new RecordingSink();
  private final Logger engineLogger = (Logger) LoggerFactory.getLogger(ClewEngine.class);
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
  private Level originalLevel;
  private boolean originalAdditive;

  @BeforeEach
  void attach_log_appender() {
    originalLevel = engineLogger.getLevel();
    originalAdditive = engineLogger.isAdditive();
    engineLogger.setLevel(Level.DEBUG);
    engineLogger.setAdditive(false);
    logs.start();
    engineLogger.addAppender(logs);
  }

  @AfterEach
  void detach_log_appender() {
    engineLogger.detachAppender(logs);
    engineLogger.setLevel(originalLevel);
    engineLogger.setAdditive(originalAdditive);
    logs.stop();
    // clear any interrupt flag a test left behind
    Thread.interrupted();
  }

  private static RequestContext context(String version) {
    return RequestContext.of(new RequestMeta(version, NODES.objectNode(), null));
  }

  private static JsonRpcRequest request(String method) {
    return new JsonRpcRequest(NODES.numberNode(7), method, null);
  }

  private JsonRpcError onlyError() {
    assertThat(sink.responses()).hasSize(1);
    return (JsonRpcError) sink.responses().get(0);
  }

  @Nested
  class Dispatching {

    @Test
    void routes_request_to_registered_handler_and_responds_with_result() {
      JsonNode result = NODES.objectNode().put("ok", true);
      registry.register("ping", (params, ctx, s) -> result);

      engine.handle(request("ping"), CTX, sink);

      assertThat(sink.responses()).containsExactly(new JsonRpcResult(NODES.numberNode(7), result));
    }

    @Test
    void passes_params_and_context_to_the_handler() {
      var params = NODES.objectNode().put("a", 1);
      registry.register("echo", (p, ctx, s) -> p);
      var req = new JsonRpcRequest(NODES.numberNode(1), "echo", params);

      engine.handle(req, CTX, sink);

      assertThat(sink.responses()).containsExactly(new JsonRpcResult(NODES.numberNode(1), params));
    }

    @Test
    void notifications_from_handler_precede_the_response() {
      var progress = new JsonRpcNotification("notifications/progress", null);
      registry.register(
          "slow",
          (p, ctx, s) -> {
            s.notify(progress);
            return NODES.objectNode();
          });

      engine.handle(request("slow"), CTX, sink);

      assertThat(sink.events()).hasSize(2);
      assertThat(sink.events().get(0)).isEqualTo(progress);
      assertThat(sink.events().get(1)).isInstanceOf(JsonRpcResult.class);
    }

    @Test
    void a_notification_passed_to_handle_sends_nothing_to_the_sink() {
      engine.handle(new JsonRpcNotification("notifications/whatever", null), CTX, sink);

      assertThat(sink.events()).isEmpty();
    }

    @Test
    void a_response_passed_to_handle_is_rejected() {
      var response = new JsonRpcResult(NODES.numberNode(1), NODES.objectNode());

      assertThatThrownBy(() -> engine.handle(response, CTX, sink))
          .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void unknown_notifications_are_ignored_and_logged_at_debug() {
      engine.handleNotification(new JsonRpcNotification("notifications/unknown", null), CTX);

      assertThat(logs.list).extracting(ILoggingEvent::getLevel).containsExactly(Level.DEBUG);
    }
  }

  @Nested
  class Errors {

    @Test
    void unknown_method_responds_method_not_found_echoing_the_id() {
      engine.handle(request("nope"), CTX, sink);

      var error = onlyError();
      assertThat(error.code()).isEqualTo(-32601);
      assertThat(error.id()).isEqualTo(NODES.numberNode(7));
    }

    @Test
    void an_unknown_method_is_echoed_without_control_characters() {
      engine.handle(request("no\npe\u0007"), CTX, sink);

      assertThat(onlyError().message()).isEqualTo("Method not found: nope");
    }

    @Test
    void clew_exception_becomes_error_preserving_code_message_and_data() {
      var data = NODES.objectNode().put("why", "because");
      registry.register(
          "bad",
          (p, ctx, s) -> {
            throw new JsonRpcException.ProtocolError(-32020, "mismatch", data);
          });

      engine.handle(request("bad"), CTX, sink);

      var error = onlyError();
      assertThat(error.code()).isEqualTo(-32020);
      assertThat(error.message()).isEqualTo("mismatch");
      assertThat(error.data()).isEqualTo(data);
      assertThat(error.id()).isEqualTo(NODES.numberNode(7));
    }

    @Test
    void unchecked_exception_becomes_internal_error_without_leaking_details() {
      registry.register(
          "boom",
          (p, ctx, s) -> {
            throw new IllegalStateException("secret database password");
          });

      engine.handle(request("boom"), CTX, sink);

      var error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INTERNAL_ERROR);
      assertThat(error.message()).doesNotContain("secret");
      assertThat(error.data()).isNull();
    }

    @Test
    void unchecked_exception_is_logged_at_warn_with_its_stack_trace() {
      var failure = new IllegalStateException("secret database password");
      registry.register(
          "boom",
          (p, ctx, s) -> {
            throw failure;
          });

      engine.handle(request("boom"), CTX, sink);

      assertThat(logs.list)
          .filteredOn(e -> e.getLevel() == Level.WARN)
          .singleElement()
          .satisfies(e -> assertThat(e.getThrowableProxy().getMessage()).contains("secret"));
    }

    @Test
    void a_null_result_becomes_internal_error() {
      registry.register("null", (p, ctx, s) -> null);

      engine.handle(request("null"), CTX, sink);

      assertThat(onlyError().code()).isEqualTo(ErrorCodes.INTERNAL_ERROR);
    }
  }

  @Nested
  class Protocol_version {

    @Test
    void unsupported_version_responds_with_error_data_listing_supported_versions() {
      registry.register(
          "ping",
          (p, ctx, s) -> {
            throw new AssertionError("handler must not run");
          });
      var old = context("2025-01-01");

      engine.handle(request("ping"), old, sink);

      var error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.UNSUPPORTED_PROTOCOL_VERSION);
      assertThat(error.id()).isEqualTo(NODES.numberNode(7));
      var expected = NODES.objectNode().put("requested", "2025-01-01");
      expected.set("supported", NODES.arrayNode().add("2026-07-28"));
      assertThat(error.data()).isEqualTo(expected);
    }

    @Test
    void missing_meta_is_invalid_params_and_never_invokes_the_handler() {
      registry.register(
          "ping",
          (p, ctx, s) -> {
            throw new AssertionError("handler must not run");
          });

      engine.handle(request("ping"), RequestContext.of(null), sink);

      var error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(error.message()).isEqualTo("Missing _meta");
      assertThat(error.id()).isEqualTo(NODES.numberNode(7));
    }

    @Test
    void meta_without_client_capabilities_is_invalid_params_and_never_invokes_the_handler() {
      registry.register(
          "ping",
          (p, ctx, s) -> {
            throw new AssertionError("handler must not run");
          });

      engine.handle(
          request("ping"),
          RequestContext.of(RequestMeta.notification(ProtocolVersion.CURRENT)),
          sink);

      var error = onlyError();
      assertThat(error.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(error.message()).isEqualTo("Missing client capabilities");
      assertThat(error.id()).isEqualTo(NODES.numberNode(7));
    }

    @Test
    void an_unsupported_version_is_reported_before_missing_client_capabilities() {
      registry.register(
          "ping",
          (p, ctx, s) -> {
            throw new AssertionError("handler must not run");
          });

      engine.handle(
          request("ping"), RequestContext.of(RequestMeta.notification("2025-01-01")), sink);

      assertThat(onlyError().code()).isEqualTo(ErrorCodes.UNSUPPORTED_PROTOCOL_VERSION);
    }

    @Test
    void server_discover_is_not_exempt() {
      engine.handle(request("server/discover"), context("2025-01-01"), sink);

      assertThat(onlyError().code()).isEqualTo(ErrorCodes.UNSUPPORTED_PROTOCOL_VERSION);
    }
  }

  @Nested
  class Notification_version {

    private final JsonRpcNotification notification =
        new JsonRpcNotification("notifications/cancelled", null);

    private List<String> debugMessages() {
      return logs.list.stream()
          .filter(e -> e.getLevel() == Level.DEBUG)
          .map(ILoggingEvent::getFormattedMessage)
          .toList();
    }

    @Test
    void a_notification_with_an_unsupported_version_is_ignored_at_debug() {
      engine.handleNotification(
          notification, RequestContext.of(RequestMeta.notification("2025-01-01")));

      assertThat(debugMessages())
          .singleElement()
          .asString()
          .contains("unsupported protocol version")
          .contains("2025-01-01")
          .contains("notifications/cancelled");
    }

    @Test
    void a_notification_without_meta_is_ignored_as_unsupported() {
      engine.handleNotification(notification, RequestContext.of(null));

      assertThat(debugMessages())
          .singleElement()
          .asString()
          .contains("unsupported protocol version");
    }

    @Test
    void a_notification_with_the_supported_version_is_not_reported_as_unsupported() {
      engine.handleNotification(
          notification, RequestContext.of(RequestMeta.notification(ProtocolVersion.CURRENT)));

      assertThat(debugMessages())
          .singleElement()
          .asString()
          .doesNotContain("unsupported")
          .contains("notifications/cancelled");
    }

    @Test
    void handle_routes_a_notification_with_its_context() {
      engine.handle(notification, RequestContext.of(RequestMeta.notification("2025-01-01")), sink);

      assertThat(sink.events()).isEmpty();
      assertThat(debugMessages())
          .singleElement()
          .asString()
          .contains("unsupported protocol version");
    }
  }

  @Nested
  class Exactly_once {

    @Test
    void handler_cannot_respond_twice_through_the_sink_it_is_given() {
      var seen = new IllegalStateException[1];
      registry.register(
          "greedy",
          (p, ctx, s) -> {
            var first = new JsonRpcResult(NODES.numberNode(7), NODES.objectNode());
            s.respond(first);
            try {
              s.respond(first);
            } catch (IllegalStateException e) {
              seen[0] = e;
            }
            return NODES.objectNode();
          });

      engine.handle(request("greedy"), CTX, sink);

      assertThat(seen[0]).isNotNull();
      assertThat(sink.responses()).hasSize(1);
    }

    @Test
    void handler_cannot_notify_after_responding() {
      var seen = new IllegalStateException[1];
      registry.register(
          "late",
          (p, ctx, s) -> {
            s.respond(new JsonRpcResult(NODES.numberNode(7), NODES.objectNode()));
            try {
              s.notify(new JsonRpcNotification("notifications/progress", null));
            } catch (IllegalStateException e) {
              seen[0] = e;
            }
            return NODES.objectNode();
          });

      engine.handle(request("late"), CTX, sink);

      assertThat(seen[0]).isNotNull();
      assertThat(sink.events()).hasSize(1);
    }
  }

  @Nested
  class Thread_confinement {

    @Test
    void sink_use_from_another_thread_is_rejected_and_reaches_nothing() {
      var seen = new IllegalStateException[2];
      registry.register(
          "fanout",
          (p, ctx, s) -> {
            var worker =
                new Thread(() -> {
                  try {
                    s.notify(new JsonRpcNotification("notifications/progress", null));
                  } catch (IllegalStateException e) {
                    seen[0] = e;
                  }
                  try {
                    s.respond(new JsonRpcResult(NODES.numberNode(7), NODES.objectNode()));
                  } catch (IllegalStateException e) {
                    seen[1] = e;
                  }
                });
            worker.start();
            try {
              worker.join();
            } catch (InterruptedException e) {
              throw new IllegalStateException(e);
            }
            return NODES.objectNode();
          });

      engine.handle(request("fanout"), CTX, sink);

      assertThat(seen[0]).hasMessageContaining("request thread");
      assertThat(seen[1]).hasMessageContaining("request thread");
      assertThat(sink.events()).hasSize(1);
      assertThat(sink.responses()).hasSize(1);
    }
  }

  @Nested
  class Cancellation_by_interrupt {

    @Test
    void wrapped_interrupted_exception_sends_no_response_and_no_error_log() {
      registry.register(
          "cancelled",
          (p, ctx, s) -> {
            throw new IllegalStateException(new InterruptedException("cancelled"));
          });

      engine.handle(request("cancelled"), CTX, sink);

      assertThat(sink.events()).isEmpty();
      assertThat(logs.list)
          .extracting(ILoggingEvent::getLevel)
          .doesNotContain(Level.ERROR, Level.WARN);
    }

    @Test
    void wrapped_interrupted_exception_preserves_the_interrupt_flag() {
      registry.register(
          "cancelled",
          (p, ctx, s) -> {
            throw new IllegalStateException(new InterruptedException("cancelled"));
          });

      engine.handle(request("cancelled"), CTX, sink);

      assertThat(Thread.currentThread().isInterrupted()).isTrue();
    }

    @Test
    void any_exception_on_an_interrupted_thread_counts_as_cancellation() {
      registry.register(
          "cancelled",
          (p, ctx, s) -> {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("something else");
          });

      engine.handle(request("cancelled"), CTX, sink);

      assertThat(sink.events()).isEmpty();
      assertThat(logs.list)
          .extracting(ILoggingEvent::getLevel)
          .doesNotContain(Level.ERROR, Level.WARN);
    }

    @Test
    void a_cancelled_clew_exception_is_also_not_sent() {
      registry.register(
          "cancelled",
          (p, ctx, s) -> {
            Thread.currentThread().interrupt();
            throw new JsonRpcException.InvalidParams("late");
          });

      engine.handle(request("cancelled"), CTX, sink);

      assertThat(sink.events()).isEmpty();
    }

    @Test
    void cancellation_is_logged_at_debug() {
      registry.register(
          "cancelled",
          (p, ctx, s) -> {
            throw new IllegalStateException(new InterruptedException());
          });

      engine.handle(request("cancelled"), CTX, sink);

      assertThat(logs.list).extracting(ILoggingEvent::getLevel).contains(Level.DEBUG);
      List<String> messages = logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
      assertThat(messages).anyMatch(m -> m.contains("cancel"));
    }
  }

  @Nested
  class Cancellation_by_notification {

    private static final String ALICE = "alice";
    private static final long WAIT_SECONDS = 5;

    private final CountDownLatch started = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final AtomicBoolean interrupted = new AtomicBoolean();
    private final AtomicInteger inFlightWhileRunning = new AtomicInteger(-1);

    @BeforeEach
    void register_a_waiting_handler() {
      registry.register(
          "wait",
          (p, ctx, s) -> {
            inFlightWhileRunning.set(engine.inFlightCount());
            started.countDown();
            try {
              if (!release.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
                throw new IllegalStateException("never released");
              }
            } catch (InterruptedException e) {
              interrupted.set(true);
              Thread.currentThread().interrupt();
              throw new IllegalStateException("cancelled", e);
            }
            return NODES.objectNode().put("done", true);
          });
    }

    private RequestContext as(String principal) {
      return CTX.withPrincipal(principal);
    }

    private RequestContext notificationAs(String principal) {
      return RequestContext.of(RequestMeta.notification(ProtocolVersion.CURRENT))
          .withPrincipal(principal);
    }

    private JsonRpcNotification cancel(JsonNode requestId) {
      var params = NODES.objectNode();
      params.set("requestId", requestId);
      return new JsonRpcNotification("notifications/cancelled", params);
    }

    private JsonRpcNotification cancel(long requestId) {
      return cancel(NODES.numberNode(requestId));
    }

    private Thread start(String method, RequestContext ctx) throws InterruptedException {
      Thread thread = Thread.ofVirtual().start(() -> engine.handle(request(method), ctx, sink));
      assertThat(started.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
      return thread;
    }

    private void finish(Thread thread) throws InterruptedException {
      assertThat(thread.join(Duration.ofSeconds(WAIT_SECONDS))).isTrue();
    }

    private List<String> debugMessages() {
      return logs.list.stream()
          .filter(e -> e.getLevel() == Level.DEBUG)
          .map(ILoggingEvent::getFormattedMessage)
          .toList();
    }

    @Test
    void cancel_from_the_same_principal_ends_with_cancelled_and_no_response() throws Exception {
      Thread thread = start("wait", as(ALICE));

      engine.handleNotification(cancel(7), notificationAs(ALICE));

      finish(thread);
      assertThat(interrupted).isTrue();
      assertThat(sink.responses()).isEmpty();
      assertThat(sink.events()).containsExactly(RecordingSink.CANCELLED);
      assertThat(inFlightWhileRunning).hasValue(1);
      assertThat(engine.inFlightCount()).isZero();
    }

    @Test
    void a_handler_that_swallows_the_interrupt_still_sees_the_cancel_in_its_context()
        throws Exception {
      AtomicBoolean cancelledSeen = new AtomicBoolean();
      AtomicBoolean interruptFlagSeen = new AtomicBoolean(true);
      registry.register(
          "swallow",
          (p, ctx, s) -> {
            HandlerContext context =
                new HandlerContext(null, s, "Handler 'swallow'", JsonMapper.builder().build());
            started.countDown();
            try {
              release.await(WAIT_SECONDS, TimeUnit.SECONDS);
            } catch (InterruptedException _) {
              // swallowed on purpose: the interrupt flag is now clear
            }
            interruptFlagSeen.set(Thread.currentThread().isInterrupted());
            cancelledSeen.set(context.isCancelled());
            return NODES.objectNode();
          });
      Thread thread = start("swallow", as(ALICE));

      engine.handleNotification(cancel(7), notificationAs(ALICE));

      finish(thread);
      assertThat(interruptFlagSeen).isFalse();
      assertThat(cancelledSeen).isTrue();
      assertThat(sink.events()).containsExactly(RecordingSink.CANCELLED);
    }

    @Test
    void cancel_from_another_principal_is_ignored() throws Exception {
      Thread thread = start("wait", as(ALICE));

      engine.handleNotification(cancel(7), notificationAs("mallory"));
      release.countDown();

      finish(thread);
      assertThat(interrupted).isFalse();
      assertThat(sink.responses()).singleElement().isInstanceOf(JsonRpcResult.class);
      assertThat(sink.cancellations()).isZero();
      assertThat(engine.inFlightCount()).isZero();
    }

    @Test
    void anonymous_cancel_is_ignored() throws Exception {
      Thread thread = start("wait", as(ALICE));

      engine.handleNotification(cancel(7), notificationAs(null));
      release.countDown();

      finish(thread);
      assertThat(interrupted).isFalse();
      assertThat(sink.responses()).singleElement().isInstanceOf(JsonRpcResult.class);
      assertThat(debugMessages()).anyMatch(m -> m.contains("anonymous"));
    }

    @Test
    void an_anonymous_request_is_never_registered() throws Exception {
      Thread thread = start("wait", as(null));
      release.countDown();

      finish(thread);
      assertThat(inFlightWhileRunning).hasValue(0);
      assertThat(sink.responses()).singleElement().isInstanceOf(JsonRpcResult.class);
    }

    @Test
    void cancel_for_an_unknown_id_is_ignored() throws Exception {
      Thread thread = start("wait", as(ALICE));

      engine.handleNotification(cancel(99), notificationAs(ALICE));
      release.countDown();

      finish(thread);
      assertThat(interrupted).isFalse();
      assertThat(sink.responses()).singleElement().isInstanceOf(JsonRpcResult.class);
    }

    @Test
    void cancel_with_the_id_as_a_string_does_not_match_a_numeric_id() throws Exception {
      Thread thread = start("wait", as(ALICE));

      engine.handleNotification(cancel(NODES.stringNode("7")), notificationAs(ALICE));
      release.countDown();

      finish(thread);
      assertThat(interrupted).isFalse();
      assertThat(sink.responses()).hasSize(1);
    }

    @Test
    void duplicate_cancels_end_the_request_once() throws Exception {
      Thread thread = start("wait", as(ALICE));

      engine.handleNotification(cancel(7), notificationAs(ALICE));
      engine.handleNotification(cancel(7), notificationAs(ALICE));

      finish(thread);
      assertThat(sink.events()).containsExactly(RecordingSink.CANCELLED);
      assertThat(engine.inFlightCount()).isZero();
    }

    @Test
    void cancel_before_the_request_arrives_is_ignored() throws Exception {
      engine.handleNotification(cancel(7), notificationAs(ALICE));
      release.countDown();

      finish(start("wait", as(ALICE)));
      assertThat(interrupted).isFalse();
      assertThat(sink.responses()).singleElement().isInstanceOf(JsonRpcResult.class);
    }

    @Test
    void cancel_before_the_handler_runs_discards_the_result_it_returns() {
      registry.register(
          "ignores-interrupt",
          (p, ctx, s) -> {
            // The cancel lands after registration but before the handler does any work.
            engine.handleNotification(cancel(7), notificationAs(ALICE));
            return NODES.objectNode();
          });

      engine.handle(request("ignores-interrupt"), as(ALICE), sink);

      assertThat(sink.events()).containsExactly(RecordingSink.CANCELLED);
      assertThat(engine.inFlightCount()).isZero();
    }

    @Test
    void cancel_after_the_response_is_a_no_op() {
      registry.register("ping", (p, ctx, s) -> NODES.objectNode());
      engine.handle(request("ping"), as(ALICE), sink);

      engine.handleNotification(cancel(7), notificationAs(ALICE));

      assertThat(sink.responses()).hasSize(1);
      assertThat(sink.cancellations()).isZero();
      assertThat(Thread.currentThread().isInterrupted()).isFalse();
      assertThat(debugMessages()).anyMatch(m -> m.contains("no request in flight"));
    }

    @Test
    void a_cancelled_handler_that_swallows_the_interrupt_and_throws_logs_no_warn()
        throws Exception {
      registry.register(
          "swallow",
          (p, ctx, s) -> {
            started.countDown();
            try {
              release.await(WAIT_SECONDS, TimeUnit.SECONDS);
            } catch (InterruptedException _) {
              // Catching it cleared the flag; the handler then fails with an unrelated exception.
              throw new IllegalStateException("swallowed the interrupt");
            }
            throw new IllegalStateException("never cancelled");
          });
      Thread thread = start("swallow", as(ALICE));

      engine.handleNotification(cancel(7), notificationAs(ALICE));

      finish(thread);
      assertThat(sink.events()).containsExactly(RecordingSink.CANCELLED);
      assertThat(logs.list)
          .extracting(ILoggingEvent::getLevel)
          .doesNotContain(Level.WARN, Level.ERROR);
      assertThat(engine.inFlightCount()).isZero();
    }

    @Test
    void a_cancelled_handlers_failure_is_logged_at_debug_by_class_only() throws Exception {
      registry.register(
          "swallow",
          (p, ctx, s) -> {
            started.countDown();
            try {
              release.await(WAIT_SECONDS, TimeUnit.SECONDS);
            } catch (InterruptedException _) {
              throw new IllegalStateException("secret detail");
            }
            throw new IllegalStateException("never cancelled");
          });
      Thread thread = start("swallow", as(ALICE));

      engine.handleNotification(cancel(7), notificationAs(ALICE));

      finish(thread);
      assertThat(debugMessages())
          .anyMatch(m -> m.contains("swallow") && m.contains("IllegalStateException"))
          .noneMatch(m -> m.contains("secret detail"));
    }

    @Test
    void stray_interrupt_still_sends_no_response_and_no_cancelled() {
      registry.register(
          "stray",
          (p, ctx, s) -> {
            throw new IllegalStateException(new InterruptedException("not a cancel"));
          });

      engine.handle(request("stray"), as(ALICE), sink);

      assertThat(sink.events()).isEmpty();
      assertThat(engine.inFlightCount()).isZero();
    }

    @Test
    void the_reason_is_logged_safely() throws Exception {
      Thread thread = start("wait", as(ALICE));
      var params = NODES.objectNode().put("requestId", 7).put("reason", "user\nforged line");

      engine.handleNotification(
          new JsonRpcNotification("notifications/cancelled", params), notificationAs(ALICE));

      finish(thread);
      assertThat(debugMessages())
          .anyMatch(m -> m.contains("userforged line"))
          .noneMatch(m -> m.contains("\n"));
    }

    @Test
    void a_cancel_without_a_request_id_is_ignored() {
      engine.handleNotification(
          new JsonRpcNotification("notifications/cancelled", NODES.objectNode()),
          notificationAs(ALICE));

      assertThat(debugMessages()).singleElement().asString().contains("without a valid requestId");
    }

    @Test
    void a_cancel_whose_request_id_is_neither_string_nor_integer_is_ignored() {
      engine.handleNotification(cancel(NODES.booleanNode(true)), notificationAs(ALICE));

      assertThat(debugMessages()).singleElement().asString().contains("without a valid requestId");
    }

    @Test
    void a_cancel_without_params_is_ignored() {
      engine.handleNotification(
          new JsonRpcNotification("notifications/cancelled", null), notificationAs(ALICE));

      assertThat(debugMessages()).singleElement().asString().contains("without a valid requestId");
    }
  }

  @Nested
  class In_flight_cleanup {

    private RequestContext alice() {
      return CTX.withPrincipal("alice");
    }

    @Test
    void a_result_leaves_nothing_in_flight() {
      registry.register("ping", (p, ctx, s) -> NODES.objectNode());

      engine.handle(request("ping"), alice(), sink);

      assertThat(engine.inFlightCount()).isZero();
    }

    @Test
    void an_error_response_leaves_nothing_in_flight() {
      registry.register(
          "bad",
          (p, ctx, s) -> {
            throw new JsonRpcException.InvalidParams("bad");
          });

      engine.handle(request("bad"), alice(), sink);

      assertThat(onlyError().code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(engine.inFlightCount()).isZero();
    }

    @Test
    void an_internal_error_leaves_nothing_in_flight() {
      registry.register(
          "boom",
          (p, ctx, s) -> {
            throw new IllegalStateException("boom");
          });

      engine.handle(request("boom"), alice(), sink);

      assertThat(onlyError().code()).isEqualTo(ErrorCodes.INTERNAL_ERROR);
      assertThat(logs.list).extracting(ILoggingEvent::getLevel).contains(Level.WARN);
      assertThat(engine.inFlightCount()).isZero();
    }

    @Test
    void an_error_escaping_the_engine_leaves_nothing_in_flight() {
      registry.register(
          "fatal",
          (p, ctx, s) -> {
            throw new AssertionError("an Error");
          });
      var fatal = request("fatal");
      var ctx = alice();

      assertThatThrownBy(() -> engine.handle(fatal, ctx, sink)).isInstanceOf(AssertionError.class);
      assertThat(engine.inFlightCount()).isZero();
    }

    @Test
    void a_rejected_request_leaves_nothing_in_flight() {
      engine.handle(request("no/such"), alice(), sink);

      assertThat(onlyError().code()).isEqualTo(ErrorCodes.METHOD_NOT_FOUND);
      assertThat(engine.inFlightCount()).isZero();
    }

    @Test
    void a_handler_that_responds_itself_leaves_nothing_in_flight() {
      registry.register(
          "self",
          (p, ctx, s) -> {
            s.respond(new JsonRpcResult(NODES.numberNode(7), NODES.objectNode()));
            return NODES.objectNode();
          });

      engine.handle(request("self"), alice(), sink);

      assertThat(sink.responses()).hasSize(1);
      assertThat(engine.inFlightCount()).isZero();
    }
  }
}
