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
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The end of one event's log, read once for all the streams of this node that follow it. When the
 * {@link EventWatch} finds that the head has moved, the tail reads what is new on a thread of its
 * own, keeps the latest batch, and wakes its listeners.
 *
 * <p>It starts at the first head it learns, with an empty batch there, so that a stream that has
 * read as far has nothing to do and any other reads the store.
 *
 * <p>When the store fails, the tail tells its listeners once, and tries again after 1 second,
 * doubling to 30, until it succeeds or nobody listens.
 */
final class EventTail {

  /** The most events of a batch. */
  private static final int BATCH = 500;

  private static final Duration FIRST_RETRY = Duration.ofSeconds(1);
  private static final Duration LONGEST_RETRY = Duration.ofSeconds(30);

  private static final Logger LOG = LoggerFactory.getLogger(EventTail.class);

  private final String name;
  private final EventStore store;
  private final EventTimer timer;
  private final Consumer<Listener> closing;
  private final Set<Listener> listeners = ConcurrentHashMap.newKeySet();

  private volatile EventBatch latest;
  private volatile boolean failing;

  /** Set while a read runs or waits to be tried again. Only who has set it uses what follows. */
  private final AtomicBoolean busy = new AtomicBoolean();

  /** Where the next batch starts; null until the first head is known. */
  private String position;

  /** The head up to which the log has been read. */
  private String seen;

  private Duration retry = FIRST_RETRY;

  /**
   * Creates a tail that has no position yet.
   *
   * @param name the event name
   * @param store holds the log
   * @param timer runs the reads
   * @param closing gets each listener that closes, to {@link #remove} it
   */
  EventTail(String name, EventStore store, EventTimer timer, Consumer<Listener> closing) {
    this.name = name;
    this.store = store;
    this.timer = timer;
    this.closing = closing;
  }

  String name() {
    return name;
  }

  Listener listen() {
    Listener listener = new Listener();
    listeners.add(listener);
    return listener;
  }

  /** Drops a listener, and returns whether it was the last. */
  boolean remove(Listener listener) {
    listeners.remove(listener);
    return listeners.isEmpty();
  }

  /** Whether the tail is reading or waits to try again, so that a head is of no use to it. */
  boolean isBusy() {
    return busy.get();
  }

  /** Takes the log's head, and reads the log if the head is news. */
  void check(String head) {
    if (busy.getAndSet(true)) {
      return;
    }
    // The head may be past the last event, as when a Kafka topic ends with a record that is none.
    if (position != null && !head.equals(position) && !head.equals(seen)) {
      timer.after(Duration.ZERO, () -> read(head));
      return;
    }
    if (position == null) {
      startAt(head);
    }
    busy.set(false);
  }

  /** Reads the log without knowing its head, as when the check of all heads has failed. */
  void checkAlone() {
    if (!busy.getAndSet(true)) {
      timer.after(Duration.ZERO, () -> read(null));
    }
  }

  private void read(String head) {
    boolean again = false;
    try {
      if (listeners.isEmpty()) {
        return;
      }
      if (position == null) {
        startAt(store.head(name));
      } else {
        readOn(head);
      }
      succeeded();
    } catch (RuntimeException e) {
      again = true;
      failed(e);
    } finally {
      if (!again) {
        busy.set(false);
      }
    }
    if (again) {
      Duration delay = retry;
      Duration doubled = retry.multipliedBy(2);
      retry = doubled.compareTo(LONGEST_RETRY) > 0 ? LONGEST_RETRY : doubled;
      timer.after(delay, () -> read(head));
    }
  }

  private void startAt(String head) {
    position = head;
    publish(new EventBatch(head, List.of(), head, false));
  }

  /**
   * Reads until the log ends. A read may find nothing and not know that the log has ended, as when
   * its backend times out; the head then stays news for the next check.
   */
  private void readOn(String head) {
    EventRead read;
    do {
      String from = position;
      read = store.read(name, from, null, BATCH);
      position = read.next();
      // Also when it missed events and found none: a stream left at a position that the store has
      // lost would miss what is published next too.
      if (!read.events().isEmpty() || read.truncated()) {
        publish(new EventBatch(from, read.events(), read.next(), read.truncated()));
      }
    } while (!read.endOfLog() && !read.events().isEmpty() && !listeners.isEmpty());
    if (read.endOfLog()) {
      seen = head;
    }
  }

  private void publish(EventBatch batch) {
    latest = batch;
    listeners.forEach(Listener::wake);
  }

  private void succeeded() {
    retry = FIRST_RETRY;
    if (failing) {
      failing = false;
      LOG.info("Event '{}': new events can be read again", name);
    }
  }

  private void failed(RuntimeException e) {
    LOG.debug("Event '{}': reading new events for its streams failed", name, e);
    if (!failing) {
      failing = true;
      LOG.warn(
          "Event '{}': reading new events for its streams failed ({}); clew tries again until it"
              + " succeeds",
          name,
          e.getClass().getName());
      listeners.forEach(Listener::wake);
    }
  }

  /**
   * One stream's place at the tail. It is woken when there is a new batch, or the first failure.
   */
  final class Listener implements AutoCloseable {

    private final Semaphore woken = new Semaphore(0);

    private Listener() {}

    /**
     * Waits until the listener is woken. All wakes since the last wait count as one.
     *
     * @param atMost the longest wait
     * @return false if the time passed first
     */
    boolean await(Duration atMost) throws InterruptedException {
      boolean called = woken.tryAcquire(atMost.toNanos(), TimeUnit.NANOSECONDS);
      woken.drainPermits();
      return called;
    }

    /** Wakes the listener; callable from any thread. */
    void wake() {
      woken.release();
    }

    /** Returns the latest batch; null until the tail knows where the log ends. */
    EventBatch latest() {
      return latest;
    }

    /** Returns whether the tail's last read failed. */
    boolean failing() {
      return failing;
    }

    EventTail tail() {
      return EventTail.this;
    }

    @Override
    public void close() {
      closing.accept(this);
    }
  }
}
