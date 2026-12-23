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
package org.jwcarman.clew.autoconfigure.events;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.jwcarman.clew.engine.event.EventCatalog;
import org.jwcarman.clew.engine.event.EventDeclaration;
import org.jwcarman.clew.engine.event.EventStore;
import org.jwcarman.clew.engine.event.EventType;
import org.jwcarman.clew.engine.observe.ClewObservations;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.SmartLifecycle;

/**
 * Drops the stored events older than their retention, at every interval while the context runs, on
 * one virtual thread. Without an event clew stores, it does not run. Every node may trim, as a trim
 * done twice does no harm.
 *
 * <p>It stops before phase 0, in which a store's backend may stop. A trim in progress then ends by
 * itself.
 */
final class EventTrimmer implements SmartLifecycle {

  private static final Logger LOG = LoggerFactory.getLogger(EventTrimmer.class);

  private final ObjectProvider<EventCatalog> catalog;
  private final EventStore store;
  private final Clock clock;
  private final Duration interval;
  private final ClewObservations observations;

  /** Ends the running thread; holds null while none runs. */
  private final AtomicReference<CountDownLatch> stopped = new AtomicReference<>();

  /**
   * Creates the trimmer.
   *
   * @param catalog the events, asked for as the context starts, when all singletons exist
   * @param store holds the events
   * @param clock gives the time a retention counts back from
   * @param interval the time between two rounds, and before the first
   * @param observations gets each trim
   */
  EventTrimmer(
      ObjectProvider<EventCatalog> catalog,
      EventStore store,
      Clock clock,
      Duration interval,
      ClewObservations observations) {
    this.catalog = catalog;
    this.store = store;
    this.clock = clock;
    this.interval = interval;
    this.observations = observations;
  }

  @Override
  public void start() {
    List<EventDeclaration> hosted =
        catalog.getObject().all().stream()
            .filter(EventType::hosted)
            .map(EventType::declaration)
            .toList();
    if (!hosted.isEmpty()) {
      CountDownLatch stop = new CountDownLatch(1);
      stopped.set(stop);
      Thread.ofVirtual().name("clew-event-trim").start(() -> run(hosted, stop));
    }
  }

  @Override
  public void stop() {
    CountDownLatch stop = stopped.getAndSet(null);
    if (stop != null) {
      stop.countDown();
    }
  }

  @Override
  public boolean isRunning() {
    return stopped.get() != null;
  }

  @Override
  public int getPhase() {
    return DEFAULT_PHASE - 4096;
  }

  private void run(List<EventDeclaration> hosted, CountDownLatch stop) {
    try {
      while (!stop.await(interval.toMillis(), TimeUnit.MILLISECONDS)) {
        hosted.forEach(this::trim);
      }
    } catch (InterruptedException _) {
      Thread.currentThread().interrupt();
    }
  }

  private void trim(EventDeclaration event) {
    try {
      observations.observeEventTrim(
          event.name(), () -> store.trim(event.name(), clock.instant().minus(event.retention())));
    } catch (RuntimeException e) {
      LOG.warn(
          "Event '{}': trimming its old events failed ({}); clew tries again in {}",
          event.name(),
          e.getClass().getName(),
          interval);
      LOG.debug("Event '{}': trimming its old events failed", event.name(), e);
    }
  }
}
