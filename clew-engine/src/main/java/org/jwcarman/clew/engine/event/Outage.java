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

import java.time.Duration;

/**
 * Something that fails again and again until it succeeds: whoever has to know is told once, and the
 * next try comes after 1 second, then after twice as long each time, up to a limit. One thread at a
 * time reports to it; any may ask whether it {@link #lasts}.
 */
final class Outage {

  static final Duration FIRST_DELAY = Duration.ofSeconds(1);

  private final Duration longest;
  private Duration next = FIRST_DELAY;
  private volatile boolean lasts;

  /** One that streams wait for: 30 seconds between two tries at most. */
  Outage() {
    this(Duration.ofSeconds(30));
  }

  Outage(Duration longest) {
    this.longest = longest;
  }

  /** Notes a failure, and returns whether it is the first since the last success. */
  boolean begins() {
    boolean first = !lasts;
    lasts = true;
    return first;
  }

  /** Returns the time to the next try, which is longer after each failure. */
  Duration delay() {
    Duration delay = next;
    Duration doubled = delay.multipliedBy(2);
    next = doubled.compareTo(longest) > 0 ? longest : doubled;
    return delay;
  }

  boolean lasts() {
    return lasts;
  }

  /** Notes a success, and returns whether it ends a run of failures. */
  boolean isOver() {
    boolean ended = lasts;
    lasts = false;
    next = FIRST_DELAY;
    return ended;
  }
}
