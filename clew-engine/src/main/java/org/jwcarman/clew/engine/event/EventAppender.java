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

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jwcarman.clew.api.event.ClewEventOccurrence;
import org.jwcarman.clew.engine.internal.NonFiniteNumber;
import org.jwcarman.clew.engine.observe.ClewObservations;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Turns what an application publishes into stored events. The two steps are apart, so that an
 * integration can collect a transaction's events and append them in one batch.
 *
 * <p>An event's type is found by the payload's exact class: payloads are records, which have no
 * subclasses.
 */
public final class EventAppender {

  private final Map<Class<?>, EventType> byPayload;
  private final EventStore store;
  private final ObjectMapper binding;
  private final Clock clock;
  private final UuidV7 ids;
  private final ClewObservations observations;

  /**
   * Creates an appender.
   *
   * @param catalog the events the server offers
   * @param store where the hosted ones are kept
   * @param binding the application's mapper, which writes the payloads
   * @param clock gives the time of an event published without one, and of the ids clew assigns
   * @param observations gets each write to the store
   * @throws IllegalStateException if two events have the same payload type
   */
  public EventAppender(
      EventCatalog catalog,
      EventStore store,
      ObjectMapper binding,
      Clock clock,
      ClewObservations observations) {
    this.byPayload =
        catalog.all().stream()
            .collect(
                Collectors.toUnmodifiableMap(
                    type -> type.declaration().payloadType(),
                    Function.identity(),
                    EventAppender::refuseSamePayload));
    this.store = Objects.requireNonNull(store, "store");
    this.binding = Objects.requireNonNull(binding, "binding");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.ids = new UuidV7(clock, new SecureRandom());
    this.observations = Objects.requireNonNull(observations, "observations");
  }

  /**
   * Returns the event to append for a published object, its payload already written as JSON. An id
   * or time the publisher did not give is assigned: a version 7 UUID, and the clock's time.
   *
   * <p>The time is cut to the millisecond. That is what every {@link EventStore} keeps, so clients
   * see the same timestamp whichever store holds the event.
   *
   * @param published a payload, or a {@link ClewEventOccurrence} of one
   * @return the event, or empty if clew does not store events of the payload's type
   * @throws IllegalArgumentException if the mapper cannot write the payload as a JSON object,
   *     writes a number that is not finite, which would break the event's payload schema, or cannot
   *     read back what it wrote and write it again, so that no poll could return it. The message
   *     names the event and the type only; the cause's may quote the payload
   */
  public Optional<NewEvent> toNewEvent(Object published) {
    ClewEventOccurrence<?> occurrence =
        published instanceof ClewEventOccurrence<?> given
            ? given
            : ClewEventOccurrence.of(published);
    return hosted(occurrence.data().getClass())
        .map(type -> newEvent(type.declaration().name(), occurrence));
  }

  /**
   * Appends events in one call to the store, sorted by event name; those of one name keep their
   * order. A store may lock each name's log until the caller's transaction ends. Transactions that
   * take those locks in one order cannot deadlock, but only if each calls this once, with all its
   * events: a second call may lock a name that sorts before those the first one locked.
   *
   * @param events the events, in the order they were published; if empty, the store is not called
   */
  public void append(List<NewEvent> events) {
    if (events.isEmpty()) {
      return;
    }
    List<NewEvent> sorted = events.stream().sorted(Comparator.comparing(NewEvent::name)).toList();
    Map<String, Integer> counts = new TreeMap<>();
    sorted.forEach(event -> counts.merge(event.name(), 1, Integer::sum));
    observations.observeEventAppend(counts, () -> store.append(sorted));
  }

  /**
   * An {@link #append} for another thread, observed as part of what this thread is doing now.
   *
   * @param append calls this appender
   * @return what the other thread is to run
   */
  public Runnable underPublisher(Runnable append) {
    return observations.underCurrent(append);
  }

  /**
   * Returns whether {@link #append} {@linkplain EventStore#joinsTransactions joins} a transaction.
   */
  public boolean joinsTransactions() {
    return store.joinsTransactions();
  }

  /** Returns whether {@code type} is the payload of any event, stored by clew or from a source. */
  public boolean serves(Class<?> type) {
    return byPayload.containsKey(type);
  }

  private static EventType refuseSamePayload(EventType one, EventType other) {
    throw new IllegalStateException(
        ("Payload type %s is declared for both event '%s' and event '%s'; clew finds a published"
                + " payload's event by its type, so give each event a record of its own")
            .formatted(
                one.declaration().payloadType().getName(),
                one.declaration().name(),
                other.declaration().name()));
  }

  private Optional<EventType> hosted(Class<?> type) {
    return Optional.ofNullable(byPayload.get(type)).filter(EventType::hosted);
  }

  private NewEvent newEvent(String name, ClewEventOccurrence<?> occurrence) {
    String json = write(name, occurrence.data());
    requireDeliverable(name, occurrence.data().getClass(), json);
    String eventId = occurrence.eventId();
    Instant timestamp = occurrence.timestamp();
    return new NewEvent(
        name,
        eventId == null ? ids.next().toString() : eventId,
        (timestamp == null ? clock.instant() : timestamp).truncatedTo(ChronoUnit.MILLIS),
        json);
  }

  /** Does what a poll will do with {@code json}: reads it, and writes what it read. */
  private void requireDeliverable(String name, Class<?> type, String json) {
    RuntimeException failure = null;
    try {
      Object read = EventData.reader(binding, type).readValue(json);
      if (read != null) {
        write(name, read);
        return;
      }
    } catch (RuntimeException e) {
      failure = e;
    }
    throw new IllegalArgumentException(
        ("Event '%s': the application's JsonMapper cannot read back a payload of type %s and write"
                + " it again, as a poll does; make the record readable, and writable once read")
            .formatted(name, type.getName()),
        failure);
  }

  private String write(String name, Object payload) {
    try {
      ObjectNode tree = binding.valueToTree(payload);
      NonFiniteNumber.refuse(tree, "payload");
      return tree.toString();
    } catch (RuntimeException e) {
      // Not only Jackson's: a mapper may be set not to wrap what an accessor throws.
      throw new IllegalArgumentException(
          ("Event '%s': the application's JsonMapper cannot write a payload of type %s as a JSON"
                  + " object")
              .formatted(name, payload.getClass().getName()),
          e);
    }
  }
}
