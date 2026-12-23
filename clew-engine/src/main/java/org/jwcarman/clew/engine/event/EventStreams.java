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
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import org.jwcarman.clew.api.event.ClewEventContext;
import org.jwcarman.clew.engine.event.EventStream.Subscription;
import org.jwcarman.clew.engine.event.EventStream.Timing;
import org.jwcarman.clew.engine.event.EventTail.Listener;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.model.event.StreamEventsParams;
import org.jwcarman.clew.model.event.StreamEventsResult;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.JsonNodeFactory;

/**
 * The open {@code events/stream} requests of this node: serves each on its own thread, keeps their
 * number within the {@link StreamLimits}, and ends them all when the server stops.
 */
public final class EventStreams {

  private static final long LEAST_HEARTBEAT_MS = 5_000;
  private static final long MOST_HEARTBEAT_MS = 60_000;
  private static final long DEFAULT_HEARTBEAT_MS = 30_000;

  /** How much of its lifetime a stream may lose, so that not all come back at once. */
  private static final double JITTER = 0.1;

  private static final SecureRandom RANDOM = new SecureRandom();

  private final EventWatch watch;
  private final EventCursors cursors;
  private final StreamLimits limits;
  private final EventSubscribers subscribers;
  private final StreamTime time;
  private final StreamListener listener;
  private final CatchUps catchUps;

  /** Guards the fields that follow. */
  private final ReentrantLock lock = new ReentrantLock();

  private final Condition ended = lock.newCondition();
  private final Set<EventStream> open = new HashSet<>();

  /** The number of open streams of each identified caller, by its key. */
  private final Map<String, Integer> callers = new HashMap<>();

  private boolean stopping;

  /**
   * Creates the streams' service, with none open.
   *
   * @param watch finds what is new in the store that it and the streams read
   * @param cursors seals and opens the cursors, which polls can go on from
   * @param limits how many streams there may be, and for how long
   * @param binding the application's mapper, which reads the stored payloads and writes the data
   * @param clock gives the time {@code maxAgeMs} counts back from
   * @param failures answers for a predicate or a payload record that throws
   * @param listener hears of each stream and each event sent
   */
  public EventStreams(
      EventWatch watch,
      EventCursors cursors,
      StreamLimits limits,
      ObjectMapper binding,
      Clock clock,
      HandlerFailures failures,
      StreamListener listener) {
    this(watch, cursors, limits, binding, StreamTime.of(clock), failures, listener);
  }

  EventStreams(
      EventWatch watch,
      EventCursors cursors,
      StreamLimits limits,
      ObjectMapper binding,
      StreamTime time,
      HandlerFailures failures,
      StreamListener listener) {
    this.watch = Objects.requireNonNull(watch, "watch");
    this.cursors = Objects.requireNonNull(cursors, "cursors");
    this.limits = Objects.requireNonNull(limits, "limits");
    this.subscribers = new EventSubscribers(binding, failures);
    this.time = Objects.requireNonNull(time, "time");
    this.listener = Objects.requireNonNull(listener, "listener");
    this.catchUps = new CatchUps(limits.maxCatchUps(), time);
  }

  /**
   * Serves one stream, whose caller may subscribe with these arguments, until it ends.
   *
   * @param event the event, one clew stores
   * @param params the request's params
   * @param input the arguments as the event's input record; null if it takes none
   * @param context the request, as a predicate sees it
   * @param access asks again whether the caller may subscribe, as {@link Subscription#access} says
   * @param credentialExpiry when the caller's credential expires, which ends the stream; null for
   *     never, or not known
   * @param channel takes the messages
   * @return the result that ends the stream
   * @throws JsonRpcException if there are too many streams
   */
  StreamEventsResult serve(
      EventType event,
      StreamEventsParams params,
      Object input,
      ClewEventContext context,
      Runnable access,
      Instant credentialExpiry,
      StreamChannel channel) {
    String name = event.declaration().name();
    Subscription subscription =
        new Subscription(
            CursorBinding.of(name, params.arguments(), context.identity()),
            subscribers.subscriber(event, input, context),
            access,
            params.cursor(),
            params.cursor() == null ? null : PollLimits.notBefore(params.maxAgeMs(), time.now()),
            event.declaration().retention());
    EventStream stream =
        new EventStream(
            watch.store(),
            catchUps,
            cursors,
            subscription,
            channel,
            new Timing(heartbeat(params.heartbeatMs()), lifetime(), credentialExpiry, time),
            () -> listener.pushed(name));
    String caller = context.identity().key();
    admit(stream, caller);
    try (stream;
        Listener news = watch.open(name)) {
      stream.open(news);
      follow(name, stream, channel);
    } finally {
      release(stream, caller);
    }
    return channel.result();
  }

  private void follow(String name, EventStream stream, StreamChannel channel) {
    long opened = time.nanos();
    listener.opened(name);
    StreamEnd end = StreamEnd.ERROR;
    try {
      end = stream.follow();
    } finally {
      // What the application's code throws when the transport interrupts it is not a failure.
      listener.ended(
          name,
          end == StreamEnd.ERROR && channel.closed() ? StreamEnd.CLIENT : end,
          Duration.ofNanos(time.nanos() - opened));
    }
  }

  /** The heartbeat granted to a client that suggests this one, or none. */
  private static Duration heartbeat(Long suggestedMs) {
    return Duration.ofMillis(
        suggestedMs == null
            ? DEFAULT_HEARTBEAT_MS
            : Math.clamp(suggestedMs, LEAST_HEARTBEAT_MS, MOST_HEARTBEAT_MS));
  }

  private Duration lifetime() {
    Duration longest = limits.maxDuration();
    return longest.minusNanos((long) (longest.toNanos() * JITTER * RANDOM.nextDouble()));
  }

  private void admit(EventStream stream, String caller) {
    lock.lock();
    try {
      if (open.size() >= limits.maxStreams()) {
        throw exhausted("streams", limits.maxStreams());
      }
      if (caller != null) {
        if (callers.getOrDefault(caller, 0) >= limits.maxStreamsPerCaller()) {
          throw exhausted("streamsPerCaller", limits.maxStreamsPerCaller());
        }
        callers.merge(caller, 1, Integer::sum);
      }
      open.add(stream);
      if (stopping) {
        stream.end();
      }
    } finally {
      lock.unlock();
    }
  }

  private void release(EventStream stream, String caller) {
    lock.lock();
    try {
      open.remove(stream);
      if (caller != null) {
        callers.computeIfPresent(caller, (_, count) -> count == 1 ? null : count - 1);
      }
      ended.signalAll();
    } finally {
      lock.unlock();
    }
  }

  private static JsonRpcException exhausted(String limit, int max) {
    return new JsonRpcException.ProtocolError(
        ErrorCodes.EVENT_RESOURCE_EXHAUSTED,
        ErrorCodes.EVENT_RESOURCE_EXHAUSTED_MESSAGE,
        JsonNodeFactory.instance.objectNode().put("limit", limit).put("max", max));
  }

  /** Lets streams stay open; needed only after a {@link #shutdown}, when the server runs again. */
  public void start() {
    lock.lock();
    try {
      stopping = false;
    } finally {
      lock.unlock();
    }
  }

  /**
   * Ends every stream with its result, and until the next {@link #start} each new one right after
   * it has opened, so that its client goes on elsewhere. The engine sends a result once the stream
   * has ended, so the last ones may still be on their way when this returns.
   *
   * @param grace the longest to wait for the streams to end: a client that does not read holds its
   *     stream in a write
   */
  public void shutdown(Duration grace) throws InterruptedException {
    lock.lock();
    try {
      stopping = true;
      open.forEach(EventStream::end);
      long left = grace.toNanos();
      while (!open.isEmpty() && left > 0) {
        left = ended.awaitNanos(left);
      }
    } finally {
      lock.unlock();
    }
  }
}
