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

import java.util.Objects;
import java.util.Optional;
import org.jwcarman.clew.api.event.ClewEventContext;
import org.jwcarman.clew.engine.LogSafe;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.model.event.EventOccurrence;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

/**
 * Decides which stored events a subscriber gets, and how they look: reads each payload back into
 * its record, filters it, and writes its data. Every way to deliver a stored event goes through
 * here, so that they cannot disagree about who gets what.
 */
final class EventSubscribers {

  private static final Logger LOG = LoggerFactory.getLogger(EventSubscribers.class);

  private final ObjectMapper binding;
  private final HandlerFailures failures;
  private final EventData data;

  /**
   * Creates the filter.
   *
   * @param binding the application's mapper, which reads the stored payloads and writes the data
   * @param failures answers for a predicate or a payload record that throws
   */
  EventSubscribers(ObjectMapper binding, HandlerFailures failures) {
    this.binding = Objects.requireNonNull(binding, "binding");
    this.failures =
        Objects.requireNonNull(failures, "failures").forEvents().withoutExceptionMessages();
    this.data = new EventData(binding, this.failures);
  }

  /**
   * Returns the view of a caller who may subscribe with these arguments.
   *
   * @param event the event, one clew stores
   * @param input the arguments as the event's input record; null if it takes none
   * @param context the request, as a predicate sees it
   */
  Subscriber subscriber(EventType event, Object input, ClewEventContext context) {
    return new Subscriber(event, input, context);
  }

  /** One subscriber's view of its event. It is for one thread. */
  final class Subscriber {

    private final EventType event;
    private final Object input;
    private final ClewEventContext context;
    private final String name;
    private final String label;
    private final ObjectReader payloads;

    /** How many stored events did not read. */
    private int skipped;

    private Subscriber(EventType event, Object input, ClewEventContext context) {
      this.event = event;
      this.input = input;
      this.context = context;
      this.name = event.declaration().name();
      this.label = "event '" + name + "'";
      this.payloads = EventData.reader(binding, event.declaration().payloadType());
    }

    /** Returns how many stored events were passed over because they no longer read. */
    int skipped() {
      return skipped;
    }

    /**
     * Returns the event as the subscriber gets it, or empty if it does not.
     *
     * @throws JsonRpcException if the predicate or the payload record throws
     */
    Optional<EventOccurrence> occurrence(StoredEvent stored) {
      return payload(stored)
          .filter(this::matches)
          .map(payload ->
              new EventOccurrence(
                  stored.eventId(),
                  name,
                  stored.occurredAt().toString(),
                  data.write(
                      name,
                      payload,
                      () -> "stored event '" + LogSafe.clientString(stored.eventId()) + "'"),
                  null,
                  null));
    }

    /**
     * The payload read back into its record; empty if it no longer reads, because the record
     * changed since it was stored. Failing instead would stop the subscriber at this event until it
     * is trimmed.
     */
    private Optional<Object> payload(StoredEvent stored) {
      RuntimeException failure = null;
      try {
        Object payload = payloads.readValue(stored.json());
        if (payload != null) {
          return Optional.of(payload);
        }
      } catch (RuntimeException e) {
        // Not only Jackson's: a mapper may be set not to wrap what the record's constructor throws.
        failure = e;
      }
      String eventId = LogSafe.clientString(stored.eventId());
      skipped++;
      // Only the first: a changed record may lose the whole log, for every subscriber.
      if (skipped == 1) {
        LOG.warn(
            "Event '{}': skipped stored event '{}', which no longer reads as {}",
            name,
            eventId,
            event.declaration().payloadType().getName());
      }
      // The message may quote the payload, so it stays out of the warning.
      LOG.debug(
          "Event '{}': stored event '{}' {}",
          name,
          eventId,
          failure == null ? "reads as null" : "does not read",
          failure);
      return Optional.empty();
    }

    private boolean matches(Object payload) {
      try {
        if (event.declaration().predicate() != null) {
          return BeanCalls.accepts(event.declaration().predicate().bean(), payload, input, context);
        }
        // With no predicate and no source, an event has no filter only when it takes no input.
        return event.autoFilter() == null || event.autoFilter().matches(payload, input);
      } catch (RuntimeException e) {
        throw failures.toProtocolFailure(label, e);
      }
    }
  }
}
