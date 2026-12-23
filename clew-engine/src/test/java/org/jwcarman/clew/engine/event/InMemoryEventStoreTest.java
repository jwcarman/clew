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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** What is this store's own; the {@code EventStoreContract} covers what every store does. */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class InMemoryEventStoreTest {

  private static final String NAME = "incident.opened";
  private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");

  private final SettableClock clock = new SettableClock();
  private final InMemoryEventStore store = new InMemoryEventStore(clock, 3);

  private String start;

  @BeforeEach
  void remember_the_start() {
    start = store.head(NAME);
  }

  private void append(String... eventIds) {
    store.append(Stream.of(eventIds).map(id -> new NewEvent(NAME, id, T0, "{}")).toList());
  }

  private EventRead read(String after) {
    return store.read(NAME, after, null, 10);
  }

  @Test
  void positions_count_from_one_after_the_stores_prefix() {
    assertThat(start).matches("memory:[0-9a-f]{8}-0");
    String prefix = start.substring(0, 16);

    append("a", "b");

    assertThat(read(start).events())
        .extracting(StoredEvent::position)
        .containsExactly(prefix + "1", prefix + "2");
    assertThat(store.head(NAME)).isEqualTo(prefix + "2");
  }

  @Test
  void a_position_from_another_instance_reads_truncated() {
    append("a");
    String old = store.head(NAME);
    InMemoryEventStore restarted = new InMemoryEventStore(clock, 3);
    restarted.append(List.of(new NewEvent(NAME, "b", T0, "{}"), new NewEvent(NAME, "c", T0, "{}")));

    EventRead read = restarted.read(NAME, old, null, 10);

    assertThat(read).isEqualTo(new EventRead(List.of(), restarted.head(NAME), true, true));
  }

  @Test
  void an_event_past_the_capacity_evicts_the_oldest() {
    append("a", "b", "c");
    String first = read(start).events().getFirst().position();
    assertThat(read(start).truncated()).isFalse();

    append("d");

    assertThat(read(start).events())
        .extracting(StoredEvent::eventId)
        .containsExactly("b", "c", "d");
    assertThat(read(start).truncated()).isTrue();
    assertThat(read(first).truncated()).isFalse();
  }

  @Test
  void capacity_is_counted_per_name() {
    append("a", "b", "c");

    store.append(List.of(new NewEvent("other", "d", T0, "{}")));

    assertThat(read(start).truncated()).isFalse();
  }

  @Test
  void append_time_stands_still_while_the_clock_is_behind() {
    append("a");
    clock.now = T0.minus(Duration.ofMinutes(1));
    append("b");
    clock.now = T0.plusSeconds(1);
    append("c");

    assertThat(read(start).events())
        .extracting(StoredEvent::appendedAt)
        .containsExactly(T0, T0, T0.plusSeconds(1));
  }

  @Test
  void events_appended_at_the_same_time_stay_or_go_together() {
    append("a", "b");
    clock.now = T0.plusSeconds(1);
    append("c");

    assertThat(store.read(NAME, start, T0, 10).events()).hasSize(3);
    store.trim(NAME, T0);
    assertThat(read(start).events()).hasSize(3);
    store.trim(NAME, T0.plusSeconds(1));
    assertThat(read(start).events()).extracting(StoredEvent::eventId).containsExactly("c");
  }

  @ParameterizedTest
  @ValueSource(ints = {0, -1})
  void a_capacity_below_one_is_refused(int capacity) {
    assertThatThrownBy(() -> new InMemoryEventStore(clock, capacity))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("capacity must be at least 1, not " + capacity);
  }

  @Test
  void a_limit_below_one_is_refused() {
    assertThatThrownBy(() -> store.read(NAME, start, null, 0))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("limit must be at least 1, not 0");
  }

  @Test
  void it_does_not_join_transactions() {
    assertThat(store.joinsTransactions()).isFalse();
  }

  /** A clock that shows what a test sets, forwards or back. */
  private static final class SettableClock extends Clock {

    private Instant now = T0;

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
