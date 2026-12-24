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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.jwcarman.clew.engine.ResponseSink;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcError;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.context.request.async.DeferredResult;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;

/**
 * Writes one POST's response, choosing its shape from whichever call comes first.
 *
 * <p>If {@link #respond} comes first the body is a single {@code application/json} message whose
 * HTTP status follows {@link ErrorStatus}. If {@link #notify} comes first the response commits as
 * {@code text/event-stream}: each notification is an SSE {@code message} event, then the response
 * is the last event and the status stays 200. Once the request is closed (the client went away, the
 * exchange failed or the request timed out) {@link #cancelRequested()} is true.
 *
 * <p>Apart from {@link #cancelRequested()}, only the handler's thread calls this class (the engine
 * enforces it), and it never touches the servlet response. The first call hands a {@link
 * ResponseEntity} carrying the status, the headers and a new {@link ResponseBodyEmitter} to the
 * {@link DeferredResult}; Spring applies the status and headers on a container thread, and the
 * handler's thread only sends body text through the emitter, which is Spring's supported
 * cross-thread path. The emitter's completion, timeout and error callbacks close the request. Once
 * the request is closed every write is dropped.
 *
 * <p>The request timeout covers the event stream too, unless the handler called {@link #keepOpen()}
 * before its first notification: then the stream has no time limit.
 */
final class HttpResponseSink implements ResponseSink {

  private static final Logger LOG = LoggerFactory.getLogger(HttpResponseSink.class);
  private static final MediaType EVENT_STREAM =
      new MediaType(MediaType.TEXT_EVENT_STREAM, StandardCharsets.UTF_8);
  private static final Duration LONGEST_MILLIS = Duration.ofMillis(Long.MAX_VALUE);

  private enum Mode {
    UNDECIDED,
    JSON,
    SSE
  }

  private final DeferredResult<ResponseEntity<ResponseBodyEmitter>> result;
  private final JsonRpcCodec codec;
  private final RequestLifecycle lifecycle;
  private final Duration timeout;
  private final long startNanos;
  private ResponseBodyEmitter emitter;
  private Mode mode = Mode.UNDECIDED;
  private boolean responded;
  private boolean keptOpen;

  /**
   * Creates a sink that hands its response to {@code result}. The request may run for {@code
   * timeout} (zero means no limit) from {@code startNanos}, a {@link System#nanoTime()} reading.
   */
  HttpResponseSink(
      DeferredResult<ResponseEntity<ResponseBodyEmitter>> result,
      JsonRpcCodec codec,
      RequestLifecycle lifecycle,
      Duration timeout,
      long startNanos) {
    this.result = result;
    this.codec = codec;
    this.lifecycle = lifecycle;
    this.timeout = timeout;
    this.startNanos = startNanos;
  }

  @Override
  public void notify(JsonRpcNotification n) {
    if (dropped("notification " + n.method())) {
      return;
    }
    startStreaming();
    sendEvent(codec.write(n).toString());
  }

  @Override
  public void respond(JsonRpcResponse r) {
    if (dropped("response")) {
      return;
    }
    String json = codec.write(r).toString();
    responded = true;
    if (mode == Mode.UNDECIDED) {
      mode = Mode.JSON;
      handOver(
          ResponseEntity.status(statusOf(r)).contentType(MediaType.APPLICATION_JSON).body(open()));
      send(json, MediaType.APPLICATION_JSON);
    } else {
      sendEvent(json);
    }
  }

  /**
   * Lifts the request timeout from the event stream the first notification starts. Until then the
   * request still times out.
   */
  @Override
  public void keepOpen() {
    keptOpen = true;
  }

  /** Returns whether the request has been closed; callable from any thread. */
  @Override
  public boolean cancelRequested() {
    return lifecycle.isClosed();
  }

  /** Returns whether the request was closed by its time limit; callable from any thread. */
  @Override
  public boolean timedOut() {
    return lifecycle.isTimedOut();
  }

  /**
   * Completes the response once one was handed over. On an exchange that has already ended this is
   * a no-op, but without it a closed exchange would wait for its own timeout.
   */
  void complete() {
    if (emitter != null) {
      emitter.complete();
    }
  }

  /**
   * Answers a failure that left the request's thread. Once the response is an event stream with no
   * response on it yet, {@code answer} is sent as its last event, as MCP has the response end the
   * request's stream, and the stream completes. Otherwise the failure goes to Spring MVC: as the
   * request's error result if nothing was handed over yet, or by completing the emitter with it
   * once a response has been sent. A request that was closed (the client went away, the exchange
   * failed or it timed out) has its answer from Spring already, so its failure is only logged, at
   * DEBUG.
   *
   * @param failure the failure, for Spring MVC
   * @param answer the internal error for the request, with the server info
   * @return whether {@code answer} was sent on the event stream
   */
  boolean fail(RuntimeException failure, JsonRpcResponse answer) {
    if (lifecycle.isClosed()) {
      LOG.debug("Request closed; its failure is dropped", failure);
      return false;
    }
    if (mode == Mode.SSE && !responded) {
      respond(answer);
      complete();
      return true;
    }
    if (emitter != null) {
      emitter.completeWithError(failure);
    } else if (!result.setErrorResult(failure)) {
      LOG.debug("Request already ended; its failure is dropped", failure);
    }
    return false;
  }

  /**
   * Ends the exchange of a request whose thread an {@link Error} is ending: sends {@code answer},
   * unless a response was sent or the request was closed, and completes the response.
   */
  void end(JsonRpcResponse answer) {
    if (!responded) {
      respond(answer);
    }
    complete();
  }

  private static int statusOf(JsonRpcResponse r) {
    return r instanceof JsonRpcError e ? ErrorStatus.httpStatus(e.code()) : 200;
  }

  private void startStreaming() {
    if (mode == Mode.UNDECIDED) {
      mode = Mode.SSE;
      handOver(
          ResponseEntity.ok()
              .contentType(EVENT_STREAM)
              .header("Cache-Control", "no-cache")
              .header("X-Accel-Buffering", "no")
              .body(open()));
    }
  }

  /**
   * Creates the emitter with the time left of the request timeout, at least 1 ms because Spring
   * reads 0 as no timeout, or with no timeout when the request has none or is kept open.
   */
  private ResponseBodyEmitter open() {
    long timeoutMillis =
        keptOpen || timeout.isZero()
            ? 0L
            : Math.max(1L, millisOf(timeout.minusNanos(System.nanoTime() - startNanos)));
    emitter = new ResponseBodyEmitter(timeoutMillis);
    emitter.onCompletion(lifecycle::close);
    emitter.onTimeout(lifecycle::timeOut);
    emitter.onError(_ -> lifecycle.close());
    return emitter;
  }

  /**
   * Returns {@code duration} in milliseconds, or {@link Long#MAX_VALUE} for one too long to count
   * them, which is as good as no limit.
   */
  static long millisOf(Duration duration) {
    return duration.compareTo(LONGEST_MILLIS) >= 0 ? Long.MAX_VALUE : duration.toMillis();
  }

  /**
   * Gives Spring the status, headers and emitter; it applies them on a container thread. If the
   * request has already ended (timed out, failed, or completed without a result, as on container
   * shutdown), Spring ignores the result, so the request is closed to stop the handler.
   */
  private void handOver(ResponseEntity<ResponseBodyEmitter> entity) {
    if (!result.setResult(entity)) {
      LOG.debug("Request already ended; closing it");
      lifecycle.close();
    }
  }

  private void sendEvent(String json) {
    send("event: message\ndata: " + json + "\n\n", EVENT_STREAM);
  }

  private boolean dropped(String what) {
    if (lifecycle.isClosed()) {
      LOG.debug("Client has gone; {} dropped", what);
      return true;
    }
    return false;
  }

  private void send(String text, MediaType type) {
    try {
      emitter.send(text, type);
    } catch (IOException | IllegalStateException e) {
      // The container reports a lost client this way; it is not a server fault.
      LOG.debug("Write failed; treating the client as gone: {}", e.toString());
      lifecycle.close();
    }
  }
}
