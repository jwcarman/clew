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

package org.jwcarman.clew.examples.events;

import java.util.List;
import org.jwcarman.clew.api.event.ClewEventContext;
import org.jwcarman.clew.api.event.ClewEventPage;
import org.jwcarman.clew.api.event.ClewEventReadContext;
import org.jwcarman.clew.api.event.ClewEventSource;
import org.springframework.stereotype.Component;

/**
 * Serves {@code order_shipped} from the outbox. A cursor is an outbox position. The source filters
 * by the subscriber's arguments itself, and ignores {@link ClewEventReadContext#notBefore()}: clew
 * drops what is older and tells the client. The outbox is never trimmed; {@link SecurityConfig}
 * says who may follow which customer.
 */
@Component
public class OrderShippedSource implements ClewEventSource<OrderShipped, OrderSubscription, Long> {

  private final OrderOutbox outbox;

  OrderShippedSource(OrderOutbox outbox) {
    this.outbox = outbox;
  }

  @Override
  public Long head(OrderSubscription subscription, ClewEventContext ctx) {
    return outbox.latest();
  }

  @Override
  public ClewEventPage<OrderShipped, Long> read(
      Long after, OrderSubscription subscription, ClewEventReadContext ctx) {
    long head = outbox.latest(); // before the query, so that no order is skipped
    if (after > head) { // a position from before the outbox was reset or restored
      return ClewEventPage.afterGap(List.of(), head);
    }
    // One more than asked for shows whether more are waiting.
    List<OrderOutbox.Row> rows =
        outbox.after(after, subscription.customerId(), ctx.maxEvents() + 1);
    boolean more = rows.size() > ctx.maxEvents();
    List<OrderOutbox.Row> page = more ? rows.subList(0, ctx.maxEvents()) : rows;
    var shipments = page.stream().map(OrderOutbox.Row::shipment).toList();
    long next = page.isEmpty() ? head : page.getLast().position();
    return more ? ClewEventPage.more(shipments, next) : ClewEventPage.of(shipments, next);
  }
}
