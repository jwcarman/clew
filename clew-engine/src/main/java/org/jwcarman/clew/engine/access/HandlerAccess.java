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
package org.jwcarman.clew.engine.access;

import java.lang.reflect.Method;
import org.jwcarman.clew.engine.handler.HandlerMethod;

/**
 * Decides, once per handler at startup, who may use it: the engine's seam to an authorization
 * mechanism it knows nothing about. The engine stays free of any security library; an integration
 * implements this and returns one {@link HandlerGate} per handler.
 */
@FunctionalInterface
public interface HandlerAccess {

  /** Every handler is open to every caller. */
  HandlerAccess OPEN = (handler, bean) -> HandlerGate.OPEN;

  /**
   * Returns the gate for one handler; called once, when the handler is registered.
   *
   * @param handler the handler's method model
   * @param bean the bean the handler is called on
   * @return the handler's gate, {@link HandlerGate#OPEN} for a handler anyone may use
   * @throws IllegalStateException to fail startup, such as for a handler whose security cannot be
   *     enforced
   */
  HandlerGate gate(HandlerMethod handler, Object bean);

  /**
   * Fails startup if {@code method} carries a security annotation that nothing would apply when
   * clew calls it on {@code bean}. It is for application code that has no gate of its own, such as
   * an event's predicate or source; {@link #gate} does the same for a handler.
   *
   * @param method the method clew calls
   * @param beanClass the class its author wrote, not its proxy
   * @param bean the finished bean, its proxy when it has one
   * @throws IllegalStateException if an annotation would be ignored
   */
  default void requireEnforced(Method method, Class<?> beanClass, Object bean) {
    // No integration reads security annotations, so there are none to enforce.
  }

  /**
   * Returns the gate of application code that has none of its own, such as an event's predicate or
   * source: it admits every caller, and is visible to all, but may run the code as its caller.
   * Security annotations on such a bean are the work of its proxy; {@link #requireEnforced} checks
   * that it has one.
   *
   * @return {@link HandlerGate#OPEN} unless an integration has something to do around the code
   */
  default HandlerGate unannotatedGate() {
    return HandlerGate.OPEN;
  }
}
