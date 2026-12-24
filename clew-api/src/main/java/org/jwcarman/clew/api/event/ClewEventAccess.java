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
 * Decides who may subscribe to an event. Declare a bean of this type; clew matches it to the event
 * by its generic types. It is optional and works with every event, whether clew stores its
 * occurrences or a {@link ClewEventSource} supplies them. An event without one is open to every
 * caller who reaches the endpoint.
 *
 * <p>The check can be code, or a Spring Security annotation, which sees the arguments:
 *
 * <pre>{@code
 * @Component
 * class IncidentOpenedAccess implements ClewEventAccess<IncidentOpened, IncidentSubscription> {
 *   @Override
 *   @PreAuthorize("@teams.isMember(authentication, #subscription.team())")
 *   public boolean allows(IncidentSubscription subscription, ClewEventContext ctx) {
 *     return true;
 *   }
 * }
 * }</pre>
 *
 * <p>Write a check that relies on an annotation as a class, as above. A lambda or method reference
 * carries no annotations, not even those of the method it refers to, so only its code decides.
 * Startup fails for a lambda of an interface that extends this one.
 *
 * <p>A caller refused by an annotation that reads no argument (such as
 * {@code @PreAuthorize("hasRole('ONCALL')")}) does not see the event in {@code events/list}, and a
 * request for it is answered as if the event did not exist. Any other check needs the arguments, so
 * the event is listed and the request is refused.
 *
 * <p>To decide per occurrence, such as only the incidents of teams the caller can see, use a {@link
 * ClewEventPredicate}, or the query of a {@link ClewEventSource}.
 *
 * <p>Startup fails if an event has two access beans, if {@code E} is not a {@link ClewEvent} type,
 * if {@code S} is not the event's input, or if {@code allows} carries a security annotation that no
 * method-security proxy enforces.
 *
 * <p><strong>Beta.</strong> This type implements {@code
 * modelcontextprotocol/ext-events@537c03d0815f422ce2b347651185164d53abbd32} and may change between
 * minor releases; see {@link ClewBeta}.
 *
 * @param <E> the event's payload type, which matches the bean to its event
 * @param <S> the event's {@link ClewEvent#input()} record, or {@code Void} when it has none
 */
@ClewBeta
public interface ClewEventAccess<E, S> {

  /**
   * Returns whether the caller may subscribe with these arguments. It runs once per poll, after the
   * arguments are read and before any occurrence is. For a stream it runs when the stream opens,
   * and again at each heartbeat interval, 30 seconds by default, while it is open; a refusal then
   * ends the stream. The caller stays the one of the request that opened it.
   *
   * @param subscription the subscriber's arguments; null when the event takes none
   * @param ctx the poll or stream, with the caller's identity
   * @return false to refuse the caller; the client gets the JSON-RPC error -32024 (forbidden)
   */
  boolean allows(S subscription, ClewEventContext ctx);
}
