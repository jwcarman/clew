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
import java.util.concurrent.atomic.AtomicReference;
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
 * <p>The stream goes on from its position with what the {@link EventTail} has read for all streams
 * and still holds. If the position is not there, or events after it have become too old, it reads
 * the store, as one of the few that {@link CatchUps} allows at the same time. So a mismatch costs a
 * read, and never loses or repeats an event.
 *
 * <p>What fails is tried again, after 1 second at first and 30 at most, and the client is told once
 * for each run of failures. The position does not move past an event whose predicate or payload
 * fails, as it does not in a poll.
 */
final class EventStream implements AutoCloseable {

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
   * @param retention how long the store keeps an event
   */
  record Subscription(
      CursorBinding binding,
      Subscriber subscriber,
      Runnable access,
      String cursor,
      Instant notBefore,
      Duration retention) {}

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
  private final CatchUps.Turn turn;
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

  private final AtomicReference<Listener> listener = new AtomicReference<>();
  private volatile boolean ending;

  /** The last event sent or passed over. */
  private String position;

  /** What has been read and not yet sent: the events of {@code pending} from {@code sent} on. */
  private List<StoredEvent> pending = List.of();

  private int sent;

  /** Whether the log may have events that are neither pending nor still to come from the tail. */
  private boolean behind;

  /** The tail's newest batch when this stream last read on. */
  private EventBatch seen;

  /**
   * Creates a stream that is not open yet.
   *
   * @param store holds the events
   * @param catchUps says when the stream may read them
   * @param cursors seals and opens the cursors
   * @param subscription what to send
   * @param channel takes the messages
   * @param timing the times to keep
   * @param pushed runs after each event that was sent
   */
  EventStream(
      EventStore store,
      CatchUps catchUps,
      EventCursors cursors,
      Subscription subscription,
      StreamChannel channel,
      Timing timing,
      Runnable pushed) {
    this.store = store;
    this.turn = catchUps.turn(this::wake);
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
   * <p>If too many others read the store, the client does not wait for the confirmation, which
   * could take longer than the request may. The stream then starts at the cursor and says that
   * nothing was missed; if its first read finds otherwise, a second {@code active} says so.
   *
   * @param listener hears of the event's news; opened before this call, so that the stream hears of
   *     everything it does not read itself
   */
  void open(Listener listener) {
    this.listener.set(listener);
    Optional<String> start = start();
    position = start.orElseGet(this::now);
    seen = listener.latest();
    Optional<EventRead> first = fromMemory().or(this::fromStoreIfFree);
    first.ifPresentOrElse(this::take, () -> behind = true);
    channel.keepOpen();
    lifetime.in(timing.lifetime());
    accessCheck.in(timing.heartbeat());
    active(
        first.map(EventRead::truncated).orElse(false)
            || (start.isEmpty() && subscription.cursor() != null));
  }

  /**
   * The log's end. If it is not this stream's turn to ask the store, that is where the tail is, if
   * the tail has lately found the log to end there. If not, the stream waits for either: events
   * from before it opened are not for its client.
   */
  private String now() {
    while (!turn.request()) {
      Optional<String> end = listener.get().end();
      if (end.isPresent()) {
        return end.get();
      }
      if (ending) {
        throw internalError();
      }
      try {
        await(timing.heartbeat());
      } catch (InterruptedException _) {
        Thread.currentThread().interrupt();
        throw internalError();
      }
    }
    try {
      return store.head(name);
    } finally {
      turn.close();
    }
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
    wake();
  }

  /** Lets others read the store; the stream is over. */
  @Override
  public void close() {
    turn.close();
  }

  private void wake() {
    Listener waiting = listener.get();
    if (waiting != null) {
      waiting.wake();
    }
  }

  /** Does what is due by the clock, and returns why the stream has to end, if it has to. */
  private Optional<StreamEnd> keepUp() {
    Optional<StreamEnd> over = over();
    if (over.isPresent()) {
      return over;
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

  private Optional<StreamEnd> over() {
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
    if (access.told) {
      turn.close();
      return false;
    }
    if (!retry.isDue()) {
      return false;
    }
    if (sent < pending.size()) {
      send(pending.get(sent));
      return true;
    }
    if (behind || listener.get().latest() != seen) {
      return readOn();
    }
    if (listener.get().failing()) {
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

  /** Reads on from the position; returns false if the stream has to wait for its turn. */
  private boolean readOn() {
    seen = listener.get().latest();
    Optional<EventRead> recent = fromMemory();
    if (recent.isPresent()) {
      goOn(recent.get());
      return true;
    }
    behind = true;
    if (!turn.request()) {
      return false;
    }
    catchUp();
    return true;
  }

  private void goOn(EventRead read) {
    take(read);
    if (read.truncated()) {
      active(true);
    }
  }

  private void catchUp() {
    EventRead read;
    try {
      read = fromStore();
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
    if (!listener.get().failing()) {
      reading.isOver();
    }
    goOn(read);
  }

  /**
   * What the tail still holds after the position, unless it is too old: the store would withhold an
   * event before {@code notBefore}, and has deleted, or soon will, one past its retention.
   */
  private Optional<EventRead> fromMemory() {
    Instant kept = timing.time().now().minus(subscription.retention());
    Instant notBefore = subscription.notBefore();
    Optional<EventRead> recent =
        listener
            .get()
            .readOn(position, notBefore == null || notBefore.isBefore(kept) ? kept : notBefore);
    recent.ifPresent(_ -> turn.close());
    return recent;
  }

  private Optional<EventRead> fromStoreIfFree() {
    return turn.request() ? Optional.of(fromStore()) : Optional.empty();
  }

  /** Reads the store, in this stream's turn, which is then over. */
  private EventRead fromStore() {
    try {
      return store.read(name, position, subscription.notBefore(), BATCH);
    } finally {
      turn.close();
    }
  }

  private void take(EventRead read) {
    behind = !read.endOfLog();
    pending = read.events();
    sent = 0;
    if (pending.isEmpty()) {
      if (behind && position.equals(read.next())) {
        // The store's backend timed out: reading on at once could go on for ever.
        retry.in(RetryDelay.FIRST);
      }
      position = read.next();
    }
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
    if (!await(wait.isNegative() ? Duration.ZERO : wait)) {
      return;
    }
    if (over().isPresent()) {
      turn.close();
    } else {
      // Before all else that is due: writing and checking access may take long.
      readOn();
    }
  }

  /** Waits for news, and returns whether the stream has been given its turn to read meanwhile. */
  private boolean await(Duration atMost) throws InterruptedException {
    turn.fallAsleep();
    try {
      timing.time().await(listener.get(), atMost);
    } catch (InterruptedException e) {
      turn.close();
      throw e;
    }
    return turn.wakeUp();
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
