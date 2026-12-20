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
package org.jwcarman.clew.engine.observe;

/**
 * The signal that a request failed, which the engine passes to {@code Observation.error} so a
 * tracing handler marks the span ERROR with this description. It is never thrown, so it has no
 * stack trace; the observation's {@code error.type} comes from the request context, never from this
 * class.
 */
public final class OperationFailed extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /**
   * A failure described by {@code description}.
   *
   * @param description what the span's status says; null for none
   */
  public OperationFailed(String description) {
    super(description, null, false, false);
  }
}
