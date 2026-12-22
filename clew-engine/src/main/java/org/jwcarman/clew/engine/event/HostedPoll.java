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
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jwcarman.clew.api.event.ClewEventContext;
import org.jwcarman.clew.engine.LogSafe;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.internal.NonFiniteNumber;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.model.ResultType;
import org.jwcarman.clew.model.event.EventOccurrence;
import org.jwcarman.clew.model.event.PollEventsParams;
import org.jwcarman.clew.model.event.PollEventsResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Serves a poll of an event clew stores: reads the store from the cursor's position, filters, and
 * gives the matching events and the next cursor.
 *
 * <p>The next cursor is the position of the last event examined, matched or not, so a poll never
 * repeats an event and a narrow filter never reads one twice. Whatever a poll passes over without
 * examining it, because the store dropped it, it is older than the client asked for, or the cursor
 * does not open, is reported as {@code truncated}.
 *
 * <p>A poll that fails gives no cursor, so the client polls again with the one it has.
 */
public final class HostedPoll {

  /** The least a read asks the store for: a small {@code maxEvents} may need many to match. */
  private static final int LEAST_BATCH = 100;

  private static final Logger LOG = LoggerFactory.getLogger(HostedPoll.class);

  private final EventStore store;
  private final EventCursors cursors;
  private final EventSettings settings;
  private final ObjectMapper binding;
  private final Clock clock;
  private final HandlerFailures failures;

  /** Where a poll stopped, and what it found until then. */
  private record Page(
      List<EventOccurrence> events, String position, boolean truncated, boolean hasMore) {}

  /**
   * Creates the poll.
   *
   * @param store holds the events
   * @param cursors seals and opens the cursors
   * @param settings the bounds of one poll
   * @param binding the application's mapper, which reads the stored payloads and writes the data
   * @param clock gives the time {@code maxAgeMs} counts back from
   * @param failures answers for a predicate or a payload record that throws
   */
  public HostedPoll(
      EventStore store,
      EventCursors cursors,
      EventSettings settings,
      ObjectMapper binding,
      Clock clock,
      HandlerFailures failures) {
    this.store = Objects.requireNonNull(store, "store");
    this.cursors = Objects.requireNonNull(cursors, "cursors");
    this.settings = Objects.requireNonNull(settings, "settings");
    this.binding = Objects.requireNonNull(binding, "binding");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.failures = Objects.requireNonNull(failures, "failures").withoutExceptionMessages();
  }

  /**
   * Serves one poll, whose caller may subscribe with these arguments.
   *
   * @param event the event, one clew stores
   * @param params the poll's params
   * @param input the arguments as the event's input record; null if it takes none
   * @param context the poll, as a predicate sees it
   * @throws JsonRpcException if a predicate or the payload record throws
   */
  PollEventsResult poll(
      EventType event, PollEventsParams params, Object input, ClewEventContext context) {
    String name = event.declaration().name();
    CursorBinding subscription = CursorBinding.of(name, params.arguments(), context.identity());
    Subscription subscriber = new Subscription(event, input, context);
    Page page = page(subscriber, subscription, params);
    if (subscriber.skipped > 1) {
      LOG.warn(
          "Event '{}': skipped {} stored events in one poll, which no longer read as {}; DEBUG"
              + " names each",
          name,
          subscriber.skipped,
          event.declaration().payloadType().getName());
    }
    return new PollEventsResult(
        null,
        ResultType.COMPLETE,
        page.events(),
        cursors.seal(subscription, JsonNodeFactory.instance.stringNode(page.position())),
        page.truncated(),
        page.hasMore(),
        event.declaration().pollInterval().toMillis());
  }

  private Page page(Subscription subscriber, CursorBinding subscription, PollEventsParams params) {
    if (params.cursor() == null) {
      return head(subscription.event(), false);
    }
    // A position that is not a string is a source's: the event had one when the cursor was sealed.
    Optional<String> position =
        cursors
            .open(subscription, params.cursor())
            .filter(JsonNode::isString)
            .map(JsonNode::stringValue);
    if (position.isEmpty()) {
      LOG.debug(
          "Event '{}': the cursor does not open; the poll starts from now, truncated",
          subscription.event());
      return head(subscription.event(), true);
    }
    return read(
        subscription.event(),
        subscriber,
        position.get(),
        notBefore(params.maxAgeMs()),
        maxEvents(params.maxEvents()));
  }

  private Page head(String name, boolean truncated) {
    return new Page(List.of(), store.head(name), truncated, false);
  }

  /**
   * The earliest append time to return, or null for no limit. A time before 1970 is no limit: every
   * event was appended later, and a store's backend need not accept such a time.
   */
  private Instant notBefore(Long maxAgeMs) {
    return maxAgeMs == null || maxAgeMs > clock.millis()
        ? null
        : clock.instant().minusMillis(maxAgeMs);
  }

  private int maxEvents(Long requested) {
    return requested == null
        ? settings.defaultMaxEvents()
        : (int) Math.min(requested, settings.maxEvents());
  }

  /** Reads batches until {@code maxEvents} match, the log ends or the scan limit is reached. */
  private Page read(
      String name, Subscription subscriber, String after, Instant notBefore, int maxEvents) {
    int batchLimit = Math.max(maxEvents, LEAST_BATCH);
    int unscanned = settings.scanLimit();
    List<EventOccurrence> matched = new ArrayList<>();
    String position = after;
    boolean truncated = false;
    while (true) {
      EventRead batch = store.read(name, position, notBefore, Math.min(unscanned, batchLimit));
      truncated |= batch.truncated();
      int left = batch.events().size();
      unscanned -= left;
      for (StoredEvent stored : batch.events()) {
        left--;
        subscriber.occurrence(stored).ifPresent(matched::add);
        if (matched.size() == maxEvents) {
          return new Page(matched, stored.position(), truncated, left > 0 || !batch.endOfLog());
        }
      }
      position = batch.next();
      if (batch.endOfLog() || unscanned == 0) {
        return new Page(matched, position, truncated, !batch.endOfLog());
      }
    }
  }

  /** One poll's view of the event: which stored events the subscriber gets, and how they look. */
  private final class Subscription {

    private final EventType event;
    private final Object input;
    private final ClewEventContext context;
    private final String name;
    private final String label;
    private final ObjectReader payloads;

    /** How many stored events did not read. */
    private int skipped;

    Subscription(EventType event, Object input, ClewEventContext context) {
      this.event = event;
      this.input = input;
      this.context = context;
      this.name = event.declaration().name();
      this.label = "event '" + name + "'";
      // Exactly, so that a decimal in a component of no fixed type keeps its digits too.
      this.payloads =
          binding
              .readerFor(event.declaration().payloadType())
              .with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
              // A mapper with NON_DEFAULT inclusion leaves out a primitive's zero, which must read
              // back as zero; RequiredMembers finds one missing or null for another reason.
              .without(
                  DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
                  // What follows is for what clients send. Here it would drop events the same
                  // mapper has just written, with a getter no component reads or without a null.
                  DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                  DeserializationFeature.FAIL_ON_IGNORED_PROPERTIES,
                  DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES,
                  DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES);
    }

    /** The event as the subscriber gets it, or empty if it does not. */
    Optional<EventOccurrence> occurrence(StoredEvent stored) {
      return payload(stored)
          .filter(this::matches)
          .map(payload ->
              new EventOccurrence(
                  stored.eventId(),
                  name,
                  stored.occurredAt().toString(),
                  data(stored, payload),
                  null));
    }

    /**
     * The payload read back into its record; empty if it no longer reads, or does not have the
     * {@link RequiredMembers}, because the record changed since it was stored. Failing the poll
     * instead would stop the subscriber at this event until it is trimmed.
     */
    private Optional<Object> payload(StoredEvent stored) {
      RuntimeException failure = null;
      try {
        RequiredMembers required = event.requiredMembers();
        if (required.isEmpty() || required.metBy(tree(stored.json()))) {
          Object payload = payloads.readValue(stored.json());
          if (payload != null) {
            return Optional.of(payload);
          }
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
          failure == null
              ? "is null, lacks a required member or has a null for a primitive"
              : "does not read",
          failure);
      return Optional.empty();
    }

    /** The payload's members as stored, without the root wrapper a mapper may add. */
    private JsonNode tree(String json) {
      JsonNode root = payloads.without(DeserializationFeature.UNWRAP_ROOT_VALUE).readTree(json);
      return payloads.isEnabled(DeserializationFeature.UNWRAP_ROOT_VALUE) && root.size() == 1
          ? root.iterator().next()
          : root;
    }

    private boolean matches(Object payload) {
      try {
        if (event.declaration().predicate() != null) {
          return BeanCalls.accepts(event.declaration().predicate(), payload, input, context);
        }
        // With no predicate and no source, an event has no filter only when it takes no input.
        return event.autoFilter() == null || event.autoFilter().matches(payload, input);
      } catch (RuntimeException e) {
        throw failures.toProtocolFailure(label, e);
      }
    }

    /**
     * The payload as the application's mapper writes it now, not as it was stored: a component
     * hidden since then is left out.
     */
    private ObjectNode data(StoredEvent stored, Object payload) {
      try {
        ObjectNode data = binding.valueToTree(payload);
        NonFiniteNumber.refuse(data, "payload");
        return data;
      } catch (NonFiniteNumber _) {
        LOG.warn(
            "Event '{}': the payload of stored event '{}' has a number that is not finite, which"
                + " JSON cannot carry; the client was told only \"{}\"",
            name,
            LogSafe.clientString(stored.eventId()),
            ErrorCodes.INTERNAL_ERROR_MESSAGE);
        throw new JsonRpcException.InternalError(ErrorCodes.INTERNAL_ERROR_MESSAGE);
      } catch (RuntimeException e) {
        throw failures.toProtocolFailure(label, thrownByAccessor(e));
      }
    }

    /** What the record's accessor threw, without the mapper's wrapper, as a filter would see it. */
    private static RuntimeException thrownByAccessor(RuntimeException e) {
      return e instanceof JacksonException && e.getCause() instanceof RuntimeException cause
          ? cause
          : e;
    }
  }
}
