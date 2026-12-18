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
package org.jwcarman.clew.engine.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.RecordingSink;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResult;
import tools.jackson.databind.node.JsonNodeFactory;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class GuardedSinkTest {

  private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

  private final RecordingSink delegate = new RecordingSink();
  private final GuardedSink sink = new GuardedSink(delegate);
  private final JsonRpcResult result = new JsonRpcResult(NODES.numberNode(1), NODES.objectNode());
  private final JsonRpcNotification progress =
      new JsonRpcNotification("notifications/progress", null);

  @Nested
  class Reserved_for_the_engine {

    @Test
    void a_handler_cannot_report_a_cancellation() {
      assertThatThrownBy(sink::cancelled)
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("only the engine reports a cancellation");
      assertThat(delegate.cancellations()).isZero();
    }

    @Test
    void a_rejected_cancelled_leaves_the_request_open() {
      assertThatThrownBy(sink::cancelled).isInstanceOf(IllegalStateException.class);

      sink.respond(result);

      assertThat(delegate.events()).containsExactly(result);
    }
  }

  @Nested
  class After_try_cancelled {

    @Test
    void try_cancelled_reports_the_cancellation_once() {
      assertThat(sink.tryCancelled()).isTrue();
      assertThat(sink.tryCancelled()).isFalse();

      assertThat(delegate.events()).containsExactly(RecordingSink.CANCELLED);
    }

    @Test
    void respond_after_a_cancellation_says_the_request_was_cancelled() {
      sink.tryCancelled();

      assertThatThrownBy(() -> sink.respond(result))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("Request already cancelled");
    }

    @Test
    void notify_after_a_cancellation_says_the_request_was_cancelled() {
      sink.tryCancelled();

      assertThatThrownBy(() -> sink.notify(progress))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("Request already cancelled");
    }

    @Test
    void try_respond_after_a_cancellation_sends_nothing() {
      sink.tryCancelled();

      assertThat(sink.tryRespond(result)).isFalse();
      assertThat(delegate.responses()).isEmpty();
    }
  }

  @Nested
  class After_respond {

    @Test
    void try_cancelled_after_respond_sends_nothing() {
      sink.respond(result);

      assertThat(sink.tryCancelled()).isFalse();
      assertThat(delegate.events()).containsExactly(result);
    }

    @Test
    void a_second_response_says_the_response_was_sent() {
      sink.respond(result);

      assertThatThrownBy(() -> sink.respond(result))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("Response already sent");
    }
  }

  @Nested
  class Thread_binding {

    @Test
    void try_cancelled_from_another_thread_is_rejected() throws Exception {
      var seen = new IllegalStateException[1];
      Thread other =
          Thread.ofVirtual()
              .start(() -> {
                try {
                  sink.tryCancelled();
                } catch (IllegalStateException e) {
                  seen[0] = e;
                }
              });
      other.join();

      assertThat(seen[0]).hasMessageContaining("request thread");
      assertThat(delegate.cancellations()).isZero();
    }
  }
}
