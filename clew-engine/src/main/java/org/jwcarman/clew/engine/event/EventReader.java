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
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Reads the end of one event's log, once for all the streams of this node that follow it, and adds
 * what is new to an {@link EventBuffer}, which wakes them. It has a thread of its own, which reads
 * at every interval, whether there is something new or not, and sooner when the store gives a hint.
 * A {@link Throttle} keeps it from reading too often.
 *
 * <p>It starts at the log's head, with an empty batch there, so that a stream that has read as far
 * has nothing to do and any other reads the store.
 *
 * <p>When the store fails, the reader logs that once, and tries again after 1 second, doubling to
 * 30, until it succeeds or nobody listens. A hint does not shorten that wait. The streams are not
 * told: they go on where they are once there is something new.
 */
final class EventReader {

  /** The most events of a batch. */
  private static final int BATCH = 500;

  private static final Logger LOG = LoggerFactory.getLogger(EventReader.class);

  private final String name;
  private final EventStore store;
  private final EventTime time;
  private final HintSubscription hints;

  private final EventBuffer buffer;
  private final Outage outage = new Outage();
  private final Throttle reads;

  /** Where the next batch starts; null until the head is known. Only a read uses it. */
  private String position;

  /**
   * Creates a reader that has no position yet.
   *
   * @param name the event name
   * @param store holds the log
   * @param time runs the reads
   * @param readsApart the least time from the start of one read of the log to that of the next
   * @param interval the longest wait from one read to the next
   * @param buffer keeps what is read
   */
  EventReader(
      String name,
      EventStore store,
      EventTime time,
      Duration readsApart,
      Duration interval,
      EventBuffer buffer) {
    this.name = name;
    this.store = store;
    this.time = time;
    this.buffer = buffer;
    this.reads = new Throttle("clew-event-reader-" + name, time, readsApart, interval, this::read);
    this.hints = new HintSubscription(name, store, time, reads::request);
  }

  /** Starts to read, and asks the store for its hints; called once, for the first tailer. */
  void open() {
    reads.request();
    reads.open();
    hints.open();
  }

  /** Ends the reads and the store's hints; called when the last tailer has gone. */
  void close() {
    reads.close();
    hints.close();
  }

  String name() {
    return name;
  }

  /** Returns what takes the events. */
  EventBuffer buffer() {
    return buffer;
  }

  private void read() {
    try {
      if (position == null) {
        start();
      } else {
        readOn();
      }
      succeeded();
    } catch (RuntimeException e) {
      failed(e);
      tryAgain();
    }
  }

  private void start() {
    position = store.head(name);
    buffer.add(new EventBatch(position, List.of(), position, false));
  }

  /** Reads until the log ends. */
  private void readOn() {
    EventRead read;
    do {
      String from = position;
      read = store.read(name, from, null, BATCH);
      position = read.next();
      // Also when it found no events but missed some, or passed over records that are none: the
      // next batch starts after them, and would not go on from where the streams are.
      if (read.truncated() || !position.equals(from)) {
        buffer.add(new EventBatch(from, read.events(), read.next(), read.truncated()));
      }
    } while (!read.endOfLog() && !read.events().isEmpty() && buffer.hasTailers());
  }

  private void succeeded() {
    if (outage.isOver()) {
      LOG.info("Event '{}': new events can be read again", name);
    }
  }

  private void failed(RuntimeException e) {
    LOG.debug("Event '{}': reading new events for its streams failed", name, e);
    if (outage.begins()) {
      LOG.warn(
          "Event '{}': reading new events for its streams failed ({}); clew tries again until it"
              + " succeeds",
          name,
          e.getClass().getName());
    }
  }

  /** Has the log read again after the outage's delay, in which the reader sleeps. */
  private void tryAgain() {
    try {
      time.sleep(outage.delay());
    } catch (InterruptedException _) {
      // Ends the reader, at its next wait.
      Thread.currentThread().interrupt();
    }
    reads.request();
  }
}
