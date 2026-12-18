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
package org.jwcarman.clew.http;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcError;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResult;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.context.request.async.DeferredResult;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import tools.jackson.databind.JsonNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class HttpResponseSinkTest {

  private final JsonNode id = TestEngines.JSON.getNodeFactory().numberNode(1);
  private final DeferredResult<ResponseEntity<ResponseBodyEmitter>> result = new DeferredResult<>();
  private final RequestLifecycle lifecycle = new RequestLifecycle();
  private final Logger sinkLogger = (Logger) LoggerFactory.getLogger(HttpResponseSink.class);
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
  private Level originalLevel;
  private boolean originalAdditive;

  @BeforeEach
  void capture_sink_logs() {
    originalLevel = sinkLogger.getLevel();
    originalAdditive = sinkLogger.isAdditive();
    sinkLogger.setLevel(Level.DEBUG);
    sinkLogger.setAdditive(false);
    logs.start();
    sinkLogger.addAppender(logs);
  }

  @AfterEach
  void restore_sink_logging() {
    sinkLogger.detachAppender(logs);
    sinkLogger.setLevel(originalLevel);
    sinkLogger.setAdditive(originalAdditive);
    logs.stop();
  }

  private HttpResponseSink sink(long deadlineNanos) {
    return new HttpResponseSink(
        result, new JsonRpcCodec(TestEngines.JSON), lifecycle, deadlineNanos);
  }

  private HttpResponseSink sink() {
    return sink(HttpResponseSink.NO_DEADLINE);
  }

  private JsonRpcNotification progress() {
    return new JsonRpcNotification("notifications/progress", TestEngines.JSON.readTree("{}"));
  }

  private JsonRpcError error(int code) {
    return new JsonRpcError(id, code, "x", null);
  }

  private ResponseEntity<?> entity() {
    return (ResponseEntity<?>) result.getResult();
  }

  private ResponseBodyEmitter emitter() {
    return (ResponseBodyEmitter) entity().getBody();
  }

  @Nested
  class Hand_over {

    @Test
    void responding_first_hands_over_a_json_response_with_the_mapped_status() {
      sink().respond(error(ErrorCodes.METHOD_NOT_FOUND));

      assertThat(entity().getStatusCode().value()).isEqualTo(404);
      assertThat(entity().getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
      assertThat(entity().getHeaders().get("X-Accel-Buffering")).isNull();
      assertThat(emitter()).isNotNull();
    }

    @Test
    void notifying_first_hands_over_an_event_stream_that_keeps_status_200() {
      HttpResponseSink sink = sink();

      sink.notify(progress());
      sink.respond(error(ErrorCodes.METHOD_NOT_FOUND));

      assertThat(entity().getStatusCode().value()).isEqualTo(200);
      assertThat(entity().getHeaders().getContentType())
          .hasToString("text/event-stream;charset=UTF-8");
      assertThat(entity().getHeaders().getFirst("Cache-Control")).isEqualTo("no-cache");
      assertThat(entity().getHeaders().getFirst("X-Accel-Buffering")).isEqualTo("no");
    }

    @Test
    void a_result_responds_with_200() {
      sink().respond(new JsonRpcResult(id, TestEngines.JSON.readTree("{}")));

      assertThat(entity().getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void nothing_is_handed_over_before_the_first_call() {
      sink().complete();

      assertThat(result.hasResult()).isFalse();
    }
  }

  @Nested
  class Emitter_timeout {

    @Test
    void no_deadline_means_no_timeout() {
      sink().respond(error(ErrorCodes.METHOD_NOT_FOUND));

      assertThat(emitter().getTimeout()).isZero();
    }

    @Test
    void a_deadline_gives_the_time_left_to_it() {
      long left = TimeUnit.SECONDS.toNanos(60);

      sink(System.nanoTime() + left).notify(progress());

      assertThat(emitter().getTimeout()).isBetween(59_000L, 60_000L);
    }

    @Test
    void a_passed_deadline_is_clamped_to_one_millisecond() {
      sink(System.nanoTime() - TimeUnit.SECONDS.toNanos(1))
          .respond(error(ErrorCodes.INTERNAL_ERROR));

      assertThat(emitter().getTimeout()).isEqualTo(1L);
    }
  }

  @Nested
  class Lifecycle {

    @Test
    void writes_after_close_are_dropped_with_a_debug_log() {
      HttpResponseSink sink = sink();
      lifecycle.close();

      sink.notify(progress());
      sink.respond(error(ErrorCodes.METHOD_NOT_FOUND));

      assertThat(result.hasResult()).isFalse();
      assertThat(logs.list)
          .hasSize(2)
          .allSatisfy(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.DEBUG);
            assertThat(event.getFormattedMessage()).contains("dropped");
          });
    }
  }
}
