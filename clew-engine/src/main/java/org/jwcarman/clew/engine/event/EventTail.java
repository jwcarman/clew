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
import java.util.List;
import java.util.Optional;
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
 * {@link EventWatch} finds that the head has moved, or the store gives a hint, the tail reads what
 * is new on a thread of its own, keeps it in an {@link EventBuffer}, and wakes its listeners. It
 * makes one read at a time: all hints that come during one are answered by one more. Hints cause no
 * more than one read every 50 ms: the first reads at once, and those that follow it wait together.
 *
 * <p>It starts at the first head it learns, with an empty batch there, so that a stream that has
 * read as far has nothing to do and any other reads the store.
 *
 * <p>When the store fails, the tail tells its listeners once, and tries again after 1 second,
 * doubling to 30, until it succeeds or nobody listens. A hint does not shorten that wait.
 */
final class EventTail {

  /** The most events of a batch. */
  private static final int BATCH = 500;

  /** The least time from the beginning of a read to that of the next that only hints ask for. */
  private static final Duration HINTS_APART = Duration.ofMillis(50);

  private static final Logger LOG = LoggerFactory.getLogger(EventTail.class);

  private final String name;
  private final EventStore store;
  private final EventTimer timer;
  private final Consumer<Listener> closing;
  private final TailSubscription hints;
  private final Duration recent;
  private final Set<Listener> listeners = ConcurrentHashMap.newKeySet();

  private final EventBuffer buffer;
  private volatile boolean failing;

  /** When the log was last asked and had nothing after what has been read; null before that. */
  private volatile Long atEnd;

  /** Set by a hint, and cleared when a read begins that will find what it is about. */
  private final AtomicBoolean hinted = new AtomicBoolean();

  /** Set while hints wait for {@link #HINTS_APART} to be over. The tail is not busy meanwhile. */
  private final AtomicBoolean waiting = new AtomicBoolean();

  /** When the last read of the log began; null before the first. */
  private volatile Long began;

  /** Set while a read runs or waits to be tried again. Only who has set it uses what follows. */
  private final AtomicBoolean busy = new AtomicBoolean();

  /** Where the next batch starts; null until the first head is known. */
  private String position;

  /** The head up to which the log has been read. */
  private String seen;

  /** When the store was last asked for the log. */
  private long asked;

  private final RetryDelay retry = new RetryDelay();

  /**
   * Creates a tail that has no position yet.
   *
   * @param name the event name
   * @param store holds the log
   * @param timer runs the reads
   * @param buffer keeps what is read
   * @param recent for how long it holds that the tail has come to the log's end
   * @param closing gets each listener that closes, to {@link #remove} it
   */
  EventTail(
      String name,
      EventStore store,
      EventTimer timer,
      EventBuffer buffer,
      Duration recent,
      Consumer<Listener> closing) {
    this.name = name;
    this.store = store;
    this.timer = timer;
    this.buffer = buffer;
    this.recent = recent;
    this.closing = closing;
    this.hints = new TailSubscription(name, store, timer, this::hint);
  }

  /** Asks the store for its hints; called once, when the tail has its first listener. */
  void open() {
    hints.open();
  }

  /** Ends the store's hints; called when the last listener has gone. */
  void close() {
    hints.close();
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

  /**
   * Takes the log's head, and reads the log if the head is news.
   *
   * @param head null if it is not known, as when the check of all heads has failed: the tail then
   *     reads by itself
   * @param asOf when the store was asked for the head
   */
  void check(String head, long asOf) {
    if (busy.getAndSet(true)) {
      return;
    }
    boolean reading = false;
    try {
      if (head == null || isNews(head)) {
        timer.after(Duration.ZERO, () -> read(head));
        reading = true;
      } else {
        if (position == null) {
          startAt(head);
        }
        reachedEnd(asOf);
      }
    } finally {
      if (!reading) {
        done();
      }
    }
  }

  /** Reads the log soon, since the store says that it has gone on; callable from any thread. */
  private void hint() {
    hinted.set(true);
    readIfHinted();
  }

  /**
   * Reads for the hints that no read has answered, now or when the last read is long enough ago. If
   * the tail is busy, {@link #done} calls this again.
   */
  private void readIfHinted() {
    if (!hinted.get() || listeners.isEmpty() || busy.get()) {
      return;
    }
    Duration left = untilHintsMayRead();
    if (left.isPositive()) {
      if (!waiting.getAndSet(true)) {
        timer.after(left, this::waited);
      }
    } else if (!busy.getAndSet(true)) {
      timer.after(Duration.ZERO, () -> read(null));
    }
  }

  private void waited() {
    // First, so that a hint that comes now either waits anew or is seen here.
    waiting.set(false);
    readIfHinted();
  }

  private Duration untilHintsMayRead() {
    Long last = began;
    return last == null ? Duration.ZERO : HINTS_APART.minusNanos(timer.nanos() - last);
  }

  /** Lets the next read begin, and begins it if a hint came too late for this one. */
  private void done() {
    busy.set(false);
    readIfHinted();
  }

  /**
   * Whether the log has gone on since it was last read. The head may be past the last event, as
   * when a Kafka topic ends with a record that is none.
   */
  private boolean isNews(String head) {
    return position != null && !head.equals(position) && !head.equals(seen);
  }

  private void read(String head) {
    boolean again = false;
    hinted.set(false);
    try {
      if (listeners.isEmpty()) {
        return;
      }
      boolean end = true;
      if (position == null) {
        asked = timer.nanos();
        startAt(store.head(name));
      } else {
        began = timer.nanos();
        end = readOn(head);
      }
      succeeded();
      if (end) {
        reachedEnd(asked);
      }
    } catch (RuntimeException e) {
      again = true;
      failed(e);
    } finally {
      if (!again) {
        done();
      }
    }
    if (again) {
      timer.after(retry.afterFailure(), () -> read(head));
    }
  }

  private void startAt(String head) {
    position = head;
    publish(new EventBatch(head, List.of(), head, false));
  }

  /**
   * Reads until the log ends. A read may find nothing and not know that the log has ended, as when
   * its backend times out; the head then stays news for the next check.
   *
   * @return whether the log ended there
   */
  private boolean readOn(String head) {
    EventRead read;
    do {
      String from = position;
      asked = timer.nanos();
      read = store.read(name, from, null, BATCH);
      position = read.next();
      // Also when it found no events but missed some, or passed over records that are none: the
      // next batch starts after them, and would not go on from where the streams are.
      if (read.truncated() || !position.equals(from)) {
        publish(new EventBatch(from, read.events(), read.next(), read.truncated()));
      }
    } while (!read.endOfLog() && !read.events().isEmpty() && !listeners.isEmpty());
    if (read.endOfLog()) {
      seen = head;
    }
    return read.endOfLog();
  }

  /** Notes that the log had nothing more at a time, and tells who waits to know its end. */
  private void reachedEnd(long asOf) {
    boolean known = isAtEnd();
    atEnd = asOf;
    if (!known) {
      listeners.forEach(Listener::wake);
    }
  }

  private boolean isAtEnd() {
    Long last = atEnd;
    return last != null
        && !failing
        && Duration.ofNanos(timer.nanos() - last).compareTo(recent) <= 0;
  }

  private void publish(EventBatch batch) {
    buffer.add(batch);
    listeners.forEach(Listener::wake);
  }

  private void succeeded() {
    retry.reset();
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
   * One stream's place at the tail. It is woken when there is a new batch, at the first failure,
   * and when the tail has come to the log's end again.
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
      return buffer.latest();
    }

    /**
     * Returns the position at the log's end; empty if the tail fails, or has not found the log to
     * end there lately, as when a check hangs.
     */
    Optional<String> end() {
      return isAtEnd() ? Optional.of(buffer.latest().next()) : Optional.empty();
    }

    /**
     * Reads on after a position from memory, as {@link EventStore#read} does from the store.
     *
     * @param earliest the earliest append time of an event that may be read from memory
     * @return what comes next; empty if the store has to be asked
     */
    Optional<EventRead> readOn(String after, Instant earliest) {
      return buffer.readOn(after, earliest);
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
