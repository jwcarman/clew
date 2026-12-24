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
import java.util.concurrent.atomic.AtomicReference;
import org.jwcarman.clew.engine.event.EventStore.EventSubscription;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The store's hints of new events for one {@link EventReader}. The store may have to wait for its
 * backend, so it is asked on a thread of its own. When it fails, it is asked again after 1 second,
 * doubling to 5 minutes: without hints, events wait for the next read at the interval and no
 * longer.
 */
final class HintSubscription {

  private static final Logger LOG = LoggerFactory.getLogger(HintSubscription.class);

  /**
   * Nothing waits for a subscription; and a store whose user may not subscribe fails for ever, and
   * its client may log each time.
   */
  private static final Duration LONGEST_DELAY = Duration.ofMinutes(5);

  private static final EventSubscription CLOSED = () -> {};

  private final String name;
  private final String thread;
  private final EventStore store;
  private final EventTime time;
  private final Runnable onAppend;

  /** What the store has started; null until it has, and {@link #CLOSED} in the end. */
  private final AtomicReference<EventSubscription> started = new AtomicReference<>();

  /** Only the thread that subscribes uses what follows; there is one at a time. */
  private final Outage outage = new Outage(LONGEST_DELAY);

  /**
   * Creates a subscription that is not open yet.
   *
   * @param name the event name
   * @param store gives the hints
   * @param time runs the calls to the store
   * @param onAppend runs at each hint
   */
  HintSubscription(String name, EventStore store, EventTime time, Runnable onAppend) {
    this.name = name;
    this.thread = "clew-event-hints-" + name;
    this.store = store;
    this.time = time;
    this.onAppend = onAppend;
  }

  /** Subscribes soon; called once. */
  void open() {
    time.after(thread, Duration.ZERO, this::subscribe);
  }

  /** Ends the subscription soon, also one that is still being made. */
  void close() {
    EventSubscription open = started.getAndSet(CLOSED);
    if (open != null) {
      time.after(thread, Duration.ZERO, () -> end(open));
    }
  }

  private void subscribe() {
    if (started.get() != null) {
      return;
    }
    EventSubscription made;
    try {
      made = store.subscribe(name, onAppend);
    } catch (RuntimeException e) {
      failed(e);
      return;
    }
    if (outage.isOver()) {
      LOG.info("Event '{}': the store tells of new events again", name);
    }
    if (!started.compareAndSet(null, made)) {
      end(made);
    }
  }

  private void failed(RuntimeException e) {
    LOG.debug("Event '{}': the store cannot tell of new events", name, e);
    if (outage.begins()) {
      LOG.warn(
          "Event '{}': the store cannot tell of new events ({}); until it can, they wait for the"
              + " next read",
          name,
          e.getClass().getName());
    }
    time.after(thread, outage.delay(), this::subscribe);
  }

  private void end(EventSubscription open) {
    try {
      open.close();
    } catch (RuntimeException e) {
      LOG.debug("Event '{}': a subscription could not be closed", name, e);
    }
  }
}
