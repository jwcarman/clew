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

import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;

/**
 * Where the engine delivers one request's output: any number of notifications, then at most one
 * response. A request the transport cancelled gets none.
 *
 * <p>A sink serves a single request and, apart from {@link #cancelRequested()}, is only ever called
 * from the request thread, so implementations need not be thread-safe. The engine binds the sink it
 * hands to a handler to the thread that runs the request: a call from any other thread throws
 * {@link IllegalStateException} rather than taking a lock on the request path. After {@link
 * #respond} every call throws {@link IllegalStateException}. The engine itself never calls anything
 * after {@code respond}.
 *
 * <p>The request thread is not a container thread, so a transport's sink must not set response
 * status or headers itself; it hands them to the container (the HTTP transport through a Spring
 * {@code DeferredResult}) and writes only body bytes from the request thread.
 */
public interface ResponseSink {

  /**
   * Delivers a request-scoped notification, such as {@code notifications/progress}.
   *
   * @throws IllegalStateException if the response has already been sent
   */
  void notify(JsonRpcNotification n);

  /**
   * Delivers the single final response. A sink throws only if it wrote nothing of the response,
   * such as when the response cannot be serialized; the exception then leaves the engine, and the
   * request counts as unanswered, for the transport to answer. A failure part-way through the write
   * is the sink's to handle.
   *
   * @throws IllegalStateException if a response has already been sent
   */
  void respond(JsonRpcResponse r);

  /**
   * Says that this request stays open until its handler ends it: from now on it has no time limit.
   * A handler calls it before its first notification. A transport that limits no request does
   * nothing, which is the default. Any sink that wraps another must forward this call to it.
   *
   * @throws IllegalStateException if the response has already been sent
   */
  default void keepOpen() {}

  /**
   * Returns whether the transport cancelled this request: its client went away or it ran out of
   * time. The transport also interrupts the request thread, but this stays true even if the handler
   * swallowed that interrupt, so a request that fails after it is treated as cancelled and gets no
   * response. It may be called from any thread. The default, for a transport that never cancels, is
   * false. Any sink that wraps another must forward this call to it, or a handler would never see
   * the cancel.
   */
  default boolean cancelRequested() {
    return false;
  }

  /**
   * Returns whether the transport cancelled this request because it ran out of time, rather than
   * because its client went away. True only once {@link #cancelRequested()} is true, and then only
   * if the cancel was the transport's time limit; the engine records the difference as {@code
   * error.type}. It may be called from any thread. The default is false. Any sink that wraps
   * another must forward this call to it.
   */
  default boolean timedOut() {
    return false;
  }
}
