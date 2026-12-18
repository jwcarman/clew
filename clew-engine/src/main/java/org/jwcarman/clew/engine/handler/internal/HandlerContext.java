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

import java.util.Objects;
import org.jwcarman.clew.api.ClewContext;
import org.jwcarman.clew.api.Progress;
import org.jwcarman.clew.engine.ResponseSink;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.model.ProgressNotificationParams;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The {@link ClewContext} of one request, bound to the thread that creates it: the handler's own.
 *
 * <p>{@link #progress} sends {@code notifications/progress} through the request's sink when the
 * request carried a {@code progressToken}, and does nothing otherwise. A value not greater than the
 * last one sent is dropped, with one WARN per request, since the spec says progress increases. A
 * report after a cancel is dropped at DEBUG. {@link #isCancelled} is true once the client's cancel
 * reached the request (the sink's {@link ResponseSink#cancelRequested()}, which a swallowed
 * interrupt does not clear) or the handler's thread is interrupted. Only the creating thread may
 * report progress (the sink is not thread-safe), so its state needs no lock.
 */
public final class HandlerContext implements ClewContext {

  private static final Logger LOG = LoggerFactory.getLogger(HandlerContext.class);
  private static final String PROGRESS = "notifications/progress";

  private final JsonNode progressToken;
  private final ResponseSink sink;
  private final String handlerLabel;
  private final ObjectMapper wire;
  private final Thread owner = Thread.currentThread();
  private double last = Double.NaN;
  private boolean warned;

  /**
   * Creates the context on the handler's thread.
   *
   * @param progressToken the request's {@code _meta.progressToken}, or null if it has none
   * @param sink the request's sink
   * @param handlerLabel names the handler in the log, such as {@code "Tool 'import'"}
   * @param wire clew's own mapper, which writes the notification params
   */
  public HandlerContext(
      JsonNode progressToken, ResponseSink sink, String handlerLabel, ObjectMapper wire) {
    this.progressToken = progressToken;
    this.sink = Objects.requireNonNull(sink, "sink");
    this.handlerLabel = Objects.requireNonNull(handlerLabel, "handlerLabel");
    this.wire = Objects.requireNonNull(wire, "wire");
  }

  @Override
  public void progress(Progress progress) {
    Objects.requireNonNull(progress, "progress");
    if (Thread.currentThread() != owner) {
      throw new IllegalStateException(
          "ClewContext.progress must be called on the handler's own thread");
    }
    if (progressToken == null) {
      return;
    }
    if (isCancelled()) {
      // The client no longer wants this request's output; nothing is streamed to it.
      LOG.debug(
          "{} reported progress after its request was cancelled; the report was dropped",
          handlerLabel);
      return;
    }
    if (progress.progress() <= last) {
      if (!warned) {
        warned = true;
        LOG.warn(
            "{} reported progress {} after {}; progress must increase, so the report was dropped"
                + " (later drops in this request are not logged)",
            handlerLabel,
            progress.progress(),
            last);
      }
      return;
    }
    // The token is echoed as the client sent it: a JSON string or integer, never re-typed.
    ProgressNotificationParams params =
        new ProgressNotificationParams(
            null, progressToken, progress.progress(), progress.total(), progress.message());
    sink.notify(new JsonRpcNotification(PROGRESS, wire.valueToTree(params)));
    last = progress.progress();
  }

  @Override
  public boolean isCancelled() {
    return sink.cancelRequested() || owner.isInterrupted();
  }
}
