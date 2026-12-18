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
 * response.
 *
 * <p>A sink serves a single request and is only ever called from the request thread, so
 * implementations need not be thread-safe. After {@link #respond} every call throws {@link
 * IllegalStateException}. The engine itself never calls {@code notify} after {@code respond}.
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
}
