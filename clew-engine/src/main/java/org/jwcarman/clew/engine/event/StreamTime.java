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
package org.jwcarman.clew.engine.event;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.jwcarman.clew.engine.event.EventTail.Listener;

/** The time as streams see it. Tests move it by hand. */
interface StreamTime {

  /** Returns the time of day. */
  Instant now();

  /** Returns a time in nanoseconds that only its differences give a meaning. */
  long nanos();

  /** Waits until the listener is woken, or for {@code atMost}. */
  void await(Listener listener, Duration atMost) throws InterruptedException;

  /** Returns the real time, with the time of day from {@code clock}. */
  static StreamTime of(Clock clock) {
    return new StreamTime() {
      @Override
      public Instant now() {
        return clock.instant();
      }

      @Override
      public long nanos() {
        return System.nanoTime();
      }

      @Override
      public void await(Listener listener, Duration atMost) throws InterruptedException {
        listener.await(atMost);
      }
    };
  }
}
