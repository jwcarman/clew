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

/** How long to wait before the next try: 1 second after the first failure, doubling to a limit. */
final class RetryDelay {

  static final Duration FIRST = Duration.ofSeconds(1);

  private final Duration longest;

  private Duration next = FIRST;

  /** Creates the delays of a read, which streams wait for: 30 seconds at most. */
  RetryDelay() {
    this(Duration.ofSeconds(30));
  }

  private RetryDelay(Duration longest) {
    this.longest = longest;
  }

  /**
   * Returns the delays of a subscription, which nothing waits for: 5 minutes at most, since a store
   * whose user may not subscribe fails for ever, and its client may log each time.
   */
  static RetryDelay ofHints() {
    return new RetryDelay(Duration.ofMinutes(5));
  }

  /** Returns the time to wait after one more failure. */
  Duration afterFailure() {
    Duration delay = next;
    Duration doubled = delay.multipliedBy(2);
    next = doubled.compareTo(longest) > 0 ? longest : doubled;
    return delay;
  }

  /** Starts again with the shortest delay. */
  void reset() {
    next = FIRST;
  }
}
