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
package org.jwcarman.clew.api.event;

import java.util.List;
import java.util.Objects;
import org.jwcarman.clew.api.ClewBeta;

/**
 * What one {@link ClewEventSource#read} returns: some occurrences, and the position to carry on
 * from. Create one with {@link #of}, {@link #more} or {@link #afterGap}; use the constructor for a
 * page after a gap that also has more waiting.
 *
 * <p>{@code next} may be any position that leaves nothing behind: no occurrence at or before it
 * matches the subscriber's arguments and is neither returned nor reported as a gap. The last
 * occurrence the source read and the last one that matched are both right. When none matched, it is
 * the feed's end, read before the query, and not the position the read started after: once the feed
 * is trimmed past that one, every poll would be a gap.
 *
 * <p><strong>Beta.</strong> This type implements {@code
 * modelcontextprotocol/ext-events@537c03d0815f422ce2b347651185164d53abbd32} and may change between
 * minor releases; see {@link ClewBeta}.
 *
 * @param <E> the event's payload type
 * @param <C> the type of a position in the feed
 * @param events the occurrences, in feed order; an unmodifiable copy, possibly empty
 * @param next the position to read after next time; never null
 * @param hasMore whether more occurrences are waiting after {@code next}: the client then polls
 *     again at once instead of waiting for the poll interval
 * @param truncated whether occurrences after the position asked for were passed over, because the
 *     feed no longer keeps them or because they are older than {@link
 *     ClewEventReadContext#notBefore()}: the client is told it may have missed some
 */
@ClewBeta
public record ClewEventPage<E, C>(
    List<ClewEventOccurrence<E>> events, C next, boolean hasMore, boolean truncated) {

  /**
   * Copies the events and checks that there is a next position.
   *
   * @throws NullPointerException if {@code next}, {@code events} or one of the events is null
   */
  public ClewEventPage {
    events = List.copyOf(events);
    Objects.requireNonNull(next, "a page needs a next position, even with no events");
  }

  /**
   * Returns a page that reaches the end of the feed, with no gap before it.
   *
   * @param events the occurrences, in feed order
   * @param next the position to read after next time; never null
   * @param <E> the event's payload type
   * @param <C> the type of a position in the feed
   * @return the page
   * @throws NullPointerException if {@code next}, {@code events} or one of the events is null
   */
  public static <E, C> ClewEventPage<E, C> of(List<ClewEventOccurrence<E>> events, C next) {
    return new ClewEventPage<>(events, next, false, false);
  }

  /**
   * Returns a page with no gap before it and more waiting after it, so the client polls again at
   * once.
   *
   * @param events the occurrences, in feed order
   * @param next the position to read after next time; never null
   * @param <E> the event's payload type
   * @param <C> the type of a position in the feed
   * @return the page
   * @throws NullPointerException if {@code next}, {@code events} or one of the events is null
   */
  public static <E, C> ClewEventPage<E, C> more(List<ClewEventOccurrence<E>> events, C next) {
    return new ClewEventPage<>(events, next, true, false);
  }

  /**
   * Returns a page that starts after a gap and reaches the end of the feed. Occurrences the client
   * had not read are gone from the feed, or were skipped because they are older than {@link
   * ClewEventReadContext#notBefore()}; the client is told it may have missed some.
   *
   * @param events the occurrences, in feed order
   * @param next the position to read after next time; never null
   * @param <E> the event's payload type
   * @param <C> the type of a position in the feed
   * @return the page
   * @throws NullPointerException if {@code next}, {@code events} or one of the events is null
   */
  public static <E, C> ClewEventPage<E, C> afterGap(List<ClewEventOccurrence<E>> events, C next) {
    return new ClewEventPage<>(events, next, false, true);
  }
}
