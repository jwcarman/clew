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
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jwcarman.clew.api.event.ClewEventContext;
import org.jwcarman.clew.engine.event.EventSubscribers.Subscriber;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.observe.ClewObservations;
import org.jwcarman.clew.model.ResultType;
import org.jwcarman.clew.model.event.EventOccurrence;
import org.jwcarman.clew.model.event.PollEventsParams;
import org.jwcarman.clew.model.event.PollEventsResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.JsonNodeFactory;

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
  private final Clock clock;
  private final EventSubscribers subscribers;
  private final ClewObservations observations;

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
   * @param observations gets each poll's counts of served and skipped events
   */
  public HostedPoll(
      EventStore store,
      EventCursors cursors,
      EventSettings settings,
      ObjectMapper binding,
      Clock clock,
      HandlerFailures failures,
      ClewObservations observations) {
    this.store = Objects.requireNonNull(store, "store");
    this.cursors = Objects.requireNonNull(cursors, "cursors");
    this.settings = Objects.requireNonNull(settings, "settings");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.subscribers = new EventSubscribers(binding, failures);
    this.observations = Objects.requireNonNull(observations, "observations");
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
    Subscriber subscriber = subscribers.subscriber(event, input, context);
    Page page = page(subscriber, subscription, params);
    if (subscriber.skipped() > 1) {
      LOG.warn(
          "Event '{}': skipped {} stored events in one poll, which no longer read as {}; DEBUG"
              + " names each",
          name,
          subscriber.skipped(),
          event.declaration().payloadType().getName());
    }
    observations.eventsPolled(page.events().size(), subscriber.skipped());
    return new PollEventsResult(
        null,
        ResultType.COMPLETE,
        page.events(),
        cursors.seal(subscription, JsonNodeFactory.instance.stringNode(page.position())),
        page.truncated(),
        page.hasMore(),
        event.declaration().pollInterval().toMillis());
  }

  private Page page(Subscriber subscriber, CursorBinding subscription, PollEventsParams params) {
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
        subscription.event(), subscriber, position.get(), PollLimits.of(params, settings, clock));
  }

  private Page head(String name, boolean truncated) {
    return new Page(List.of(), store.head(name), truncated, false);
  }

  /**
   * Reads batches until {@code maxEvents} match, the log ends, the scan limit is reached or a read
   * finds nothing. The store may find nothing and not know the log has ended, as when its backend
   * times out: reading on could then go on for ever, so the client is told there may be more.
   */
  private Page read(String name, Subscriber subscriber, String after, PollLimits limits) {
    int batchLimit = Math.max(limits.maxEvents(), LEAST_BATCH);
    int unscanned = settings.scanLimit();
    List<EventOccurrence> matched = new ArrayList<>();
    String position = after;
    boolean truncated = false;
    while (true) {
      EventRead batch =
          store.read(name, position, limits.notBefore(), Math.min(unscanned, batchLimit));
      truncated |= batch.truncated();
      int left = batch.events().size();
      unscanned -= left;
      for (StoredEvent stored : batch.events()) {
        left--;
        subscriber.occurrence(stored).ifPresent(matched::add);
        if (matched.size() == limits.maxEvents()) {
          return new Page(matched, stored.position(), truncated, left > 0 || !batch.endOfLog());
        }
      }
      position = batch.next();
      if (batch.endOfLog() || batch.events().isEmpty() || unscanned == 0) {
        return new Page(matched, position, truncated, !batch.endOfLog());
      }
    }
  }
}
