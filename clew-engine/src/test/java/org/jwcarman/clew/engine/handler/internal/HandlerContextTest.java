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
package org.jwcarman.clew.engine.handler.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.networknt.schema.InputFormat;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.Progress;
import org.jwcarman.clew.engine.RecordingSink;
import org.jwcarman.clew.engine.internal.GuardedSink;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.model.SpecSchema;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class HandlerContextTest {

  private static final JsonNodeFactory NODES = JsonNodeFactory.instance;
  private static final String LABEL = "Tool 'import'";

  private final JsonMapper wire = JsonMapper.builder().build();
  private final RecordingSink sink = new RecordingSink();
  private final Logger contextLogger = (Logger) LoggerFactory.getLogger(HandlerContext.class);
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
  private boolean originalAdditive;

  @BeforeEach
  void capture_logs() {
    originalAdditive = contextLogger.isAdditive();
    contextLogger.setAdditive(false);
    logs.start();
    contextLogger.addAppender(logs);
  }

  @AfterEach
  void restore_logging() {
    contextLogger.detachAppender(logs);
    contextLogger.setAdditive(originalAdditive);
    logs.stop();
  }

  private HandlerContext context(JsonNode token) {
    return new HandlerContext(token, sink, LABEL, wire);
  }

  private List<JsonNode> sentParams() {
    List<JsonRpcNotification> sent =
        sink.events().stream().map(JsonRpcNotification.class::cast).toList();
    assertThat(sent).allSatisfy(n -> assertThat(n.method()).isEqualTo("notifications/progress"));
    return sent.stream().map(JsonRpcNotification::params).toList();
  }

  private List<ILoggingEvent> warnings() {
    return logs.list.stream().filter(e -> e.getLevel() == Level.WARN).toList();
  }

  @Nested
  class Sending {

    @Test
    void no_token_sends_nothing() {
      context(null).progress(Progress.of(1).withTotal(2).withMessage("half"));

      assertThat(sink.events()).isEmpty();
    }

    @Test
    void token_sends_a_progress_notification_with_total_and_message() {
      context(NODES.stringNode("t1"))
          .progress(Progress.of(50).withTotal(100).withMessage("Halfway"));

      assertThat(sentParams())
          .containsExactly(
              wire.readTree(
                  "{\"progressToken\":\"t1\",\"progress\":50.0,\"total\":100.0,"
                      + "\"message\":\"Halfway\"}"));
    }

    @Test
    void total_and_message_are_omitted_when_absent() {
      context(NODES.stringNode("t1")).progress(Progress.of(1));

      assertThat(sentParams())
          .containsExactly(wire.readTree("{\"progressToken\":\"t1\",\"progress\":1.0}"));
    }

    @Test
    void notification_params_validate_against_ProgressNotificationParams() {
      context(NODES.stringNode("t1"))
          .progress(Progress.of(50).withTotal(100).withMessage("Halfway"));
      context(NODES.numberNode(7)).progress(Progress.of(0));

      assertThat(sentParams())
          .hasSize(2)
          .allSatisfy(params ->
              assertThat(
                      SpecSchema.definition("ProgressNotificationParams")
                          .validate(params.toString(), InputFormat.JSON))
                  .isEmpty());
    }

    @Test
    void integer_token_is_echoed_as_an_integer() {
      context(NODES.numberNode(7L)).progress(Progress.of(1));

      JsonNode token = sentParams().getFirst().get("progressToken");
      assertThat(token.isIntegralNumber()).isTrue();
      assertThat(token.asLong()).isEqualTo(7L);
    }

    @Test
    void a_null_progress_is_rejected() {
      HandlerContext context = context(NODES.stringNode("t1"));

      assertThatThrownBy(() -> context.progress(null)).isInstanceOf(NullPointerException.class);
    }
  }

  @Nested
  class Ordering {

    @Test
    void increasing_values_are_all_sent() {
      HandlerContext context = context(NODES.stringNode("t1"));

      context.progress(Progress.of(-1));
      context.progress(Progress.of(0));
      context.progress(Progress.of(0.5));

      assertThat(sentParams())
          .extracting(p -> p.get("progress").asDouble())
          .containsExactly(-1.0, 0.0, 0.5);
      assertThat(warnings()).isEmpty();
    }

    @Test
    void non_increasing_value_is_dropped_with_one_warning() {
      HandlerContext context = context(NODES.stringNode("t1"));

      context.progress(Progress.of(1));
      context.progress(Progress.of(1));
      context.progress(Progress.of(0.5));
      context.progress(Progress.of(2));
      context.progress(Progress.of(2));

      assertThat(sentParams())
          .extracting(p -> p.get("progress").asDouble())
          .containsExactly(1.0, 2.0);
      assertThat(warnings())
          .singleElement()
          .extracting(ILoggingEvent::getFormattedMessage)
          .isEqualTo(
              "Tool 'import' reported progress 1.0 after 1.0; progress must increase, so the"
                  + " report was dropped (later drops in this request are not logged)");
    }
  }

  @Nested
  class After_a_cancel {

    @Test
    void progress_on_an_interrupted_handler_thread_is_dropped_at_debug() {
      Level original = contextLogger.getLevel();
      contextLogger.setLevel(Level.DEBUG);
      HandlerContext context = context(NODES.stringNode("t1"));
      Thread.currentThread().interrupt();
      try {
        context.progress(Progress.of(1));
      } finally {
        Thread.interrupted();
        contextLogger.setLevel(original);
      }

      assertThat(sink.events()).isEmpty();
      assertThat(logs.list)
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.DEBUG);
            assertThat(event.getFormattedMessage())
                .isEqualTo(
                    "Tool 'import' reported progress after its request was cancelled; the"
                        + " report was dropped");
          });
    }

    @Test
    void a_cancel_the_sink_reports_is_seen_although_the_interrupt_was_swallowed() {
      sink.cancelByTransport();
      GuardedSink cancelled = new GuardedSink(sink);
      HandlerContext context = new HandlerContext(NODES.stringNode("t1"), cancelled, LABEL, wire);

      context.progress(Progress.of(1));

      assertThat(Thread.currentThread().isInterrupted()).isFalse();
      assertThat(context.isCancelled()).isTrue();
      assertThat(sink.events()).isEmpty();
    }

    @Test
    void a_sink_that_reports_no_cancel_leaves_the_context_running() {
      GuardedSink running = new GuardedSink(sink);
      HandlerContext context = new HandlerContext(NODES.stringNode("t1"), running, LABEL, wire);

      context.progress(Progress.of(1));

      assertThat(context.isCancelled()).isFalse();
      assertThat(sink.events()).hasSize(1);
    }
  }

  @Nested
  class Threading {

    private RuntimeException failureOnAnotherThread(HandlerContext context) throws Exception {
      AtomicReference<RuntimeException> failure = new AtomicReference<>();
      Thread.ofVirtual()
          .start(() -> {
            try {
              context.progress(Progress.of(1));
            } catch (RuntimeException e) {
              failure.set(e);
            }
          })
          .join();
      return failure.get();
    }

    @Test
    void progress_from_another_thread_throws() throws Exception {
      RuntimeException failure = failureOnAnotherThread(context(NODES.stringNode("t1")));

      assertThat(failure)
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("ClewContext.progress must be called on the handler's own thread");
      assertThat(sink.events()).isEmpty();
    }

    @Test
    void progress_from_another_thread_throws_even_without_a_token() throws Exception {
      RuntimeException failure = failureOnAnotherThread(context(null));

      assertThat(failure).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void is_cancelled_reflects_the_handler_thread_interrupt() {
      HandlerContext context = context(null);
      assertThat(context.isCancelled()).isFalse();

      Thread.currentThread().interrupt();
      try {
        assertThat(context.isCancelled()).isTrue();
      } finally {
        assertThat(Thread.interrupted()).isTrue();
      }
      assertThat(context.isCancelled()).isFalse();
    }

    @Test
    void is_cancelled_reads_the_handler_thread_not_the_caller() throws Exception {
      AtomicReference<HandlerContext> created = new AtomicReference<>();
      CountDownLatch interrupted = new CountDownLatch(1);
      AtomicBoolean release = new AtomicBoolean();
      Thread handler =
          Thread.ofVirtual()
              .start(() -> {
                created.set(context(null));
                Thread.currentThread().interrupt();
                interrupted.countDown();
                while (!release.get()) {
                  Thread.onSpinWait();
                }
              });
      interrupted.await();

      boolean cancelled = created.get().isCancelled();
      release.set(true);
      handler.join();

      assertThat(cancelled).isTrue();
      assertThat(Thread.currentThread().isInterrupted()).isFalse();
    }
  }
}
