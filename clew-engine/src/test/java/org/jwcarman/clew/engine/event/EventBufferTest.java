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

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.event.EventBuffer.Tailer;

/** Batches of events whose position is {@code "p"} and their number, and whose time it is too. */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EventBufferTest {

  private static final int MEBIBYTE = 1024 * 1024;

  private static final int MOST = 4 * MEBIBYTE;

  private final Simulation time = new Simulation();

  private EventBuffer buffer = new EventBuffer(time, MOST);

  private static StoredEvent event(int number, int bytes) {
    return new StoredEvent(
        "p" + number, "" + number, Instant.EPOCH, Instant.ofEpochSecond(number), "x".repeat(bytes));
  }

  private static EventBatch batch(int from, int to, boolean truncated) {
    return new EventBatch(
        "p" + from,
        IntStream.rangeClosed(from + 1, to).mapToObj(number -> event(number, 1)).toList(),
        "p" + to,
        truncated);
  }

  /** Adds one event of a size, after the one numbered before it. */
  private void addLarge(int number, int bytes) {
    buffer.add(
        new EventBatch("p" + (number - 1), List.of(event(number, bytes)), "p" + number, false));
  }

  private Optional<EventRead> readNow(String after, Instant earliest) {
    try (Tailer tailer = buffer.tailer(() -> {})) {
      return tailer.readNow(after, earliest);
    }
  }

  private Optional<EventRead> after(int number) {
    return readNow("p" + number, Instant.EPOCH);
  }

  /** Reads on until the newest event, and returns the numbers, with "gap" where one was told. */
  private List<String> allAfter(int number) {
    EventRead read = after(number).orElseThrow();
    List<String> found = new ArrayList<>();
    while (true) {
      if (read.truncated()) {
        found.add("gap");
      }
      read.events().forEach(event -> found.add(event.eventId()));
      if (read.endOfLog()) {
        return found;
      }
      read = readNow(read.next(), Instant.EPOCH).orElseThrow();
    }
  }

  @Test
  void an_empty_one_knows_no_position() {
    assertThat(after(0)).isEmpty();
    assertThat(buffer.tailer(() -> {}).latest()).isNull();
  }

  @Test
  void a_position_in_any_batch_goes_on_to_the_newest_event() {
    buffer.add(batch(3, 3, false));
    buffer.add(batch(3, 5, false));
    buffer.add(batch(5, 6, false));
    buffer.add(batch(6, 9, false));

    assertThat(allAfter(3)).containsExactly("4", "5", "6", "7", "8", "9");
    assertThat(allAfter(4)).containsExactly("5", "6", "7", "8", "9");
    assertThat(allAfter(5)).containsExactly("6", "7", "8", "9");
    assertThat(allAfter(8)).containsExactly("9");
    assertThat(after(8).orElseThrow().endOfLog()).as("nothing is left to read").isTrue();
    assertThat(after(9)).contains(new EventRead(List.of(), "p9", false, true));
    assertThat(after(2)).isEmpty();
    assertThat(after(10)).isEmpty();
  }

  @Test
  void a_batch_with_a_gap_starts_again_and_tells_only_who_was_before_it() {
    buffer.add(batch(0, 2, false));
    buffer.add(new EventBatch("p2", List.of(event(6, 1), event(7, 1)), "p7", true));
    buffer.add(batch(7, 8, false));

    assertThat(after(0)).isEmpty();
    assertThat(after(1)).isEmpty();
    assertThat(allAfter(2)).containsExactly("gap", "6", "7", "8");
    assertThat(allAfter(6)).containsExactly("7", "8");
  }

  @Test
  void so_does_a_gap_with_no_event_after_it() {
    buffer.add(batch(0, 2, false));
    buffer.add(new EventBatch("p2", List.of(), "p5", true));

    assertThat(after(1)).isEmpty();
    assertThat(after(2)).contains(new EventRead(List.of(), "p5", true, true));
    assertThat(after(5)).contains(new EventRead(List.of(), "p5", false, true));
  }

  @Test
  void a_batch_with_a_gap_and_no_event_is_not_the_end_once_there_is_another() {
    buffer.add(new EventBatch("p2", List.of(), "p5", true));
    buffer.add(batch(5, 7, false));

    assertThat(allAfter(2)).containsExactly("gap", "6", "7");
  }

  @Test
  void a_batch_that_only_moves_the_position_leads_on() {
    buffer.add(batch(0, 2, false));
    buffer.add(new EventBatch("p2", List.of(), "p5", false));
    assertThat(after(2)).contains(new EventRead(List.of(), "p5", false, true));

    buffer.add(batch(5, 7, false));

    assertThat(allAfter(1)).containsExactly("2", "6", "7");
    assertThat(allAfter(2)).containsExactly("6", "7");
    assertThat(allAfter(5)).containsExactly("6", "7");
  }

  @Test
  void the_oldest_batches_go_when_there_is_no_room() {
    buffer.add(batch(0, 0, false));
    for (int number = 1; number <= 5; number++) {
      addLarge(number, MEBIBYTE);
    }

    // Three and what they take beside fit in four.
    assertThat(after(0)).isEmpty();
    assertThat(after(1)).as("the event just dropped").isEmpty();
    assertThat(allAfter(2)).as("the oldest edge").containsExactly("3", "4", "5");
    assertThat(allAfter(4)).containsExactly("5");
  }

  @Test
  void what_a_gap_made_it_forget_takes_no_room() {
    for (int number = 1; number <= 3; number++) {
      addLarge(number, MEBIBYTE);
    }
    buffer.add(new EventBatch("p3", List.of(event(10, 1)), "p10", true));
    for (int number = 11; number <= 14; number++) {
      addLarge(number, MEBIBYTE);
    }

    assertThat(after(10)).as("the first after the gap, just dropped").isEmpty();
    assertThat(allAfter(11)).containsExactly("12", "13", "14");
  }

  @Test
  void many_small_events_count_for_what_they_take_beside_their_payload() {
    int most = MOST / EventBuffer.EVENT_BYTES;
    for (int from = 0; from < 2 * most; from += 100) {
      buffer.add(batch(from, from + 100, false));
    }

    int newest = 2 * most / 100 * 100 + (2 * most % 100 == 0 ? 0 : 100);
    assertThat(after(newest - most - 100)).isEmpty();
    assertThat(after(newest - most * 9 / 10)).isPresent();
  }

  @Test
  void the_newest_batch_stays_even_if_it_is_too_large() {
    addLarge(1, 1);
    addLarge(2, 5 * MEBIBYTE);

    assertThat(after(0)).isEmpty();
    assertThat(allAfter(1)).containsExactly("2");

    addLarge(3, 1);
    assertThat(after(1)).isEmpty();
    assertThat(allAfter(2)).containsExactly("3");
  }

  @Test
  void with_no_room_only_the_newest_batch_stays() {
    buffer = new EventBuffer(time, 0);
    buffer.add(batch(0, 0, false));
    buffer.add(batch(0, 2, false));
    buffer.add(batch(2, 3, false));

    assertThat(after(1)).isEmpty();
    assertThat(allAfter(2)).containsExactly("3");
  }

  /** As on a Kafka topic that gets records that are no events, and nothing else. */
  @Test
  void batches_without_events_take_room_too() {
    int most = MOST / EventBuffer.EVENT_BYTES;
    for (int from = 0; from < 2 * most; from++) {
      buffer.add(new EventBatch("p" + from, List.of(), "p" + (from + 1), false));
    }

    assertThat(after(most / 2)).isEmpty();
    assertThat(after(2 * most - 2)).isPresent();
  }

  @Test
  void events_that_are_too_old_are_not_read_from_memory() {
    buffer.add(batch(0, 3, false));
    buffer.add(batch(3, 5, false));

    assertThat(readNow("p1", Instant.ofEpochSecond(3))).isEmpty();
    assertThat(readNow("p2", Instant.ofEpochSecond(3)).orElseThrow().events())
        .extracting(StoredEvent::eventId)
        .containsExactly("3");
    assertThat(readNow("p5", Instant.MAX)).as("nothing is left to be too old").isPresent();
  }

  @Nested
  class Tailing {

    private static final Duration LONG = Duration.ofSeconds(10);

    private Tailer tailer() {
      return buffer.tailer(() -> {});
    }

    /** Reads on, and notes the numbers and when that was. */
    private String read(Tailer tailer, String after) {
      try {
        List<String> found =
            tailer.read(after, () -> Instant.EPOCH, LONG).orElseThrow().events().stream()
                .map(StoredEvent::eventId)
                .toList();
        return found + " at " + time.elapsed().toSeconds();
      } catch (InterruptedException e) {
        throw new IllegalStateException(e);
      }
    }

    @Test
    void a_read_waits_for_what_is_added() {
      buffer.add(batch(0, 0, false));
      Tailer tailer = tailer();
      time.at(3, () -> buffer.add(batch(0, 2, false)));

      assertThat(read(tailer, "p0")).isEqualTo("[1, 2] at 3");
    }

    @Test
    void a_read_finds_nothing_when_its_time_is_over() {
      buffer.add(batch(0, 0, false));

      assertThat(read(tailer(), "p0")).isEqualTo("[] at 10");
    }

    @Test
    void a_read_finds_nothing_when_it_is_only_woken() {
      buffer.add(batch(0, 0, false));
      Tailer tailer = tailer();
      time.at(4, tailer::wake);

      assertThat(read(tailer, "p0")).isEqualTo("[] at 4");
    }

    @Test
    void what_was_added_since_the_last_read_is_read_at_once() {
      buffer.add(batch(0, 0, false));
      Tailer tailer = tailer();
      buffer.add(batch(0, 1, false));

      assertThat(read(tailer, "p0")).isEqualTo("[1] at 0");
    }

    @Test
    void every_tailer_gets_everything_at_its_own_pace() {
      buffer.add(batch(0, 0, false));
      Tailer quick = tailer();
      Tailer slow = tailer();

      buffer.add(batch(0, 1, false));
      assertThat(read(quick, "p0")).isEqualTo("[1] at 0");
      buffer.add(batch(1, 2, false));
      assertThat(read(quick, "p1")).isEqualTo("[2] at 0");

      assertThat(read(slow, "p0")).isEqualTo("[1] at 0");
      assertThat(slow.readNow("p1", Instant.EPOCH).orElseThrow().next()).isEqualTo("p2");
    }

    @Test
    void one_that_has_fallen_behind_has_to_ask_the_store() throws Exception {
      buffer = new EventBuffer(time, 0);
      buffer.add(batch(0, 0, false));
      Tailer tailer = tailer();
      buffer.add(batch(0, 1, false));
      buffer.add(batch(1, 2, false));

      assertThat(tailer.read("p0", () -> Instant.EPOCH, LONG)).isEmpty();
    }

    @Test
    void a_closed_one_is_a_tailer_no_longer() {
      AtomicInteger closed = new AtomicInteger();
      Tailer tailer = buffer.tailer(closed::incrementAndGet);
      assertThat(buffer.hasTailers()).isTrue();

      tailer.close();

      assertThat(buffer.hasTailers()).isFalse();
      assertThat(closed).hasValue(1);
    }
  }
}
