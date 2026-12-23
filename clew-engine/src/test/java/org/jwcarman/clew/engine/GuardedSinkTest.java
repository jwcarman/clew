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

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResult;
import tools.jackson.databind.node.JsonNodeFactory;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class GuardedSinkTest {

  private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

  private final RecordingSink delegate = new RecordingSink();
  private final GuardedSink sink = new GuardedSink(delegate, UnaryOperator.identity());
  private final JsonRpcResult result = new JsonRpcResult(NODES.numberNode(1), NODES.objectNode());
  private final JsonRpcNotification progress =
      new JsonRpcNotification("notifications/progress", null);

  @Nested
  class After_respond {

    @Test
    void a_second_response_says_the_response_was_sent() {
      sink.respond(result);

      assertThatThrownBy(() -> sink.respond(result))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("Response already sent");
    }

    @Test
    void a_notification_after_the_response_says_the_response_was_sent() {
      sink.respond(result);

      assertThatThrownBy(() -> sink.notify(progress))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("Response already sent");
    }

    @Test
    void try_respond_after_respond_sends_nothing() {
      sink.respond(result);

      assertThat(sink.tryRespond(result)).isFalse();
      assertThat(delegate.events()).containsExactly(result);
    }
  }

  @Nested
  class Finish {

    @Test
    void a_response_that_fails_to_finish_leaves_the_request_unanswered() {
      GuardedSink failing =
          new GuardedSink(
              delegate,
              r -> {
                throw new IllegalStateException("cannot stamp");
              });

      assertThatThrownBy(() -> failing.tryRespond(result)).hasMessage("cannot stamp");

      assertThat(failing.responded()).isFalse();
      assertThat(delegate.events()).isEmpty();
    }

    @Test
    void a_response_the_transport_refuses_leaves_the_request_unanswered() {
      GuardedSink refusing = new GuardedSink(new RefusingSink(), UnaryOperator.identity());

      assertThatThrownBy(() -> refusing.tryRespond(result)).hasMessage("cannot serialize");

      assertThat(refusing.responded()).isFalse();
    }

    @Test
    void the_last_answer_counts_as_sent_even_when_the_transport_refuses_it() {
      GuardedSink refusing = new GuardedSink(new RefusingSink(), UnaryOperator.identity());

      assertThatThrownBy(() -> refusing.respondLast(result)).hasMessage("cannot serialize");

      assertThat(refusing.responded()).isTrue();
      assertThat(refusing.tryRespond(result)).isFalse();
    }

    @Test
    void the_last_answer_after_a_response_sends_nothing() {
      sink.respond(result);

      sink.respondLast(result);

      assertThat(delegate.responses()).hasSize(1);
    }

    @Test
    void the_last_answer_is_sent_once() {
      sink.respondLast(result);
      sink.respondLast(result);

      assertThat(delegate.responses()).hasSize(1);
    }
  }

  /** A transport that cannot write any response, and so writes nothing. */
  private static final class RefusingSink implements ResponseSink {
    @Override
    public void notify(JsonRpcNotification n) {
      // Notifications are not under test.
    }

    @Override
    public void respond(JsonRpcResponse r) {
      throw new IllegalStateException("cannot serialize");
    }

    @Override
    public boolean cancelRequested() {
      return false;
    }
  }

  @Nested
  class Keep_open {

    @Test
    void keep_open_reaches_the_transport() {
      sink.keepOpen();

      assertThat(delegate.keptOpen()).isTrue();
    }

    @Test
    void keep_open_after_the_response_is_refused() {
      sink.respond(result);

      assertThatThrownBy(sink::keepOpen)
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("Response already sent");
      assertThat(delegate.keptOpen()).isFalse();
    }

    @Test
    void keep_open_from_another_thread_is_refused() throws Exception {
      try (ExecutorService other = Executors.newVirtualThreadPerTaskExecutor()) {
        Future<?> call = other.submit(sink::keepOpen);

        assertThatThrownBy(call::get)
            .hasCauseInstanceOf(IllegalStateException.class)
            .hasRootCauseMessage("ResponseSink may only be used from the request thread");
      }
      assertThat(delegate.keptOpen()).isFalse();
    }
  }

  @Nested
  class Cancel_requested {

    @Test
    void forwards_the_transports_cancel() {
      assertThat(sink.cancelRequested()).isFalse();

      delegate.cancelByTransport();

      assertThat(sink.cancelRequested()).isTrue();
    }
  }

  @Nested
  class Timed_out {

    @Test
    void timed_out_is_forwarded() {
      assertThat(sink.timedOut()).isFalse();

      delegate.timeOutByTransport();

      assertThat(sink.timedOut()).isTrue();
    }
  }

  @Nested
  class Thread_binding {

    @Test
    void try_respond_from_another_thread_is_rejected() throws Exception {
      var seen = new IllegalStateException[1];
      Thread other =
          Thread.ofVirtual()
              .start(() -> {
                try {
                  sink.tryRespond(result);
                } catch (IllegalStateException e) {
                  seen[0] = e;
                }
              });
      other.join();

      assertThat(seen[0]).hasMessageContaining("request thread");
      assertThat(delegate.events()).isEmpty();
    }

    @Test
    void the_last_answer_from_another_thread_is_rejected() throws Exception {
      var seen = new IllegalStateException[1];
      Thread other =
          Thread.ofVirtual()
              .start(() -> {
                try {
                  sink.respondLast(result);
                } catch (IllegalStateException e) {
                  seen[0] = e;
                }
              });
      other.join();

      assertThat(seen[0]).hasMessageContaining("request thread");
      assertThat(delegate.events()).isEmpty();
    }

    @Test
    void cancel_requested_may_be_asked_from_another_thread() throws Exception {
      delegate.cancelByTransport();
      var seen = new boolean[1];
      Thread other = Thread.ofVirtual().start(() -> seen[0] = sink.cancelRequested());
      other.join();

      assertThat(seen[0]).isTrue();
    }
  }
}
