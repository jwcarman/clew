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

package org.jwcarman.clew.autoconfigure.observation;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.jwcarman.clew.engine.event.StreamEnd;
import org.jwcarman.clew.engine.event.StreamListener;
import org.jwcarman.clew.engine.observe.DefaultClewRequestObservationConvention;

/**
 * Counts this node's event streams, by event: how many are open, how many events were sent, and how
 * long each stream lasted and why it ended. The request that opens a stream is observed only until
 * then, so no meter of requests counts the time after.
 */
final class EventStreamMeters implements StreamListener {

  static final String STREAMS = "clew.event.streams";
  static final String PUSHED = "clew.event.pushed";
  static final String DURATION = "clew.event.stream.duration";

  private static final String EVENT = DefaultClewRequestObservationConvention.EVENT_NAME;
  private static final String END = "clew.event.stream.end";

  private final MeterRegistry meters;

  /** The open streams of each event that has had one; the gauges read it. */
  private final Map<String, AtomicInteger> open = new ConcurrentHashMap<>();

  /** The counter of each event that has been sent, so that it is looked up only once. */
  private final Map<String, Counter> counters = new ConcurrentHashMap<>();

  EventStreamMeters(MeterRegistry meters) {
    this.meters = meters;
  }

  @Override
  public void opened(String event) {
    open.computeIfAbsent(event, this::gauged).incrementAndGet();
  }

  private AtomicInteger gauged(String event) {
    AtomicInteger count = new AtomicInteger();
    Gauge.builder(STREAMS, count, AtomicInteger::get)
        .description("The event streams that are open")
        .tag(EVENT, event)
        .register(meters);
    return count;
  }

  @Override
  public void pushed(String event) {
    counters.computeIfAbsent(event, this::counted).increment();
  }

  private Counter counted(String event) {
    return Counter.builder(PUSHED)
        .description("The events sent on streams")
        .tag(EVENT, event)
        .register(meters);
  }

  @Override
  public void ended(String event, StreamEnd end, Duration lasted) {
    open.get(event).decrementAndGet();
    Timer.builder(DURATION)
        .description("How long event streams stayed open")
        .tag(EVENT, event)
        .tag(END, end.name().toLowerCase(Locale.ROOT))
        .register(meters)
        .record(lasted);
  }
}
