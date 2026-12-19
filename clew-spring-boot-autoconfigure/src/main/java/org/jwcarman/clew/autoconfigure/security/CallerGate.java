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
package org.jwcarman.clew.autoconfigure.security;

import java.util.function.Supplier;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.engine.access.GatedCall;
import org.jwcarman.clew.engine.access.HandlerGate;

/**
 * The gate of a handler with no method-security annotation while Spring Security is present: it
 * admits everyone, so lists of such handlers stay the engine's prebuilt node, but it is not open,
 * because each call still runs as its caller. A task run, or a request with no live authentication,
 * installs the rebuilt caller for the call, so a downstream {@code @PreAuthorize} bean sees who the
 * handler runs for.
 */
final class CallerGate implements HandlerGate {

  private final Callers callers;

  /**
   * Creates the gate.
   *
   * @param callers who each call runs as
   */
  CallerGate(Callers callers) {
    this.callers = callers;
  }

  @Override
  public boolean isOpen() {
    return false;
  }

  @Override
  public boolean visibleToAll() {
    return true;
  }

  @Override
  public boolean argumentDependent() {
    return false;
  }

  @Override
  public boolean permits(ClewIdentity caller) {
    return true;
  }

  @Override
  public Object invoke(GatedCall call, Supplier<Object> proceed) {
    return callers.runAs(call, _ -> proceed.get());
  }
}
