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

import org.jwcarman.clew.api.ClewBeta;

/**
 * Decides which occurrences of an event a subscriber gets. Declare a bean of this type; clew
 * matches it to the event by its generic types. It replaces clew's own equality filter (see {@link
 * ClewEvent#input()}) entirely, so the predicate alone says what the arguments mean.
 *
 * <p>With the records {@link ClewEvent} shows, this one reads the severity as a minimum:
 *
 * <pre>{@code
 * @Component
 * class AtLeastAsSevere implements ClewEventPredicate<IncidentOpened, IncidentSubscription> {
 *   @Override
 *   public boolean accepts(
 *       IncidentOpened event, IncidentSubscription subscription, ClewEventContext ctx) {
 *     return event.team().equals(subscription.team())
 *         && subscription.severity()
 *             .map(minimum -> event.severity().compareTo(minimum) >= 0)
 *             .orElse(true);
 *   }
 * }
 * }</pre>
 *
 * <p>This is also the place to hide single occurrences from a caller, because only here are the
 * caller and the occurrence both known. Whether the caller may subscribe at all is for {@link
 * ClewEventAccess}.
 *
 * <p>Startup fails if an event has two predicates, if {@code E} is not a {@link ClewEvent} type, if
 * {@code S} is not the event's input, or if the event has a {@link ClewEventSource}, which filters
 * in its own query.
 *
 * <p><strong>Beta.</strong> This type implements {@code
 * modelcontextprotocol/ext-events@537c03d0815f422ce2b347651185164d53abbd32} and may change between
 * minor releases; see {@link ClewBeta}.
 *
 * @param <E> the event's payload type
 * @param <S> the event's {@link ClewEvent#input()} record, or {@code Void} when it has none
 */
@ClewBeta
public interface ClewEventPredicate<E, S> {

  /**
   * Returns whether the subscriber gets this occurrence. It runs for every stored occurrence a poll
   * reads, so keep it fast and in memory: look up what the caller may see once, not per occurrence.
   * To leave an occurrence out, return false; do not throw.
   *
   * <p>A primitive component added or changed to a primitive since an occurrence was stored may
   * read as 0 or false from it, when the component is in a nested record or its type may leave it
   * out of the JSON; use a boxed or {@code Optional} type to tell.
   *
   * @param event the occurrence's payload
   * @param subscription the subscriber's arguments; null when the event takes none
   * @param ctx the poll, with the caller's identity
   * @return true to send the occurrence, false to leave it out
   */
  boolean accepts(E event, S subscription, ClewEventContext ctx);
}
