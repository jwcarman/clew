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

import java.util.function.Supplier;
import org.jwcarman.clew.api.ClewIdentity;

/**
 * Who may use one handler. A gate is asked twice: {@link #admits} before a call starts ({@link
 * #permits} when a list is built), with no arguments, and {@link #invoke} around the handler once
 * its arguments are bound.
 *
 * <p>An implementation must be thread-safe, and must not keep state per caller.
 */
public interface HandlerGate {

  /** The gate of a handler anyone may use: it is open, argument-free and calls straight through. */
  HandlerGate OPEN =
      new HandlerGate() {
        @Override
        public boolean isOpen() {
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
          return proceed.get();
        }
      };

  /**
   * Returns whether this gate admits every caller and every call and does nothing around a call.
   * The engine adds no interceptor for an open gate, and a list whose gates are all open is not
   * filtered.
   */
  boolean isOpen();

  /**
   * Returns whether {@link #permits} is true for every caller, so that a list whose gates are all
   * visible to all is not filtered, even when a gate still has work to do in {@link #invoke}. An
   * open gate is visible to all.
   */
  default boolean visibleToAll() {
    return isOpen();
  }

  /**
   * Returns whether the decision depends on the call's arguments. Such a handler is listed to
   * everyone and decided only in {@link #invoke}; {@link #permits} cannot say no for it on
   * arguments it has not seen.
   */
  boolean argumentDependent();

  /**
   * The argument-free check for a live request: may {@code caller} use this handler at all? Used to
   * filter lists and to refuse a call before it binds anything.
   *
   * @param caller who is asking
   * @return true if the handler may be listed to, and started by, {@code caller}
   */
  boolean permits(ClewIdentity caller);

  /**
   * The argument-free check at the start of a call: the same decision as {@link #permits}, but a
   * refusal here refuses a call rather than hides an entry from a list, so an implementation may
   * report it, for example to an audit log.
   *
   * @param caller who is calling
   * @return true if {@code caller} may start a call of this handler
   */
  default boolean admits(ClewIdentity caller) {
    return permits(caller);
  }

  /**
   * Runs the handler under the gate, after its arguments are bound. Implementations decide, then
   * call {@code proceed} to run the handler body, or throw to refuse it.
   *
   * @param call the bound call
   * @param proceed runs the handler body and returns its value
   * @return what {@code proceed} returned, or a value the gate substitutes
   */
  Object invoke(GatedCall call, Supplier<Object> proceed);
}
