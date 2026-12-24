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
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;
import org.jwcarman.clew.engine.event.EventBuffer.Tailer;

/**
 * Follows for a node the events that it has open streams of, with one {@link EventReader} for each
 * event name. So the store's load depends on how many events are streamed, not on how many streams
 * there are.
 */
public final class EventWatch {

  /** How far apart the reads of one log start at least, unless the interval is shorter. */
  private static final Duration READS_APART = Duration.ofMillis(50);

  private final EventStore store;
  private final Duration interval;
  private final Duration readsApart;
  private final long bufferBytes;
  private final EventTime time;

  /** Guards the field that follows. */
  private final ReentrantLock lock = new ReentrantLock();

  private final Map<String, EventReader> readers = new HashMap<>();

  /**
   * Creates a watch, which does nothing until a stream opens. The store is called on threads that
   * have the context class loader of the calling one.
   *
   * @param store holds the events
   * @param interval the longest wait from one read of an event's log to the next
   * @param bufferBytes about how much of each event's log is kept in memory while a stream is open;
   *     with 0 only what was read last
   * @param clock gives the time of day
   */
  public EventWatch(EventStore store, Duration interval, long bufferBytes, Clock clock) {
    this(store, interval, bufferBytes, EventTime.of(clock));
  }

  EventWatch(EventStore store, Duration interval, long bufferBytes, EventTime time) {
    this.store = Objects.requireNonNull(store, "store");
    this.interval = Objects.requireNonNull(interval, "interval");
    this.readsApart = interval.compareTo(READS_APART) < 0 ? interval : READS_APART;
    this.bufferBytes = bufferBytes;
    this.time = Objects.requireNonNull(time, "time");
  }

  /** Returns the time that the watch and its streams go by. */
  EventTime time() {
    return time;
  }

  /** Returns the store that is watched. */
  EventStore store() {
    return store;
  }

  /**
   * Starts to listen for an event's news. To miss nothing, a stream does this first, and then reads
   * the store from its own position until the log ends.
   *
   * @param name the event name
   * @return the tailer, which the stream closes when it ends
   */
  Tailer open(String name) {
    lock.lock();
    try {
      EventReader reader = readers.get(name);
      if (reader == null) {
        reader =
            new EventReader(
                name, store, time, readsApart, interval, new EventBuffer(time, bufferBytes));
        reader.open();
        readers.put(name, reader);
      }
      EventReader opened = reader;
      return opened.buffer().tailer(() -> closeIfUnused(opened));
    } finally {
      lock.unlock();
    }
  }

  private void closeIfUnused(EventReader reader) {
    lock.lock();
    try {
      // Not the reader that a later stream has opened, if a tailer is closed twice.
      if (!reader.buffer().hasTailers() && readers.remove(reader.name(), reader)) {
        reader.close();
      }
    } finally {
      lock.unlock();
    }
  }
}
