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
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.event.ClewEventContext;
import org.jwcarman.clew.api.event.ClewEventOccurrence;
import org.jwcarman.clew.api.event.ClewEventPage;
import org.jwcarman.clew.api.event.ClewEventReadContext;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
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
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.node.JsonNodeFactory;

/**
 * Serves a poll of an event the application's {@code ClewEventSource} supplies: asks the source for
 * a page after the cursor's position, checks it, and gives its events and the next cursor.
 *
 * <p>The cursor holds the source's position as an array of one element. A stored event's position
 * is a string, so if an event gets a source or loses it, the cursors clients hold do not open.
 *
 * <p>A source that breaks its contract is logged at ERROR with its class and what it did, never
 * with a position, an event id or a payload. A poll that fails gives no cursor, so the client polls
 * again with the one it has.
 */
public final class SourcedPoll {

  private static final Logger LOG = LoggerFactory.getLogger(SourcedPoll.class);

  private final EventCursors cursors;
  private final EventSettings settings;
  private final ObjectMapper binding;
  private final EventData data;
  private final Clock clock;
  private final HandlerFailures failures;
  private final ClewObservations observations;

  /** The poll as the source sees it. */
  private record ReadContext(ClewIdentity identity, int maxEvents, Optional<Instant> notBefore)
      implements ClewEventReadContext {}

  /**
   * Creates the poll.
   *
   * @param cursors seals and opens the cursors
   * @param settings the bounds of one poll
   * @param binding the application's mapper, which writes and reads the positions and writes the
   *     data
   * @param clock gives the time {@code maxAgeMs} counts back from
   * @param failures answers for a source or a payload record that throws
   * @param observations gets each poll's count of served events; a source's are never skipped
   */
  public SourcedPoll(
      EventCursors cursors,
      EventSettings settings,
      ObjectMapper binding,
      Clock clock,
      HandlerFailures failures,
      ClewObservations observations) {
    this.cursors = Objects.requireNonNull(cursors, "cursors");
    this.settings = Objects.requireNonNull(settings, "settings");
    this.binding = Objects.requireNonNull(binding, "binding");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.failures = Objects.requireNonNull(failures, "failures").forEvents();
    this.observations = Objects.requireNonNull(observations, "observations");
    this.data = new EventData(binding, this.failures);
  }

  /**
   * Serves one poll, whose caller may subscribe with these arguments.
   *
   * @param event the event, one with a source
   * @param params the poll's params
   * @param input the arguments as the event's input record; null if it takes none
   * @param context the poll, as the source's {@code head} sees it
   * @throws JsonRpcException if the source or a payload record throws, or the source breaks its
   *     contract
   */
  PollEventsResult poll(
      EventType event, PollEventsParams params, Object input, ClewEventContext context) {
    return new Poll(event.declaration(), params, input, context).serve();
  }

  /** One poll of one event. */
  private final class Poll {

    private final EventDeclaration event;
    private final PollEventsParams params;
    private final Object input;
    private final ClewEventContext context;
    private final CursorBinding subscription;
    private final String source;
    private final ObjectReader positions;

    Poll(EventDeclaration event, PollEventsParams params, Object input, ClewEventContext context) {
      this.event = event;
      this.params = params;
      this.input = input;
      this.context = context;
      this.subscription = CursorBinding.of(event.name(), params.arguments(), context.identity());
      this.source = event.source().beanClass().getName();
      this.positions = EventData.reader(binding, event.cursorType());
    }

    PollEventsResult serve() {
      if (params.cursor() == null) {
        return head(false);
      }
      Optional<Object> after = open(params.cursor());
      if (after.isEmpty()) {
        LOG.debug(
            "Event '{}': the cursor does not open; the poll starts from now, truncated",
            event.name());
        return head(true);
      }
      return read(after.get());
    }

    private PollEventsResult head(boolean truncated) {
      Object head = call(() -> BeanCalls.head(event.source().bean(), input, context));
      if (head == null) {
        throw bug("returned a null head");
      }
      return result(List.of(), seal(head, "head"), truncated, false);
    }

    private PollEventsResult read(Object after) {
      PollLimits limits = PollLimits.of(params, settings, clock);
      Optional<Instant> notBefore = Optional.ofNullable(limits.notBefore());
      ReadContext readContext = new ReadContext(context.identity(), limits.maxEvents(), notBefore);
      ClewEventPage<?, ?> page =
          call(() -> BeanCalls.read(event.source().bean(), after, input, readContext));
      if (page == null) {
        throw bug("returned a null page");
      }
      int returned = page.events().size();
      if (returned > limits.maxEvents()) {
        throw bug(
            "returned %d events, more than maxEvents %d".formatted(returned, limits.maxEvents()));
      }
      if (page.events().stream().anyMatch(Poll::isIncomplete)) {
        throw bug("returned an occurrence with no eventId or timestamp");
      }
      List<EventOccurrence> events =
          page.events().stream()
              .filter(found -> notBefore.filter(found.timestamp()::isBefore).isEmpty())
              .map(this::occurrence)
              .toList();
      return result(
          events,
          seal(page.next(), "next"),
          page.truncated() || events.size() < returned,
          page.hasMore());
    }

    private static boolean isIncomplete(ClewEventOccurrence<?> found) {
      return found.eventId() == null || found.eventId().isEmpty() || found.timestamp() == null;
    }

    private EventOccurrence occurrence(ClewEventOccurrence<?> found) {
      return new EventOccurrence(
          found.eventId(),
          event.name(),
          found.timestamp().toString(),
          data.write(event.name(), found.data(), () -> "an occurrence from source " + source),
          null);
    }

    private PollEventsResult result(
        List<EventOccurrence> events, String cursor, boolean truncated, boolean hasMore) {
      observations.eventsPolled(events.size(), 0);
      return new PollEventsResult(
          null,
          ResultType.COMPLETE,
          events,
          cursor,
          truncated,
          hasMore,
          event.pollInterval().toMillis());
    }

    /** Seals a position the source returned, and checks that the next poll can read it. */
    private String seal(Object position, String which) {
      String returned = "returned a " + which + " position that ";
      JsonNode json;
      try {
        json = binding.valueToTree(position);
      } catch (RuntimeException e) {
        // Its message may quote the position.
        throw bug(returned + "cannot be written as JSON (" + e.getClass().getName() + ")");
      }
      String cursor;
      try {
        cursor = cursors.seal(subscription, JsonNodeFactory.instance.arrayNode().add(json));
      } catch (IllegalStateException e) {
        throw bug(returned + "cannot be sealed: " + e.getMessage());
      }
      if (open(cursor).isEmpty()) {
        throw bug(returned + "does not read back as " + event.cursorType().getTypeName());
      }
      return cursor;
    }

    /** The position in a cursor; empty if the cursor does not open or the position not read. */
    private Optional<Object> open(String cursor) {
      Optional<JsonNode> position =
          cursors
              .open(subscription, cursor)
              .filter(sealed -> sealed.isArray() && sealed.size() == 1)
              .map(sealed -> sealed.get(0));
      try {
        return position.map(positions::<Object>readValue);
      } catch (RuntimeException _) {
        // Not only Jackson's: a mapper may be set not to wrap what the type's constructor throws.
        return Optional.empty();
      }
    }

    private <T> T call(Supplier<T> sourceCall) {
      try {
        return sourceCall.get();
      } catch (RuntimeException e) {
        throw failures.toProtocolFailure(
            "source %s of event '%s'".formatted(source, event.name()), e);
      }
    }

    private JsonRpcException bug(String problem) {
      LOG.error(
          "Event '{}': source {} {}; the client was told only \"{}\"",
          event.name(),
          source,
          problem,
          ErrorCodes.INTERNAL_ERROR_MESSAGE);
      return new JsonRpcException.InternalError(ErrorCodes.INTERNAL_ERROR_MESSAGE);
    }
  }
}
