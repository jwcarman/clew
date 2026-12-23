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
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.jwcarman.clew.engine.event.EventSubscribers.Subscriber;
import org.jwcarman.clew.engine.event.EventTail.Listener;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.model.event.EventOccurrence;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

/**
 * One open {@code events/stream}: sends the subscriber each event after its position, in order. It
 * runs on the request's own thread, and only {@link #end} may be called from another.
 *
 * <p>The stream reads the store until its log ends, and from then on takes the batches that the
 * {@link EventTail} has read for all streams. It can go on with a batch only if it stands at the
 * batch's start or at one of its events. Otherwise it was too slow and has missed one, and it reads
 * the store again. So a mismatch costs a read, and never loses or repeats an event.
 *
 * <p>What fails is tried again, after 1 second at first and 30 at most, and the client is told once
 * for each run of failures. The position does not move past an event whose predicate or payload
 * fails, as it does not in a poll.
 */
final class EventStream {

  /** The most events the stream reads at once. */
  private static final int BATCH = 100;

  private static final Logger LOG = LoggerFactory.getLogger(EventStream.class);

  /**
   * What a stream sends, and to whom.
   *
   * @param binding what the stream's cursors are bound to
   * @param subscriber decides which events the caller gets
   * @param access asks again whether the caller may subscribe, and throws if not; {@link
   *     ErrorCodes#EVENT_FORBIDDEN} is a refusal, and any other error a failure to find out
   * @param cursor where to start, as the client sent it; null for now
   * @param notBefore the earliest append time of an event that is sent; null for no limit
   */
  record Subscription(
      CursorBinding binding,
      Subscriber subscriber,
      Runnable access,
      String cursor,
      Instant notBefore) {}

  /**
   * The times a stream keeps.
   *
   * @param heartbeat the longest silence, and the time from one access check to the next
   * @param lifetime how long the stream may be open
   * @param expiry the time of day by which it ends in any case; null for none
   * @param time the time to go by
   */
  record Timing(Duration heartbeat, Duration lifetime, Instant expiry, StreamTime time) {

    /** The time to the expiry, by the clock as it is now; null without one. */
    private Duration untilExpiry() {
      return expiry == null ? null : Duration.between(time.now(), expiry);
    }

    private boolean isExpired() {
      return expiry != null && !time.now().isBefore(expiry);
    }
  }

  private final EventStore store;
  private final EventCursors cursors;
  private final Subscription subscription;
  private final StreamChannel channel;
  private final Timing timing;
  private final Runnable pushed;
  private final String name;

  private final Alarm silence;
  private final Alarm accessCheck;
  private final Alarm lifetime;

  /** When the stream may read or send events again after a failure. */
  private final Alarm retry;

  private final Trouble access = new Trouble();
  private final Trouble reading = new Trouble();
  private final Trouble sending = new Trouble();

  private volatile Listener listener;
  private volatile boolean ending;

  /** The last event sent or passed over. */
  private String position;

  /** What has been read and not yet sent: the events of {@code pending} from {@code sent} on. */
  private List<StoredEvent> pending = List.of();

  private int sent;

  /** Whether the log may have events that are neither pending nor in a batch still to come. */
  private boolean behind;

  /** The last batch that holds nothing more for this stream. */
  private EventBatch seen;

  /**
   * Creates a stream that is not open yet.
   *
   * @param store holds the events
   * @param cursors seals and opens the cursors
   * @param subscription what to send
   * @param channel takes the messages
   * @param timing the times to keep
   * @param pushed runs after each event that was sent
   */
  EventStream(
      EventStore store,
      EventCursors cursors,
      Subscription subscription,
      StreamChannel channel,
      Timing timing,
      Runnable pushed) {
    this.store = store;
    this.cursors = cursors;
    this.subscription = subscription;
    this.channel = channel;
    this.timing = timing;
    this.pushed = pushed;
    this.name = subscription.binding().event();
    this.silence = new Alarm();
    this.accessCheck = new Alarm();
    this.lifetime = new Alarm();
    this.retry = new Alarm();
  }

  /**
   * Finds the start and confirms the subscription. If the store fails, nothing has been sent, and
   * the request fails as a poll would.
   *
   * @param listener hears of the event's news; opened before this call, so that the stream hears of
   *     everything it does not read itself
   */
  void open(Listener listener) {
    this.listener = listener;
    Optional<String> start = start();
    position = start.orElseGet(() -> store.head(name));
    EventRead first = read();
    take(first);
    channel.keepOpen();
    lifetime.in(timing.lifetime());
    accessCheck.in(timing.heartbeat());
    active(first.truncated() || (start.isEmpty() && subscription.cursor() != null));
  }

  /** The position to start from; empty for now, also when the cursor does not open. */
  private Optional<String> start() {
    if (subscription.cursor() == null) {
      return Optional.empty();
    }
    // A position that is not a string is a source's: the event had one when the cursor was sealed.
    Optional<String> start =
        cursors
            .open(subscription.binding(), subscription.cursor())
            .filter(JsonNode::isString)
            .map(JsonNode::stringValue);
    if (start.isEmpty()) {
      LOG.debug(
          "Event '{}': the cursor does not open; the stream starts from now, truncated", name);
    }
    return start;
  }

  /**
   * Sends events until the stream has to end.
   *
   * @return why it ended; what the client is told before the result has been sent
   * @throws JsonRpcException if the thread was interrupted although the client did not cancel
   */
  StreamEnd follow() {
    try {
      while (true) {
        Optional<StreamEnd> end = keepUp();
        if (end.isPresent()) {
          return end.get();
        }
        if (!advance()) {
          sleep();
        }
      }
    } catch (InterruptedException _) {
      Thread.currentThread().interrupt();
      if (channel.closed()) {
        return StreamEnd.CLIENT;
      }
      throw new JsonRpcException.InternalError(ErrorCodes.INTERNAL_ERROR_MESSAGE);
    }
  }

  /** Ends the stream soon; callable from any thread, also before the stream is open. */
  void end() {
    ending = true;
    Listener waiting = listener;
    if (waiting != null) {
      waiting.wake();
    }
  }

  /** Does what is due by the clock, and returns why the stream has to end, if it has to. */
  private Optional<StreamEnd> keepUp() {
    if (channel.closed()) {
      return Optional.of(StreamEnd.CLIENT);
    }
    if (ending) {
      return Optional.of(StreamEnd.SHUTDOWN);
    }
    if (lifetime.isDue()) {
      return Optional.of(StreamEnd.LIFETIME);
    }
    if (timing.isExpired()) {
      return Optional.of(StreamEnd.EXPIRED);
    }
    if (accessCheck.isDue() && isRevoked()) {
      return Optional.of(StreamEnd.REVOKED);
    }
    if (silence.isDue()) {
      channel.heartbeat(cursor());
      silence.in(timing.heartbeat());
    }
    return Optional.empty();
  }

  /** Checks the caller's access; a failure to find out is not a refusal. */
  private boolean isRevoked() {
    try {
      subscription.access().run();
    } catch (JsonRpcException e) {
      if (e.code() == ErrorCodes.EVENT_FORBIDDEN) {
        channel.terminated(e);
        return true;
      }
      access.tell(e);
      accessCheck.in(access.delay.afterFailure());
      return false;
    }
    access.isOver();
    accessCheck.in(timing.heartbeat());
    return false;
  }

  /** Does the next piece of work; returns false if there is none that may be done now. */
  private boolean advance() {
    if (access.told || !retry.isDue()) {
      return false;
    }
    if (sent < pending.size()) {
      send(pending.get(sent));
      return true;
    }
    if (behind) {
      catchUp();
      return true;
    }
    EventBatch latest = listener.latest();
    if (latest != seen) {
      join(latest);
      return true;
    }
    if (listener.failing()) {
      reading.tell(internalError());
    } else {
      reading.isOver();
    }
    return false;
  }

  private void send(StoredEvent stored) {
    Optional<EventOccurrence> occurrence;
    try {
      occurrence = subscription.subscriber().occurrence(stored);
    } catch (JsonRpcException e) {
      sending.tell(e);
      retry.in(sending.delay.afterFailure());
      return;
    }
    sending.isOver();
    sent++;
    position = stored.position();
    if (occurrence.isPresent()) {
      channel.event(occurrence.get(), cursor());
      silence.in(timing.heartbeat());
      pushed.run();
    }
  }

  private void catchUp() {
    EventRead read;
    try {
      read = read();
    } catch (RuntimeException e) {
      if (channel.closed()) {
        // The transport interrupts the read of a client that has gone.
        return;
      }
      LOG.debug("Event '{}': a stream could not read the store", name, e);
      if (reading.tell(internalError())) {
        LOG.warn(
            "Event '{}': a stream could not read the store ({}); it tries again until it succeeds",
            name,
            e.getClass().getName());
      }
      retry.in(reading.delay.afterFailure());
      return;
    }
    if (!listener.failing()) {
      reading.isOver();
    }
    take(read);
    if (read.truncated()) {
      active(true);
    }
  }

  /** Reads on from the position. A batch the tail has now holds nothing that this cannot find. */
  private EventRead read() {
    seen = listener.latest();
    return store.read(name, position, subscription.notBefore(), BATCH);
  }

  private void take(EventRead read) {
    behind = !read.endOfLog();
    take(read.events(), read.next());
    if (behind && read.events().isEmpty()) {
      // The store's backend timed out: reading on at once could go on for ever.
      retry.in(RetryDelay.FIRST);
    }
  }

  private void take(List<StoredEvent> events, String next) {
    pending = events;
    sent = 0;
    if (events.isEmpty()) {
      position = next;
    }
  }

  /** Takes what a batch has after the position, or reads the store if the two do not meet. */
  private void join(EventBatch batch) {
    seen = batch;
    if (position.equals(batch.next())) {
      return;
    }
    if (position.equals(batch.from())) {
      take(batch.events(), batch.next());
      if (batch.truncated()) {
        active(true);
      }
      return;
    }
    List<StoredEvent> events = batch.events();
    for (int i = 0; i < events.size(); i++) {
      if (position.equals(events.get(i).position())) {
        take(events.subList(i + 1, events.size()), batch.next());
        return;
      }
    }
    behind = true;
  }

  private void active(boolean truncated) {
    channel.active(cursor(), truncated, timing.heartbeat());
    silence.in(timing.heartbeat());
  }

  private String cursor() {
    return cursors.seal(subscription.binding(), JsonNodeFactory.instance.stringNode(position));
  }

  /** Waits until there is news, or until the next thing is due. */
  private void sleep() throws InterruptedException {
    long nanos =
        Math.min(Math.min(silence.nanosLeft(), accessCheck.nanosLeft()), lifetime.nanosLeft());
    if (!retry.isDue()) {
      nanos = Math.min(nanos, retry.nanosLeft());
    }
    Duration wait = Duration.ofNanos(nanos);
    // Compared as durations: an expiry may be too far for a count of nanoseconds.
    Duration untilExpiry = timing.untilExpiry();
    if (untilExpiry != null && untilExpiry.compareTo(wait) < 0) {
      wait = untilExpiry;
    }
    timing.time().await(listener, wait.isNegative() ? Duration.ZERO : wait);
  }

  private static JsonRpcException internalError() {
    return new JsonRpcException.InternalError(ErrorCodes.INTERNAL_ERROR_MESSAGE);
  }

  /** A time to come; due from the start until it is set. */
  private final class Alarm {

    private long at = timing.time().nanos();

    void in(Duration delay) {
      at = timing.time().nanos() + delay.toNanos();
    }

    long nanosLeft() {
      return at - timing.time().nanos();
    }

    boolean isDue() {
      return nanosLeft() <= 0;
    }
  }

  /** A run of failures of one kind, of which the client is told once. */
  private final class Trouble {

    private final RetryDelay delay = new RetryDelay();
    private boolean told;

    /** Tells the client, unless it knows; returns whether it did. */
    boolean tell(JsonRpcException error) {
      if (told) {
        return false;
      }
      told = true;
      channel.error(error);
      silence.in(timing.heartbeat());
      return true;
    }

    void isOver() {
      told = false;
      delay.reset();
    }
  }
}
