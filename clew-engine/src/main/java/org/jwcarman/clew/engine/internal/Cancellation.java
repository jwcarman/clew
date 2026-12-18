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

package org.jwcarman.clew.engine.internal;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/** Recognises a cancelled request: an interrupted thread or an {@link InterruptedException}. */
public final class Cancellation {

  private Cancellation() {}

  /**
   * Returns whether the current thread is interrupted or {@code e}'s cause chain contains an {@link
   * InterruptedException}. The walk stops at the first repeated throwable, so a cyclic chain ends.
   */
  public static boolean isCancellation(Throwable e) {
    if (Thread.currentThread().isInterrupted()) {
      return true;
    }
    Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    for (Throwable t = e; t != null && seen.add(t); t = t.getCause()) {
      if (t instanceof InterruptedException) {
        return true;
      }
    }
    return false;
  }
}
