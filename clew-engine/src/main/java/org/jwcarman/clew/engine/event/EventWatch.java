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
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;
import org.jwcarman.clew.engine.event.EventTail.Listener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Finds out for a node which of its events have something new. While a stream is open, it asks the
 * store at every interval for the heads of all the events that have one, in one call, and has the
 * {@link EventTail} of each event whose head has moved read on. So the store's load does not depend
 * on how many streams there are. A store that tells of new events has a tail read at once, without
 * a check; the checks go on, since a store may fail to tell.
 *
 * <p>The call fails for all events if it fails for one. Each tail then reads for itself, and one
 * that fails is not asked for again until it has succeeded, so that it does not hold up the others.
 *
 * <p>A call that never returns ends the checks, since only one runs at a time. Another thread sees
 * that and logs it.
 */
public final class EventWatch {

  private static final Logger LOG = LoggerFactory.getLogger(EventWatch.class);

  /** A check takes long when it takes this many intervals, and {@link #AT_LEAST}. */
  private static final int MANY = 10;

  /** For how many intervals it holds that a log has nothing new: each check confirms it. */
  private static final int RECENT = 2;

  private static final Duration AT_LEAST = Duration.ofSeconds(10);

  private final EventStore store;
  private final Duration interval;
  private final long bufferBytes;
  private final Duration tooLong;
  private final EventTime time;

  /** Guards the four fields that follow. */
  private final ReentrantLock lock = new ReentrantLock();

  private final Map<String, EventTail> tails = new HashMap<>();

  /** Whether a check runs or is due. */
  private boolean checking;

  /** How many checks have begun or become due. */
  private long checks;

  /** Whether a thread looks after the checks. */
  private boolean guarded;

  /** Whether the check that runs has been logged as taking too long. */
  private volatile boolean hanging;

  /** Only the check uses it, which does not wait longer when it fails. */
  private final Outage outage = new Outage();

  /**
   * Creates a watch, which does nothing until a stream opens. The store is called on threads that
   * have the context class loader of the calling one.
   *
   * @param store holds the events
   * @param interval the time from the end of one check to the next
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
    Duration many = interval.multipliedBy(MANY);
    this.bufferBytes = bufferBytes;
    this.tooLong = many.compareTo(AT_LEAST) < 0 ? AT_LEAST : many;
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
   * @return the listener, which the stream closes when it ends
   */
  Listener open(String name) {
    lock.lock();
    try {
      EventTail tail = tails.get(name);
      boolean first = tail == null;
      if (first) {
        tail =
            new EventTail(
                name,
                store,
                time,
                new EventBuffer(bufferBytes),
                interval.multipliedBy(RECENT),
                this::close);
        tails.put(name, tail);
      }
      Listener listener = tail.listen();
      if (first) {
        tail.open();
      }
      if (!checking) {
        checking = true;
        checks++;
        time.after(Duration.ZERO, this::check);
      }
      if (!guarded) {
        guarded = true;
        lookAgain(checks);
      }
      return listener;
    } finally {
      lock.unlock();
    }
  }

  private void close(Listener listener) {
    lock.lock();
    try {
      EventTail tail = listener.tail();
      // Not the tail that a later stream has opened, if this listener is closed twice.
      if (tail.remove(listener) && tails.remove(tail.name(), tail)) {
        tail.close();
      }
    } finally {
      lock.unlock();
    }
  }

  private void check() {
    List<EventTail> watched = watched();
    if (watched.isEmpty()) {
      return;
    }
    try {
      check(watched.stream().filter(tail -> !tail.isBusy()).toList());
    } finally {
      if (hanging) {
        hanging = false;
        LOG.info("The check for new events that took so long is over");
      }
      time.after(interval, this::check);
    }
  }

  /** The tails that have a listener; without one, the checks end. */
  private List<EventTail> watched() {
    lock.lock();
    try {
      checking = !tails.isEmpty();
      checks++;
      return List.copyOf(tails.values());
    } finally {
      lock.unlock();
    }
  }

  private void check(List<EventTail> idle) {
    if (idle.isEmpty()) {
      return;
    }
    Map<String, String> heads;
    long asOf = time.nanos();
    try {
      // Copied, so that whatever is wrong with the store's map comes to light here.
      heads = new HashMap<>(store.heads(idle.stream().map(EventTail::name).toList()));
    } catch (RuntimeException e) {
      failed(e);
      idle.forEach(tail -> tail.check(null, asOf));
      return;
    }
    if (outage.isOver()) {
      LOG.info("Checking for new events works again");
    }
    idle.forEach(tail -> tail.check(heads.get(tail.name()), asOf));
  }

  private void lookAgain(long seen) {
    time.after(tooLong, () -> look(seen));
  }

  /** Logs a check that has run since the last look, for as long as there are checks. */
  private void look(long seen) {
    long now;
    lock.lock();
    try {
      guarded = checking;
      if (!checking) {
        return;
      }
      now = checks;
    } finally {
      lock.unlock();
    }
    if (now == seen && !hanging) {
      hanging = true;
      LOG.warn(
          "The check for new events has taken more than {} seconds; until the store answers, only a"
              + " store that tells of new events delivers any on this node",
          tooLong.toSeconds());
    }
    lookAgain(now);
  }

  private void failed(RuntimeException e) {
    LOG.debug("Checking for new events failed", e);
    if (outage.begins()) {
      LOG.warn(
          "Checking for new events failed ({}); each event is checked by itself",
          e.getClass().getName());
    }
  }
}
