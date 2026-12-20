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
 * Who may use one handler. A gate decides only without arguments: {@link #permits} when a list is
 * built, and {@link #admits} before a call starts. {@link #invoke} runs around the handler once its
 * arguments are bound, but it sees only who is calling, not the arguments, and does not check the
 * call: whatever checks the arguments or the result, such as a method-security proxy, does so
 * around the handler's bean.
 *
 * <p>An implementation must be thread-safe, and must not keep state per caller.
 */
public interface HandlerGate {

  /**
   * The gate of a handler anyone may use: it is visible to all and calls straight through. The
   * engine adds no interceptor for it, and it is the only gate it treats so.
   */
  HandlerGate OPEN =
      new HandlerGate() {
        @Override
        public boolean visibleToAll() {
          return true;
        }

        @Override
        public boolean permits(ClewIdentity caller) {
          return true;
        }

        @Override
        public Object invoke(ClewIdentity caller, boolean taskRun, Supplier<Object> proceed) {
          return proceed.get();
        }
      };

  /**
   * Returns whether {@link #permits} is true for every caller, so that a list whose gates are all
   * visible to all is not filtered, even when a gate still has work to do in {@link #invoke}. False
   * unless a gate says otherwise, so a list is filtered by default; {@link #OPEN} is visible to
   * all.
   */
  default boolean visibleToAll() {
    return false;
  }

  /**
   * The argument-free check for a live request: may {@code caller} use this handler at all? Used to
   * filter lists and to refuse a call before it binds anything.
   *
   * @param caller who is asking
   * @return true if the handler may be listed to, and started by, {@code caller}
   */
  boolean permits(ClewIdentity caller);

  /**
   * The argument-free check for what reveals this handler without calling it, such as the
   * completions of its arguments: no proxy around the handler runs then, so nothing can turn a
   * refusal into a value. Defaults to {@link #permits}; a gate whose {@link #permits} lets the
   * handler itself decide some refusals during the call must answer them here instead.
   *
   * @param caller who is asking
   * @return true if what is derived from the handler may be shown to {@code caller}
   */
  default boolean permitsWithoutCalling(ClewIdentity caller) {
    return permits(caller);
  }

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
   * Runs the handler under the gate, after its arguments are bound, for example as {@code caller}.
   * It calls {@code proceed} to run the handler; it does not decide again what {@link #admits}
   * decided.
   *
   * @param caller who is calling
   * @param taskRun true if this call is a step of a task (the first run, a resume or a takeover)
   *     rather than a live request
   * @param proceed runs the handler and returns its value
   * @return what {@code proceed} returned
   */
  Object invoke(ClewIdentity caller, boolean taskRun, Supplier<Object> proceed);
}
