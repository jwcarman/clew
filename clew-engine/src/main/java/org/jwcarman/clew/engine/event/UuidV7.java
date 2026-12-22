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

import java.security.SecureRandom;
import java.time.Clock;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.random.RandomGenerator;

/**
 * Makes version 7 UUIDs (RFC 9562, section 5.7), each greater than the one before.
 *
 * <p>The scheme is the fixed-length dedicated counter of section 6.2 (method 1): the 12 bits of
 * {@code rand_a} count the ids of one millisecond, and the 62 bits of {@code rand_b} are random in
 * every id. A new millisecond starts its counter at a random value with the top bit clear, which
 * leaves room for at least 2049 ids. Two cases keep the timestamp away from the clock, and neither
 * waits for it:
 *
 * <ul>
 *   <li>a full counter carries into the timestamp, which then runs ahead of the clock until the
 *       clock passes it;
 *   <li>when the clock goes back, the ids stay at the last timestamp and go on counting.
 * </ul>
 *
 * <p>Safe for concurrent use: every id of one instance has its own timestamp and counter. Ids of
 * different instances, as on two nodes, differ by their random bits.
 */
final class UuidV7 {

  private static final int COUNTER_BITS = 12;
  private static final long COUNTER_MASK = (1L << COUNTER_BITS) - 1;
  private static final int COUNTER_STARTS = 1 << (COUNTER_BITS - 1);
  private static final long VERSION = 7L << COUNTER_BITS;
  private static final long VARIANT = 1L << 63;

  private final Clock clock;
  private final RandomGenerator random;

  /** The last id's timestamp in milliseconds, then its counter: adding 1 carries between them. */
  private final AtomicLong last = new AtomicLong();

  /**
   * Creates a generator.
   *
   * @param clock gives the timestamps
   * @param random gives the random bits; must be safe for concurrent use. Clients see the ids, so
   *     production passes a {@link SecureRandom} from its default constructor: from the output of a
   *     weaker generator, a client could work out the ids of events it may not see
   */
  UuidV7(Clock clock, RandomGenerator random) {
    this.clock = Objects.requireNonNull(clock, "clock");
    this.random = Objects.requireNonNull(random, "random");
  }

  /** Returns a new id, greater than every id this instance has returned. */
  UUID next() {
    long now = clock.millis() << COUNTER_BITS;
    long start = now | random.nextInt(COUNTER_STARTS);
    // Smaller than now, whose counter is 0, means of an earlier millisecond.
    long current = last.updateAndGet(previous -> previous < now ? start : previous + 1);
    long timestamp = current >>> COUNTER_BITS;
    return new UUID(
        timestamp << 16 | VERSION | current & COUNTER_MASK, VARIANT | random.nextLong() >>> 2);
  }
}
