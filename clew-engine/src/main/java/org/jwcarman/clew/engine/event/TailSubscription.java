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
 * The store's hints of new events for one {@link EventTail}. The store may have to wait for its
 * backend, so it is asked on a thread of the timer. When it fails, it is asked again after 1
 * second, doubling to 5 minutes: without hints, events wait for the next check and no longer.
 */
final class TailSubscription {

  private static final Logger LOG = LoggerFactory.getLogger(TailSubscription.class);

  private static final EventSubscription CLOSED = () -> {};

  private final String name;
  private final EventStore store;
  private final EventTimer timer;
  private final Runnable onAppend;

  /** What the store has started; null until it has, and {@link #CLOSED} in the end. */
  private final AtomicReference<EventSubscription> started = new AtomicReference<>();

  /** Only the thread that subscribes uses what follows; there is one at a time. */
  private final RetryDelay retry = RetryDelay.ofHints();

  private boolean failing;

  /**
   * Creates a subscription that is not open yet.
   *
   * @param name the event name
   * @param store gives the hints
   * @param timer runs the calls to the store
   * @param onAppend runs at each hint
   */
  TailSubscription(String name, EventStore store, EventTimer timer, Runnable onAppend) {
    this.name = name;
    this.store = store;
    this.timer = timer;
    this.onAppend = onAppend;
  }

  /** Subscribes soon; called once. */
  void open() {
    timer.after(Duration.ZERO, this::subscribe);
  }

  /** Ends the subscription soon, also one that is still being made. */
  void close() {
    EventSubscription open = started.getAndSet(CLOSED);
    if (open != null) {
      timer.after(Duration.ZERO, () -> end(open));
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
    if (failing) {
      failing = false;
      LOG.info("Event '{}': the store tells of new events again", name);
    }
    if (!started.compareAndSet(null, made)) {
      end(made);
    }
  }

  private void failed(RuntimeException e) {
    LOG.debug("Event '{}': the store cannot tell of new events", name, e);
    if (!failing) {
      failing = true;
      LOG.warn(
          "Event '{}': the store cannot tell of new events ({}); until it can, they wait for the"
              + " next check",
          name,
          e.getClass().getName());
    }
    timer.after(retry.afterFailure(), this::subscribe);
  }

  private void end(EventSubscription open) {
    try {
      open.close();
    } catch (RuntimeException e) {
      LOG.debug("Event '{}': a subscription could not be closed", name, e);
    }
  }
}
