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
import org.jwcarman.clew.api.ClewIdentity;

/**
 * One bound call as a {@link HandlerGate} sees it.
 *
 * <p>The arguments include any {@code ClewContext}. A task run is the first run, a resume or a
 * takeover of a task step. Calls are compared by identity, since they hold an array.
 */
public final class GatedCall {

  private final Method method;
  private final Object bean;
  private final Object[] arguments;
  private final ClewIdentity caller;
  private final boolean taskRun;

  /**
   * Creates a call.
   *
   * @param method the handler method
   * @param bean the bean it is called on
   * @param arguments the converted values, in parameter order; kept, not copied
   * @param caller who is calling
   * @param taskRun true if this call is a step of a task
   */
  public GatedCall(
      Method method, Object bean, Object[] arguments, ClewIdentity caller, boolean taskRun) {
    this.method = method;
    this.bean = bean;
    this.arguments = arguments;
    this.caller = caller;
    this.taskRun = taskRun;
  }

  /** Returns the handler method. */
  public Method method() {
    return method;
  }

  /** Returns the bean the method is called on. */
  public Object bean() {
    return bean;
  }

  /** Returns the converted values the method receives; not copied, so a gate must not modify it. */
  public Object[] arguments() {
    return arguments;
  }

  /** Returns who is calling. */
  public ClewIdentity caller() {
    return caller;
  }

  /** Returns true if this call is a step of a task rather than a live request. */
  public boolean taskRun() {
    return taskRun;
  }
}
