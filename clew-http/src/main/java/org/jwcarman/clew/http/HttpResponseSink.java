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
import java.util.concurrent.TimeUnit;
import org.jwcarman.clew.engine.ResponseSink;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcError;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.context.request.async.DeferredResult;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import tools.jackson.databind.JsonNode;

/**
 * Writes one POST's response, choosing its shape from whichever call comes first.
 *
 * <p>If {@link #respond} comes first the body is a single {@code application/json} message whose
 * HTTP status follows {@link ErrorStatus}. If {@link #notify} comes first the response commits as
 * {@code text/event-stream}: each notification is an SSE {@code message} event, then the response
 * is the last event and the status stays 200. If the client cancelled the request ({@link
 * #cancelled}) there is no response: an empty 204 before any output, or the end of the stream.
 *
 * <p>Only the handler's thread calls this class (the engine enforces it), and it never touches the
 * servlet response. The first call hands a {@link ResponseEntity} carrying the status, the headers
 * and a new {@link ResponseBodyEmitter} to the {@link DeferredResult}; Spring applies the status
 * and headers on a container thread, and the handler's thread only sends body text through the
 * emitter, which is Spring's supported cross-thread path. The emitter's completion, timeout and
 * error callbacks close the request. Once the request is closed every write is dropped.
 */
final class HttpResponseSink implements ResponseSink {

  private static final Logger LOG = LoggerFactory.getLogger(HttpResponseSink.class);
  private static final MediaType EVENT_STREAM =
      new MediaType(MediaType.TEXT_EVENT_STREAM, StandardCharsets.UTF_8);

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
  private boolean cancelled;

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
    responded = true;
    String json = codec.write(r).toString();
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
   * Ends a request the client cancelled, with no JSON-RPC response: before any output it hands over
   * an empty 204; once streaming, the stream simply ends. Either way {@link #complete()} finishes
   * the exchange on the container's side; this writes no body.
   */
  @Override
  public void cancelled() {
    cancelled = true;
    if (dropped("cancellation")) {
      return;
    }
    if (mode == Mode.UNDECIDED) {
      mode = Mode.JSON;
      // noContent() builds no body, so the status is set directly to carry the emitter.
      handOver(ResponseEntity.status(HttpStatus.NO_CONTENT).body(open()));
    }
  }

  /** Returns whether the client cancelled the request. */
  boolean wasCancelled() {
    return cancelled;
  }

  /** Returns whether a response was written to the client. */
  boolean responded() {
    return responded;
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
   * Ends a request that failed unexpectedly: sends an internal error unless a response already went
   * out, then completes.
   */
  void abort(JsonNode id) {
    if (!responded) {
      respond(
          new JsonRpcError(id, ErrorCodes.INTERNAL_ERROR, ErrorCodes.INTERNAL_ERROR_MESSAGE, null));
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
   * reads 0 as no timeout, or with no timeout when the request has none.
   */
  private ResponseBodyEmitter open() {
    long timeoutMillis =
        timeout.isZero()
            ? 0L
            : Math.max(
                1L,
                TimeUnit.NANOSECONDS.toMillis(
                    timeout.toNanos() - (System.nanoTime() - startNanos)));
    emitter = new ResponseBodyEmitter(timeoutMillis);
    emitter.onCompletion(lifecycle::close);
    emitter.onTimeout(lifecycle::close);
    emitter.onError(_ -> lifecycle.close());
    return emitter;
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
