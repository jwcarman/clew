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
 * on how many streams there are.
 *
 * <p>The call fails for all events if it fails for one. Each tail then reads for itself, and one
 * that fails is not asked for again until it has succeeded, so that it does not hold up the others.
 */
public final class EventWatch {

  private static final Logger LOG = LoggerFactory.getLogger(EventWatch.class);

  private final EventStore store;
  private final Duration interval;
  private final EventTimer timer;

  /** Guards the two fields that follow. */
  private final ReentrantLock lock = new ReentrantLock();

  private final Map<String, EventTail> tails = new HashMap<>();

  /** Whether a check runs or is due. */
  private boolean checking;

  /** Whether the last check failed; only the check uses it. */
  private volatile boolean failing;

  /**
   * Creates a watch, which does nothing until a stream opens. The store is called on threads that
   * have the context class loader of the calling one.
   *
   * @param store holds the events
   * @param interval the time from the end of one check to the next
   */
  public EventWatch(EventStore store, Duration interval) {
    this(store, interval, EventTimer.onVirtualThreads());
  }

  EventWatch(EventStore store, Duration interval, EventTimer timer) {
    this.store = Objects.requireNonNull(store, "store");
    this.interval = Objects.requireNonNull(interval, "interval");
    this.timer = Objects.requireNonNull(timer, "timer");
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
      EventTail tail =
          tails.computeIfAbsent(name, key -> new EventTail(key, store, timer, this::close));
      Listener listener = tail.listen();
      if (!checking) {
        checking = true;
        timer.after(Duration.ZERO, this::check);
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
      if (tail.remove(listener)) {
        // Not the tail that a later stream has opened, if this listener is closed twice.
        tails.remove(tail.name(), tail);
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
      timer.after(interval, this::check);
    }
  }

  /** The tails that have a listener; without one, the checks end. */
  private List<EventTail> watched() {
    lock.lock();
    try {
      checking = !tails.isEmpty();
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
    try {
      heads = store.heads(idle.stream().map(EventTail::name).toList());
    } catch (RuntimeException e) {
      failed(e);
      idle.forEach(EventTail::checkAlone);
      return;
    }
    if (failing) {
      failing = false;
      LOG.info("Checking for new events works again");
    }
    idle.forEach(tail -> tail.check(heads.get(tail.name())));
  }

  private void failed(RuntimeException e) {
    LOG.debug("Checking for new events failed", e);
    if (!failing) {
      failing = true;
      LOG.warn(
          "Checking for new events failed ({}); each event is checked by itself",
          e.getClass().getName());
    }
  }
}
