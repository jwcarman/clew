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
package org.jwcarman.clew.engine.dispatch;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Maps JSON-RPC method names to handlers.
 *
 * <p>Registration normally happens at startup and lookups happen on every request. The backing
 * {@link ConcurrentHashMap} makes both safe at any time: reads never block and duplicate detection
 * is atomic, so no freezing step or caller-side synchronization is needed. The registry holds
 * handlers only, never per-request state.
 */
public final class MethodRegistry {

  private final Map<String, MethodHandler> handlers = new ConcurrentHashMap<>();

  /**
   * Registers a handler.
   *
   * @throws IllegalStateException if the method is already registered
   */
  public MethodRegistry register(String method, MethodHandler handler) {
    if (handlers.putIfAbsent(method, handler) != null) {
      throw new IllegalStateException("Method already registered: " + method);
    }
    return this;
  }

  /** Returns the handler for the method, or empty if none is registered. */
  public Optional<MethodHandler> find(String method) {
    return Optional.ofNullable(handlers.get(method));
  }
}
