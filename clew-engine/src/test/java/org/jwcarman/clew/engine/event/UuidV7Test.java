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

import static org.assertj.core.api.Assertions.assertThat;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class UuidV7Test {

  private static final Instant T0 = Instant.parse("2026-01-01T00:00:00.123Z");

  /** How many ids one millisecond holds when its counter starts at the highest value, 0x7ff. */
  private static final int FEWEST_IN_A_MILLISECOND = 0x801;

  private final SettableClock clock = new SettableClock();
  private final UuidV7 ids = new UuidV7(clock, new SecureRandom());

  private static Instant time(UUID id) {
    return Instant.ofEpochMilli(id.getMostSignificantBits() >>> 16);
  }

  /** The order clients see: that of the text, which is also that of the bytes. */
  private static void assertIncreasing(List<UUID> uuids) {
    assertThat(uuids.stream().map(UUID::toString).toList())
        .isSortedAccordingTo(String::compareTo)
        .doesNotHaveDuplicates();
  }

  private static List<UUID> take(UuidV7 ids, int count) {
    return Stream.generate(ids::next).limit(count).toList();
  }

  @Nested
  class Layout {

    @Test
    void uuid_v7_has_version_variant_and_increases() {
      UUID first = ids.next();
      clock.now = T0.plusMillis(1);
      UUID second = ids.next();

      assertThat(List.of(first, second))
          .allSatisfy(id -> {
            assertThat(id.version()).isEqualTo(7);
            assertThat(id.variant()).isEqualTo(2);
          });
      assertThat(time(first)).isEqualTo(T0);
      assertThat(time(second)).isEqualTo(T0.plusMillis(1));
      assertIncreasing(List.of(first, second));
    }

    @Test
    void random_bits_never_reach_the_version_the_variant_or_the_top_of_the_counter() {
      clock.now = Instant.ofEpochMilli(0x0123456789abL);

      assertThat(new UuidV7(clock, () -> -1L).next())
          .hasToString("01234567-89ab-77ff-bfff-ffffffffffff");
      assertThat(new UuidV7(clock, () -> 0L).next())
          .hasToString("01234567-89ab-7000-8000-000000000000");
    }

    @Test
    void ids_of_one_millisecond_differ_in_more_than_the_counter() {
      assertThat(take(ids, 100)).extracting(UUID::getLeastSignificantBits).doesNotHaveDuplicates();
    }
  }

  @Nested
  class When_the_clock_does_not_advance {

    @Test
    void many_ids_in_one_millisecond_are_distinct_and_increase() {
      assertIncreasing(take(ids, 20_000));
    }

    @Test
    void a_full_counter_carries_into_the_timestamp() {
      UuidV7 highest = new UuidV7(clock, () -> -1L);

      List<UUID> uuids = take(highest, FEWEST_IN_A_MILLISECOND + 1);

      assertThat(time(uuids.get(FEWEST_IN_A_MILLISECOND - 1))).isEqualTo(T0);
      assertThat(time(uuids.getLast())).isEqualTo(T0.plusMillis(1));
      assertThat(uuids).allSatisfy(id -> assertThat(id.version()).isEqualTo(7));
      assertIncreasing(uuids);
    }

    @Test
    void a_clock_that_goes_back_does_not_take_the_ids_back() {
      List<UUID> uuids = new ArrayList<>(take(ids, 10));
      clock.now = T0.minus(Duration.ofHours(1));
      uuids.addAll(take(ids, 10));

      assertThat(uuids).allSatisfy(id -> assertThat(time(id)).isEqualTo(T0));

      clock.now = T0.plusMillis(1);
      uuids.add(ids.next());

      assertThat(time(uuids.getLast())).isEqualTo(T0.plusMillis(1));
      assertIncreasing(uuids);
    }
  }

  @Nested
  class With_concurrent_callers {

    private static final int CALLERS = 8;
    private static final int EACH = 5_000;

    private void assertDistinctAndIncreasingPerCaller(UuidV7 shared) throws Exception {
      CyclicBarrier start = new CyclicBarrier(CALLERS);
      Callable<List<UUID>> caller =
          () -> {
            start.await();
            return take(shared, EACH);
          };
      Set<UUID> all = new HashSet<>();
      try (ExecutorService executor = Executors.newFixedThreadPool(CALLERS)) {
        List<Future<List<UUID>>> results =
            Stream.generate(() -> executor.submit(caller)).limit(CALLERS).toList();
        for (Future<List<UUID>> result : results) {
          assertIncreasing(result.get());
          all.addAll(result.get());
        }
      }
      assertThat(all).hasSize(CALLERS * EACH);
    }

    @Test
    void ids_are_distinct_and_each_callers_increase() throws Exception {
      assertDistinctAndIncreasingPerCaller(new UuidV7(Clock.systemUTC(), new SecureRandom()));
    }

    @Test
    void the_counter_alone_keeps_them_distinct_in_one_millisecond() throws Exception {
      assertDistinctAndIncreasingPerCaller(new UuidV7(clock, () -> 0L));
    }
  }

  /** A clock that shows what a test sets, forwards or back. */
  private static final class SettableClock extends Clock {

    private volatile Instant now = T0;

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      throw new UnsupportedOperationException("withZone");
    }

    @Override
    public Instant instant() {
      return now;
    }
  }
}
