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
import org.jwcarman.clew.api.error.ClewExceptionTranslator;
import org.jwcarman.clew.api.error.ClewProtocolException;

/**
 * Supplies an event's occurrences from a feed the application already has, such as an outbox table,
 * a Kafka topic or an upstream service's change history. Declare a bean of this type; clew matches
 * it to the event by its generic types, and stores nothing for that event.
 *
 * <pre>{@code
 * @Component
 * class OrderShippedSource implements ClewEventSource<OrderShipped, OrderSubscription, Long> {
 *   @Override
 *   public Long head(OrderSubscription subscription, ClewEventContext ctx) {
 *     return outbox.latest();
 *   }
 *
 *   @Override
 *   public ClewEventPage<OrderShipped, Long> read(
 *       Long after, OrderSubscription subscription, ClewEventReadContext ctx) {
 *     long head = outbox.latest(); // before the query, so that no order is skipped
 *     if (after > head) { // a position from before the outbox was reset or restored
 *       return ClewEventPage.afterGap(List.of(), head);
 *     }
 *     // One more than asked for shows whether more are waiting.
 *     List<OrderOutbox.Row> rows =
 *         outbox.after(after, subscription.customerId(), ctx.maxEvents() + 1);
 *     boolean more = rows.size() > ctx.maxEvents();
 *     List<OrderOutbox.Row> page = more ? rows.subList(0, ctx.maxEvents()) : rows;
 *     var shipments = page.stream().map(OrderOutbox.Row::shipment).toList();
 *     long next = page.isEmpty() ? head : page.getLast().position();
 *     return more ? ClewEventPage.more(shipments, next) : ClewEventPage.of(shipments, next);
 *   }
 * }
 * }</pre>
 *
 * <p>Clients poll such an event; clew does not push it.
 *
 * <p>Here {@code OrderOutbox.Row} holds a position and the {@link ClewEventOccurrence} at it. A
 * source may ignore {@link ClewEventReadContext#notBefore()}, as this one does, because clew drops
 * what is older and reports the gap. Starting there instead only saves reading, and the source must
 * then report the gap.
 *
 * <p><strong>Gaps.</strong> Only the source knows when it passed over occurrences the client had
 * not read, because the feed no longer keeps them or because they are older than {@link
 * ClewEventReadContext#notBefore()}. It must then return a {@linkplain ClewEventPage#truncated()
 * truncated} page, or the client never learns that it missed some.
 *
 * <p><strong>Positions must follow commit order.</strong> A position assigned before its
 * transaction commits, such as an auto-increment id or an {@code updated_at} time, can become
 * visible after a higher one. A client already past it then never gets that occurrence, and nothing
 * reports the loss. Read from something ordered by commit: an outbox written in commit order, a
 * Kafka topic, change data capture or an upstream change feed.
 *
 * <p><strong>The position type.</strong> Clew writes a {@code C} as JSON with the application's
 * {@code JsonMapper}, seals it into the cursor the client holds, and reads it back for the next
 * poll. So {@code C} must be a concrete type the mapper can write and read back; startup fails for
 * a raw type, a wildcard or a type variable. Changing {@code C} while clients hold cursors needs a
 * type that the old JSON still reads into correctly, or a new event name.
 *
 * <p><strong>Filtering and access.</strong> The source applies the subscriber's arguments, and any
 * limit on what the caller may see, in its own query. A {@link ClewEventAccess} bean still decides
 * who may subscribe. Spring applies security annotations on this bean through its proxy, as on any
 * other bean, and startup fails if no proxy does. Startup fails if the event also has a {@link
 * ClewEventPredicate}, if it has two sources, if {@code E} is not a {@link ClewEvent} type, or if
 * {@code S} is not the event's input.
 *
 * <p><strong>Errors.</strong> An exception a source throws is handled as a handler's is. A {@link
 * ClewProtocolException} sends its own JSON-RPC error, and a {@link ClewExceptionTranslator} may
 * turn another exception into one. A Spring Security access denial that no translator handles gets
 * the error -32024 (forbidden). Any other exception is logged and the client gets only "Internal
 * error".
 *
 * <p><strong>Beta.</strong> This type implements {@code
 * modelcontextprotocol/ext-events@537c03d0815f422ce2b347651185164d53abbd32} and may change between
 * minor releases; see {@link ClewBeta}.
 *
 * @param <E> the event's payload type
 * @param <S> the event's {@link ClewEvent#input()} record, or {@code Void} when it has none
 * @param <C> the type of a position in the feed
 */
@ClewBeta
public interface ClewEventSource<E, S, C> {

  /**
   * Returns the feed's current end, where a new subscription starts: a {@link #read} after it
   * returns only what happens from now on. Clew also calls it when a client's cursor cannot be
   * used, and tells the client it may have missed occurrences.
   *
   * @param subscription the subscriber's arguments; null when the event takes none
   * @param ctx the poll, with the caller's identity
   * @return the position of the feed's end; never null, so an empty feed needs a position too
   */
  C head(S subscription, ClewEventContext ctx);

  /**
   * Returns the occurrences after a position, in feed order, that match the subscriber's arguments.
   *
   * <p>When nothing matches, go on from the feed's end, read before the query. A subscriber whose
   * position stays where it was gets a gap on every poll once the feed is trimmed past it.
   *
   * <p>The position may no longer fit the feed. If occurrences after it are no longer in the feed,
   * return what is left, in a {@linkplain ClewEventPage#truncated() truncated} page. If it is past
   * the feed's end, as after a database is reset or restored from a backup, return an empty
   * truncated page whose {@code next} is the end. Otherwise the client gets nothing, with no sign
   * of a loss, until the feed passes the old position.
   *
   * <p>Return at most {@link ClewEventReadContext#maxEvents()} of them, each with an id and a time.
   * More than that, or an occurrence without either, is a bug in the source: clew logs it, naming
   * the source, and the client gets an internal error. Clew drops an occurrence older than {@link
   * ClewEventReadContext#notBefore()} and tells the client of the gap; a source that leaves such
   * occurrences out itself must report the gap in the page.
   *
   * @param after the position to read after: one {@link #head} returned, or an earlier page's
   *     {@link ClewEventPage#next()}
   * @param subscription the subscriber's arguments; null when the event takes none
   * @param ctx the poll, with the caller's identity and the limits on what to return
   * @return the page; never null
   */
  ClewEventPage<E, C> read(C after, S subscription, ClewEventReadContext ctx);
}
