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
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * The newest events of one log, as its {@link EventReader} has read them: a run of batches of which
 * each starts where the one before ends. A stream whose position is in it reads on from here and
 * not from the store. A batch that tells of missed events starts a new one, so nobody can read
 * across a gap without being told.
 *
 * <p>It drops the oldest batches when all take too much. The newest stays, whatever its size.
 *
 * <p>One thread at a time adds, and that wakes every {@link Tailer}. Each of them reads on at its
 * own pace from its own position, and holds up neither the thread that adds nor another tailer.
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

  private final EventTime time;
  private final long mostBytes;
  private final Set<Tailer> tailers = ConcurrentHashMap.newKeySet();
  private final Map<String, Place> places = new ConcurrentHashMap<>();
  private final AtomicReference<EventBatch> latest = new AtomicReference<>();

  /** Only who adds uses what follows. */
  private final Deque<EventBatch> batches = new ArrayDeque<>();

  private long bytes;

  /**
   * Creates an empty one.
   *
   * @param time the time that tailers wait by
   * @param mostBytes about what the batches held may take
   */
  EventBuffer(EventTime time, long mostBytes) {
    this.time = time;
    this.mostBytes = mostBytes;
  }

  /**
   * Adds a tailer, which is woken by what is added from now on.
   *
   * @param closed runs when it is closed, and is no longer a tailer
   */
  Tailer tailer(Runnable closed) {
    Tailer tailer = new Tailer(closed);
    tailers.add(tailer);
    // Only now: what is added in between either counts as seen or wakes it.
    tailer.seen = latest.get();
    return tailer;
  }

  /** Whether anybody reads this. */
  boolean hasTailers() {
    return !tailers.isEmpty();
  }

  /**
   * Adds what comes next, and wakes every tailer.
   *
   * @param batch starts where the newest one ends; if events were missed before it, all that is
   *     there is forgotten
   */
  void add(EventBatch batch) {
    if (batch.truncated()) {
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
    tailers.forEach(Tailer::wake);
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
   * One stream's place at the buffer. The stream keeps its position itself; the tailer knows only
   * whether something has been added since it last read. Its stream alone reads and waits.
   */
  final class Tailer implements AutoCloseable {

    private final Semaphore woken = new Semaphore(0);
    private final Runnable closed;

    /** The newest batch when it last read. */
    private EventBatch seen;

    private Tailer(Runnable closed) {
      this.closed = closed;
    }

    /**
     * Reads on after a position that is at the log's end as far as the stream knows. If nothing has
     * been added since the last read, it first waits until something is, or until it is woken.
     *
     * @param earliest gives the earliest append time of an event that may be read here
     * @param atMost the longest wait
     * @return what comes next, which is nothing if nothing was added; empty if the store has to be
     *     asked
     */
    Optional<EventRead> read(String after, Supplier<Instant> earliest, Duration atMost)
        throws InterruptedException {
      if (latest() == seen) {
        time.await(this, atMost);
      }
      return latest() == seen
          ? Optional.of(new EventRead(List.of(), after, false, true))
          : readNow(after, earliest.get());
    }

    /**
     * Reads on after a position without waiting, as {@link EventStore#read} does: at most to the
     * end of a batch.
     *
     * @param earliest the earliest append time of an event that may be read here
     * @return what comes next; empty if the position is not here, or an event of the batch that
     *     comes next is too old
     */
    Optional<EventRead> readNow(String after, Instant earliest) {
      // Before it reads, so that what is added meanwhile is news.
      seen = latest();
      return readOn(after, earliest);
    }

    private Optional<EventRead> readOn(String after, Instant earliest) {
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

    /**
     * Waits until it is woken. All wakes since the last wait count as one.
     *
     * @param atMost the longest wait
     * @return false if the time passed first
     */
    boolean await(Duration atMost) throws InterruptedException {
      boolean called = woken.tryAcquire(atMost.toNanos(), TimeUnit.NANOSECONDS);
      woken.drainPermits();
      return called;
    }

    /** Wakes it, also with nothing new; callable from any thread. */
    void wake() {
      woken.release();
    }

    /** Returns the newest batch; null until there is one. */
    EventBatch latest() {
      return latest.get();
    }

    @Override
    public void close() {
      tailers.remove(this);
      closed.run();
    }
  }
}
