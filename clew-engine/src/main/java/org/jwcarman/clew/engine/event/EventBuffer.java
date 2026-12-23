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

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

/**
 * The newest events of one log, as its {@link EventTail} has read them: a run of batches of which
 * each starts where the one before ends. A stream whose position is in it reads on from here and
 * not from the store. A batch that does not fit the run, or that tells of missed events, starts a
 * new one, so nobody can read across a gap without being told.
 *
 * <p>It drops the oldest batches when all take too much. The newest stays, whatever its size.
 *
 * <p>One thread at a time adds; any may read meanwhile, without waiting.
 */
final class EventBuffer {

  /**
   * About what an event takes beside its payload: its objects, id, position and place. A batch
   * counts as one more, so that those without events are not kept for ever.
   */
  static final int EVENT_BYTES = 400;

  /**
   * Where a reader goes on that has read up to a position.
   *
   * @param batch the batch that has the next event, or the newest if there is none
   * @param index the next event's index in it
   * @param truncated whether events were missed between the position and that event
   */
  private record Place(EventBatch batch, int index, boolean truncated) {}

  private final long mostBytes;
  private final Map<String, Place> places = new ConcurrentHashMap<>();
  private final AtomicReference<EventBatch> latest = new AtomicReference<>();

  /** Only who adds uses what follows. */
  private final Deque<EventBatch> batches = new ArrayDeque<>();

  private long bytes;

  /**
   * Creates an empty one.
   *
   * @param mostBytes about what the batches held may take
   */
  EventBuffer(long mostBytes) {
    this.mostBytes = mostBytes;
  }

  /** Returns the newest batch; null until there is one. */
  EventBatch latest() {
    return latest.get();
  }

  /** Adds what comes next, and forgets what is there if it does not. */
  void add(EventBatch batch) {
    EventBatch before = latest.get();
    if (before == null || batch.truncated() || !batch.from().equals(before.next())) {
      places.clear();
      batches.clear();
      bytes = 0;
    }
    batches.add(batch);
    bytes += bytesOf(batch);
    // Backwards, so that who comes in by the first place finds the others.
    List<StoredEvent> events = batch.events();
    places.put(batch.next(), new Place(batch, events.size(), false));
    for (int i = events.size() - 1; i > 0; i--) {
      places.put(events.get(i - 1).position(), new Place(batch, i, false));
    }
    places.put(batch.from(), new Place(batch, 0, batch.truncated()));
    while (bytes > mostBytes && batches.size() > 1) {
      drop(batches.remove());
    }
    latest.set(batch);
  }

  /** Forgets the oldest batch, all but its end, which is the start of the next. */
  private void drop(EventBatch batch) {
    bytes -= bytesOf(batch);
    Stream.concat(Stream.of(batch.from()), batch.events().stream().map(StoredEvent::position))
        .filter(position -> !position.equals(batch.next()))
        .forEach(places::remove);
  }

  private static long bytesOf(EventBatch batch) {
    return EVENT_BYTES
        + batch.events().stream()
            .mapToLong(event -> (long) event.json().length() + EVENT_BYTES)
            .sum();
  }

  /**
   * Reads on after a position, as {@link EventStore#read} does: at most to the end of a batch.
   *
   * @param earliest the earliest append time of an event that may be read here
   * @return what comes next; empty if the position is not here, or an event of the batch that comes
   *     next is too old
   */
  Optional<EventRead> readOn(String after, Instant earliest) {
    EventBatch newest = latest.get();
    Place place = places.get(after);
    if (place == null) {
      return Optional.empty();
    }
    EventBatch batch = place.batch();
    List<StoredEvent> all = batch.events();
    List<StoredEvent> events = place.index() == 0 ? all : all.subList(place.index(), all.size());
    if (events.stream().anyMatch(event -> event.appendedAt().isBefore(earliest))) {
      return Optional.empty();
    }
    // With a batch after this one, the place at its end would be in that one.
    boolean end = batch == newest || after.equals(batch.next());
    return Optional.of(new EventRead(events, batch.next(), place.truncated(), end));
  }
}
