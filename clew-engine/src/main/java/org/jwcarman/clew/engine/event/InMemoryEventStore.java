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
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.locks.ReentrantLock;
import org.jwcarman.clew.api.ClewBeta;

/**
 * An {@link EventStore} in this JVM's memory: each node has its own logs, and a restart empties
 * them. A position is {@code memory:<id>-<number>}, the first event's number being 1 and the id a
 * random one made once per store: a position from another node, from before a restart or from
 * another kind of store is never taken for one of this store's. A log holds a limited number of
 * events: one more evicts the oldest, which readers see as a trim.
 */
@ClewBeta
public final class InMemoryEventStore implements EventStore {

  private final String prefix = "memory:" + UUID.randomUUID().toString().substring(0, 8) + "-";
  private final Clock clock;
  private final int capacity;
  private final ConcurrentMap<String, EventLog> logs = new ConcurrentHashMap<>();

  /**
   * Creates an empty store.
   *
   * @param clock gives the append times
   * @param capacity the most events kept of one name, at least 1
   */
  public InMemoryEventStore(Clock clock, int capacity) {
    this.clock = Objects.requireNonNull(clock, "clock");
    if (capacity < 1) {
      throw new IllegalArgumentException("capacity must be at least 1, not " + capacity);
    }
    this.capacity = capacity;
  }

  @Override
  public void append(List<NewEvent> events) {
    events.forEach(event -> log(event.name()).append(event));
  }

  @Override
  public String head(String name) {
    return log(name).head();
  }

  @Override
  public EventRead read(String name, String after, Instant notBefore, int limit) {
    if (limit < 1) {
      throw new IllegalArgumentException("limit must be at least 1, not " + limit);
    }
    return log(name).read(after, notBefore, limit);
  }

  @Override
  public void trim(String name, Instant appendedBefore) {
    log(name).trim(appendedBefore);
  }

  private EventLog log(String name) {
    return logs.computeIfAbsent(name, key -> new EventLog());
  }

  /** The events of one name. Their numbers have no gaps, so they follow from the index. */
  private final class EventLog {

    private final ReentrantLock lock = new ReentrantLock();
    private final List<StoredEvent> events = new ArrayList<>();

    /** The number of the last event dropped, or 0. */
    private long dropped;

    private Instant lastAppended = Instant.MIN;

    void append(NewEvent event) {
      lock.lock();
      try {
        Instant now = clock.instant();
        lastAppended = now.isAfter(lastAppended) ? now : lastAppended;
        events.add(
            new StoredEvent(
                format(position(events.size()) + 1),
                event.eventId(),
                event.occurredAt(),
                lastAppended,
                event.json()));
        if (events.size() > capacity) {
          drop(1);
        }
      } finally {
        lock.unlock();
      }
    }

    String head() {
      lock.lock();
      try {
        return format(position(events.size()));
      } finally {
        lock.unlock();
      }
    }

    EventRead read(String position, Instant notBefore, int limit) {
      long after = parse(position);
      lock.lock();
      try {
        int size = events.size();
        if (after < 0 || after > position(size)) {
          return new EventRead(List.of(), format(position(size)), true, true);
        }
        int start = (int) Math.max(0, after - dropped);
        if (notBefore != null) {
          start = Math.max(start, firstAppendedFrom(notBefore));
        }
        int end = start + Math.min(limit, size - start);
        return new EventRead(
            events.subList(start, end),
            format(position(end)),
            position(start) > after,
            end == size);
      } finally {
        lock.unlock();
      }
    }

    private String format(long number) {
      return prefix + number;
    }

    /** The number of a position, or -1, which no log has, if this store did not make it. */
    private long parse(String position) {
      if (!position.startsWith(prefix)) {
        return -1;
      }
      try {
        return Long.parseLong(position.substring(prefix.length()));
      } catch (NumberFormatException _) {
        return -1;
      }
    }

    void trim(Instant appendedBefore) {
      lock.lock();
      try {
        drop(firstAppendedFrom(appendedBefore));
      } finally {
        lock.unlock();
      }
    }

    /**
     * The number of the position reached once the first {@code count} events held have been read.
     */
    private long position(int count) {
      return dropped + count;
    }

    private void drop(int count) {
      events.subList(0, count).clear();
      dropped += count;
    }

    /** The index of the first event appended at or after {@code time}, or the size if none was. */
    private int firstAppendedFrom(Instant time) {
      int low = 0;
      int high = events.size();
      while (low < high) {
        int middle = (low + high) >>> 1;
        if (events.get(middle).appendedAt().isBefore(time)) {
          low = middle + 1;
        } else {
          high = middle;
        }
      }
      return low;
    }
  }
}
