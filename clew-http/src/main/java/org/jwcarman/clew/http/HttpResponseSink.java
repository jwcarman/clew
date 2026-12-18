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

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.jwcarman.clew.engine.ResponseSink;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcError;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import tools.jackson.databind.JsonNode;

/**
 * Writes one POST's response, choosing its shape from whichever call comes first.
 *
 * <p>If {@link #respond} comes first the body is a single {@code application/json} message whose
 * HTTP status follows {@link ErrorStatus}. If {@link #notify} comes first the response commits as
 * {@code text/event-stream}: each notification is an SSE {@code message} event, then the response
 * is the last event and the status stays 200.
 *
 * <p>Only the handler's thread calls this class (the engine enforces it). It sets the status and
 * content type on the servlet response before the first write; that is safe because the emitter is
 * a bare {@link ResponseBodyEmitter}, so Spring writes neither before the first send. Once the
 * request is closed every write is dropped.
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

  private final ResponseBodyEmitter emitter;
  private final HttpServletResponse response;
  private final JsonRpcCodec codec;
  private final RequestLifecycle lifecycle;
  private Mode mode = Mode.UNDECIDED;
  private boolean responded;

  HttpResponseSink(
      ResponseBodyEmitter emitter,
      HttpServletResponse response,
      JsonRpcCodec codec,
      RequestLifecycle lifecycle) {
    this.emitter = emitter;
    this.response = response;
    this.codec = codec;
    this.lifecycle = lifecycle;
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
      response.setStatus(statusOf(r));
      response.setContentType(MediaType.APPLICATION_JSON_VALUE);
      send(json, MediaType.APPLICATION_JSON);
    } else {
      sendEvent(json);
    }
  }

  /** Returns whether a response was written to the client. */
  boolean responded() {
    return responded;
  }

  /** Completes the response unless the client has already gone. */
  void complete() {
    if (!lifecycle.isClosed()) {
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
      response.setContentType(EVENT_STREAM.toString());
      response.setHeader("Cache-Control", "no-cache");
      response.setHeader("X-Accel-Buffering", "no");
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
