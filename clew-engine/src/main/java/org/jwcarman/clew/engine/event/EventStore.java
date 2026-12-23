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

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jwcarman.clew.api.ClewBeta;

/**
 * Where published events are kept, so that clients can poll for them or have them pushed. Each
 * event name is a log of its own: an append adds to its end, a read goes forward from a position,
 * and a trim drops its oldest events.
 *
 * <p><strong>Positions.</strong> A position is a string that the store encodes as it likes. Only
 * the store that made it can compare it: a caller keeps it and hands it back. It starts with the
 * store's name and a colon, as in {@code jdbc:41}, so that a store never takes the position of
 * another kind of store for its own, which would skip events with no sign of it. Within one log,
 * positions increase in the order the appends commit, so once a reader has seen a position, no
 * event ever appears at or before it. A store whose appends can commit in another order than they
 * took their positions must serialize them, or a reader that has gone past a gap never sees the
 * event that later fills it.
 *
 * <p><strong>Two times.</strong> {@link StoredEvent#occurredAt} is the publisher's, and is only
 * kept: it may be older than that of the event before. {@link StoredEvent#appendedAt} is the
 * store's, never decreases within a log, and is what {@link #read} and {@link #trim} go by.
 *
 * <p><strong>Several nodes.</strong> Nodes share a log by sharing the backend that holds it, each
 * through its own instance of the store. Everything above and below then holds for the log,
 * whichever nodes append, read and trim: one order of positions, append times that never decrease,
 * and a position from one node read on any other. An event whose append has returned, or whose
 * transaction has committed if the store {@linkplain #joinsTransactions joins} one, is seen by the
 * next {@link #head} and {@link #read} on every node. What does not hold is one clock: append times
 * come from clocks that may disagree, so a time given to {@code read} or {@code trim} is only as
 * exact as those clocks. A store that keeps its events in the JVM, as {@link InMemoryEventStore}
 * does, shares nothing: each node has logs and positions of its own.
 *
 * <p>A store is safe for concurrent use. An operation may throw any {@link RuntimeException} when
 * its backend fails.
 */
@ClewBeta
public interface EventStore {

  /**
   * Appends events, each to the log its name says. Events of one name take positions in the order
   * of the list; nothing is promised between names. If this throws and the store has not joined a
   * transaction that rolls back, some of the events may have been stored.
   *
   * @param events the events, in order
   */
  void append(List<NewEvent> events);

  /**
   * Returns the position of the newest event ever appended to a log, or the position before the
   * first event if there has been none. A read from it finds only what is appended later. Trimming
   * does not change it.
   *
   * @param name the event name
   * @return the position to start from now
   */
  String head(String name);

  /**
   * Returns the {@link #head} of each of these logs. The default asks for one after the other; a
   * store that can ask its backend once for all of them should. If one of them fails, this throws.
   *
   * @param names the event names, each once
   * @return the heads by name, with an entry for every name
   */
  default Map<String, String> heads(Collection<String> names) {
    return names.stream().collect(Collectors.toMap(Function.identity(), this::head));
  }

  /**
   * Runs {@code onAppend} soon after events are appended to a log, on whichever node, until the
   * subscription is closed. This is a hint and carries no event: it may come late, more often than
   * events do, or not at all, since clew also looks for new events by itself at every interval. A
   * store whose backend can tell its clients of an append should do so, and events then reach open
   * streams at once; the default never runs it.
   *
   * <p>When a hint comes, the events it is about must be there for {@link #read}. clew has one
   * subscription for each event that a node has streams of. It subscribes and closes on threads of
   * their own, so both may wait for the backend. If this throws, clew tries again later. A
   * subscription that is lost with its connection is the store's to restore.
   *
   * @param name the event name
   * @param onAppend safe to call from any thread; returns at once and does not throw
   * @return the subscription, which clew closes when it no longer follows the log
   */
  default EventSubscription subscribe(String name, Runnable onAppend) {
    return () -> {};
  }

  /** What {@link #subscribe} started. */
  @FunctionalInterface
  interface EventSubscription extends AutoCloseable {

    /** Ends it; a hint on its way may still come. Closing it again does nothing. */
    @Override
    void close();
  }

  /**
   * Reads the events after a position, starting at the later of that position and the first event
   * appended at or after {@code notBefore}. It returns {@code limit} events unless the log ends
   * first. A store that has to stop sooner, because its backend timed out, returns what it has,
   * with {@link EventRead#endOfLog endOfLog} false, and a reader reads on from {@link
   * EventRead#next}.
   *
   * <p>The read is {@linkplain EventRead#truncated truncated} when it missed at least one event
   * after {@code after}, because it was dropped or because {@code notBefore} skipped it. An event
   * that is dropped while the read runs is either returned or reported this way, never silently
   * missing.
   *
   * <p>A position that is past the head, or that the store cannot parse, comes from a store that
   * has since been replaced. The read then returns no events, is truncated and at the end of the
   * log, and continues from the head. No string makes it throw. One case goes undetected: when a
   * backend's log was dropped and created again, or restored from a backup, an old position that
   * the log has since reached again is read as the log's own.
   *
   * @param name the event name
   * @param after the position to read after, from {@link #head} or an earlier read
   * @param notBefore the earliest append time to return, inclusive, or null for no limit
   * @param limit the most events to return, at least 1
   * @return the events, and where to continue
   * @throws IllegalArgumentException if {@code limit} is less than 1
   */
  EventRead read(String name, String after, Instant notBefore, int limit);

  /**
   * Drops the events of a log that were appended before a time. Positions carry on from the {@link
   * #head} afterwards, even when nothing is left. Trimming twice does no harm, so every node may do
   * it. A store whose backend drops old events by itself, as a Kafka topic does, may do nothing.
   *
   * @param name the event name
   * @param appendedBefore the append time of the oldest event that may stay: the time is exclusive
   */
  void trim(String name, Instant appendedBefore);

  /**
   * Whether {@link #append} takes part in the caller's transaction, so that the events commit or
   * roll back with it. False by default: the events are stored at once, whatever becomes of the
   * transaction.
   */
  default boolean joinsTransactions() {
    return false;
  }
}
