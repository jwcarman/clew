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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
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
import org.springframework.mock.web.MockAsyncContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.stereotype.Controller;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.context.request.async.DeferredResult;
import org.springframework.web.context.request.async.WebAsyncUtils;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import tools.jackson.databind.JsonNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class HttpResponseSinkTest {

  private final JsonNode id = TestEngines.JSON.getNodeFactory().numberNode(1);
  private final CountingResult result = new CountingResult();
  private final RequestLifecycle lifecycle = new RequestLifecycle();
  private final Logger sinkLogger = (Logger) LoggerFactory.getLogger(HttpResponseSink.class);
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
  private Level originalLevel;
  private boolean originalAdditive;

  /** A real {@link DeferredResult} that counts how often the sink hands it a result. */
  private static final class CountingResult
      extends DeferredResult<ResponseEntity<ResponseBodyEmitter>> {

    private int handOvers;
    private ResponseEntity<ResponseBodyEmitter> last;

    @Override
    public boolean setResult(ResponseEntity<ResponseBodyEmitter> result) {
      handOvers++;
      last = result;
      return super.setResult(result);
    }
  }

  /** Serves a handed-over entity, so Spring applies it exactly as on the async dispatch. */
  @Controller
  static class Replay {

    private final ResponseEntity<ResponseBodyEmitter> entity;

    Replay(ResponseEntity<ResponseBodyEmitter> entity) {
      this.entity = entity;
    }

    @GetMapping("/replay")
    ResponseEntity<ResponseBodyEmitter> replay() {
      return entity;
    }
  }

  /**
   * Lets Spring's own return value handler apply the handed-over entity to a mock exchange, as the
   * container's async dispatch would, so the emitter writes and fires its callbacks for real.
   */
  private static final class Exchange {

    private final MockHttpServletRequest request;
    private final MockHttpServletResponse response;

    Exchange(ResponseEntity<ResponseBodyEmitter> entity) throws Exception {
      MvcResult result =
          MockMvcBuilders.standaloneSetup(new Replay(entity))
              .build()
              .perform(get("/replay"))
              .andReturn();
      request = result.getRequest();
      response = result.getResponse();
    }

    String body() throws IOException {
      return response.getContentAsString(StandardCharsets.UTF_8);
    }

    /**
     * Returns what the exchange was completed with: the failure, for an emitter failed with one.
     */
    Object concurrentResult() {
      return WebAsyncUtils.getAsyncManager(request).getConcurrentResult();
    }

    /** Returns whether the emitter completed, which dispatches the exchange a last time. */
    boolean completed() {
      return WebAsyncUtils.getAsyncManager(request).hasConcurrentResult();
    }

    private List<AsyncListener> listeners() {
      return ((MockAsyncContext) request.getAsyncContext()).getListeners();
    }

    void containerCompletes() throws IOException {
      for (AsyncListener listener : listeners()) {
        listener.onComplete(new AsyncEvent(request.getAsyncContext()));
      }
    }

    void containerTimesOut() throws IOException {
      for (AsyncListener listener : listeners()) {
        listener.onTimeout(new AsyncEvent(request.getAsyncContext()));
      }
    }

    void containerFails() throws IOException {
      AsyncEvent event = new AsyncEvent(request.getAsyncContext(), new IOException("gone"));
      for (AsyncListener listener : listeners()) {
        listener.onError(event);
      }
    }
  }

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

  private HttpResponseSink sink(Duration timeout, long startNanos) {
    return new HttpResponseSink(
        result, new JsonRpcCodec(TestEngines.JSON), lifecycle, timeout, startNanos);
  }

  private HttpResponseSink sink() {
    return sink(Duration.ZERO, System.nanoTime());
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

    @Test
    void only_the_first_call_hands_over() {
      HttpResponseSink sink = sink();

      sink.notify(progress());
      sink.notify(progress());
      sink.respond(error(ErrorCodes.METHOD_NOT_FOUND));

      assertThat(result.handOvers).isEqualTo(1);
    }

    @Test
    void a_result_that_already_ended_closes_the_request() {
      result.setErrorResult(new IllegalStateException("the container shut down"));

      sink().respond(error(ErrorCodes.METHOD_NOT_FOUND));

      assertThat(lifecycle.isClosed()).isTrue();
    }
  }

  @Nested
  class Body {

    @Test
    void a_response_after_a_notification_is_the_last_event() throws Exception {
      HttpResponseSink sink = sink();
      sink.notify(progress());
      sink.respond(new JsonRpcResult(id, TestEngines.JSON.readTree("{\"ok\":true}")));

      Exchange exchange = new Exchange(result.last);

      List<String> events = List.of(exchange.body().split("\n\n"));
      assertThat(events).hasSize(2).allMatch(e -> e.startsWith("event: message\ndata: {"));
      assertThat(events.get(0)).contains("notifications/progress");
      assertThat(events.get(1)).contains("\"result\":{\"ok\":true}").contains("\"id\":1");
    }

    @Test
    void complete_after_a_response_completes_the_exchange() throws Exception {
      HttpResponseSink sink = sink();
      sink.respond(new JsonRpcResult(id, TestEngines.JSON.readTree("{}")));

      sink.complete();
      Exchange exchange = new Exchange(result.last);

      assertThat(result.handOvers).isEqualTo(1);
      assertThat(exchange.completed()).isTrue();
    }
  }

  @Nested
  class Emitter_timeout {

    @Test
    void no_timeout_means_none_for_the_emitter() {
      sink().respond(error(ErrorCodes.METHOD_NOT_FOUND));

      assertThat(emitter().getTimeout()).isZero();
    }

    @Test
    void a_timeout_too_long_to_count_in_milliseconds_is_as_good_as_none() {
      sink(Duration.ofSeconds(Long.MAX_VALUE), System.nanoTime()).notify(progress());

      assertThat(emitter().getTimeout()).isEqualTo(Long.MAX_VALUE);
    }

    @Test
    void a_timeout_gives_the_time_left_to_the_deadline() {
      sink(Duration.ofSeconds(60), System.nanoTime()).notify(progress());

      assertThat(emitter().getTimeout()).isBetween(59_000L, 60_000L);
    }

    @Test
    void a_passed_deadline_is_clamped_to_one_millisecond() {
      long started = System.nanoTime() - TimeUnit.SECONDS.toNanos(61);

      sink(Duration.ofSeconds(60), started).respond(error(ErrorCodes.INTERNAL_ERROR));

      assertThat(emitter().getTimeout()).isEqualTo(1L);
    }

    @Test
    void an_emitter_made_after_keep_open_has_no_timeout() {
      HttpResponseSink sink = sink(Duration.ofSeconds(60), System.nanoTime());

      sink.keepOpen();
      sink.notify(progress());

      assertThat(emitter().getTimeout()).isZero();
    }

    @Test
    void a_request_started_at_nano_time_zero_still_has_a_deadline() {
      long started = 0L;

      sink(Duration.ofDays(365L * 200), started).respond(error(ErrorCodes.INTERNAL_ERROR));

      assertThat(emitter().getTimeout()).isPositive();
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

    @Test
    void complete_ends_the_emitter_even_after_the_request_closed() throws Exception {
      HttpResponseSink sink = sink();
      sink.notify(progress());
      Exchange exchange = new Exchange(result.last);
      lifecycle.close();

      sink.complete();

      assertThat(exchange.completed()).isTrue();
    }

    @Test
    void the_emitters_completion_closes_the_request() throws Exception {
      sink().notify(progress());
      Exchange exchange = new Exchange(result.last);

      exchange.containerCompletes();

      assertThat(lifecycle.isClosed()).isTrue();
    }

    @Test
    void the_emitters_timeout_closes_the_request() throws Exception {
      sink().notify(progress());
      Exchange exchange = new Exchange(result.last);

      exchange.containerTimesOut();

      assertThat(lifecycle.isClosed()).isTrue();
    }

    @Test
    void the_emitters_error_closes_the_request() throws Exception {
      sink().notify(progress());
      Exchange exchange = new Exchange(result.last);

      exchange.containerFails();

      assertThat(lifecycle.isClosed()).isTrue();
    }

    @Test
    void an_open_request_is_not_cancelled() {
      assertThat(sink().cancelRequested()).isFalse();
    }

    @Test
    void a_closed_request_is_cancelled() {
      HttpResponseSink sink = sink();

      lifecycle.close();

      assertThat(sink.cancelRequested()).isTrue();
    }

    @Test
    void the_emitter_stays_open_while_the_exchange_runs() throws Exception {
      sink().notify(progress());

      new Exchange(result.last);

      assertThat(lifecycle.isClosed()).isFalse();
    }
  }

  @Nested
  class Failures {

    private final RuntimeException failure = new IllegalStateException("boom");

    private JsonRpcError answer() {
      return error(ErrorCodes.INTERNAL_ERROR);
    }

    @Test
    void a_closed_request_drops_the_failure_and_answers_nothing() {
      lifecycle.close();

      assertThat(sink().fail(failure, answer())).isFalse();

      assertThat(result.hasResult()).isFalse();
      assertThat(logs.list)
          .anyMatch(event -> event.getFormattedMessage().contains("failure is dropped"));
    }

    @Test
    void before_anything_is_handed_over_the_failure_is_the_error_result() {
      assertThat(sink().fail(failure, answer())).isFalse();

      assertThat(result.getResult()).isSameAs(failure);
    }

    @Test
    void on_a_stream_without_a_response_the_answer_is_its_last_event() throws Exception {
      HttpResponseSink sink = sink();
      sink.notify(progress());

      assertThat(sink.fail(failure, answer())).isTrue();

      Exchange exchange = new Exchange(result.last);
      assertThat(exchange.body()).contains("\"error\"").contains("\"id\":1");
      assertThat(exchange.completed()).isTrue();
    }

    @Test
    void on_a_stream_that_has_its_response_the_emitter_completes_with_the_failure()
        throws Exception {
      HttpResponseSink sink = sink();
      sink.notify(progress());
      sink.respond(new JsonRpcResult(id, TestEngines.JSON.readTree("{}")));

      assertThat(sink.fail(failure, answer())).isFalse();

      Exchange exchange = new Exchange(result.last);
      assertThat(exchange.concurrentResult()).isSameAs(failure);
    }

    @Test
    void after_the_exchange_ended_with_an_error_the_failure_is_dropped_with_a_debug_log() {
      HttpResponseSink sink = sink();
      result.setErrorResult(new IllegalStateException("the container shut down"));

      assertThat(sink.fail(failure, answer())).isFalse();

      assertThat(logs.list)
          .anyMatch(event -> event.getFormattedMessage().contains("Request already ended"));
    }
  }

  @Nested
  class Writes_that_fail {

    @Test
    void a_write_to_a_completed_emitter_closes_the_request() {
      HttpResponseSink sink = sink();
      sink.notify(progress());
      sink.complete();

      sink.notify(progress());

      assertThat(lifecycle.isClosed()).isTrue();
      assertThat(logs.list).anyMatch(event -> event.getFormattedMessage().contains("Write failed"));
    }
  }
}
