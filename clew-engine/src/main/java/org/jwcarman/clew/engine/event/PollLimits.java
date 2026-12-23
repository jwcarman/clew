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
import java.time.Instant;
import org.jwcarman.clew.model.event.PollEventsParams;

/**
 * What one poll may return, from what the client asked for.
 *
 * @param maxEvents the most events, after clew's default and cap
 * @param notBefore the earliest time to return, or null for no limit
 */
record PollLimits(int maxEvents, Instant notBefore) {

  /** Works out the limits of a poll made now. */
  static PollLimits of(PollEventsParams params, EventSettings settings, Clock clock) {
    Long requested = params.maxEvents();
    return new PollLimits(
        requested == null
            ? settings.defaultMaxEvents()
            : (int) Math.min(requested, settings.maxEvents()),
        notBefore(params.maxAgeMs(), clock.instant()));
  }

  /**
   * Returns the earliest time of an event that is {@code maxAgeMs} old at most, or null for no
   * limit.
   *
   * <p>A time before 1970 is no limit: every event is later, and a store's backend need not accept
   * such a time.
   */
  static Instant notBefore(Long maxAgeMs, Instant now) {
    return maxAgeMs == null || maxAgeMs > now.toEpochMilli() ? null : now.minusMillis(maxAgeMs);
  }
}
