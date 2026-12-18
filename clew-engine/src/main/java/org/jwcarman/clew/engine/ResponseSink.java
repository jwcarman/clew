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
 * Where the engine delivers one request's output: any number of notifications, then exactly one
 * response, or, when the client cancelled the request, {@link #cancelled()} instead of the
 * response.
 *
 * <p>A sink serves a single request and is only ever called from the request thread, so
 * implementations need not be thread-safe. The engine binds the sink it hands to a handler to the
 * thread that runs the request: a call from any other thread throws {@link IllegalStateException}
 * rather than taking a lock on the request path (Ruling 9, kept for this milestone). After {@link
 * #respond} or {@link #cancelled} every call throws {@link IllegalStateException}. The engine
 * itself never calls anything after {@code respond} or {@code cancelled}.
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
   * Delivers the single final response.
   *
   * @throws IllegalStateException if a response has already been sent
   */
  void respond(JsonRpcResponse r);

  /**
   * The client cancelled this request; no response follows. The engine calls it at most once,
   * instead of {@link #respond}, on the request thread, and only for a cancel it accepted from the
   * request's own principal. The transport ends the exchange without a JSON-RPC response.
   *
   * <p>Handlers must not call this: it reports the client's decision, not the handler's. The sink a
   * handler receives throws {@link IllegalStateException} from it; a handler that wants to stop
   * early returns or throws instead.
   *
   * @throws IllegalStateException if a response has already been sent or the request was already
   *     cancelled, or if a handler calls it
   */
  void cancelled();

  /**
   * Returns whether the client cancelled this request while it runs, even if the handler swallowed
   * the interrupt. A transport's sink need not override this: the engine wraps it in one that
   * answers from the request's cancel registration. Any sink that wraps another must forward this
   * call to it, or a handler would never see the cancel.
   */
  default boolean cancelRequested() {
    return false;
  }
}
