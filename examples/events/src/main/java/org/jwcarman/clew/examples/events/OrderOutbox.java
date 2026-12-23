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

import java.time.OffsetDateTime;
import java.util.List;
import org.jwcarman.clew.api.event.ClewEventOccurrence;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * The outbox table of shipments (schema.sql). A row's position must follow commit order, or a
 * poller already past a position could miss a row committed late. An identity column does not do
 * that: it numbers a row before its transaction commits. So each writer first updates the one
 * counter row, which locks it until the writer commits.
 *
 * <p>The cost: every transaction that ships an order waits for the one before it to commit.
 */
@Repository
public class OrderOutbox {

  /** One shipment, at its position in the outbox. */
  record Row(long position, ClewEventOccurrence<OrderShipped> shipment) {}

  private final JdbcClient jdbc;

  OrderOutbox(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Records a shipment. In a real application, in the transaction that ships the order, as its last
   * step, so that the lock is held no longer than it has to be.
   */
  @Transactional
  public void add(String orderId, String customerId) {
    jdbc.sql("UPDATE order_outbox_position SET last_position = last_position + 1").update();
    jdbc.sql(
            """
            INSERT INTO order_outbox (outbox_position, order_id, customer_id, shipped_at)
            VALUES (?, ?, ?, CURRENT_TIMESTAMP)
            """)
        .params(latest(), orderId, customerId)
        .update();
  }

  /** The position of the newest shipment; 0 before the first. */
  long latest() {
    return jdbc.sql("SELECT last_position FROM order_outbox_position").query(Long.class).single();
  }

  /** The customer's shipments after a position, oldest first. */
  List<Row> after(long position, String customerId, int limit) {
    return jdbc.sql(
            """
            SELECT outbox_position, order_id, customer_id, shipped_at FROM order_outbox
            WHERE outbox_position > ? AND customer_id = ?
            ORDER BY outbox_position FETCH FIRST ? ROWS ONLY
            """)
        .params(position, customerId, limit)
        .query((rows, _) ->
            new Row(
                rows.getLong("outbox_position"),
                // The id must stay the same however often the row is read: clients dedupe by it.
                ClewEventOccurrence.of(
                    "shipment-" + rows.getLong("outbox_position"),
                    rows.getObject("shipped_at", OffsetDateTime.class).toInstant(),
                    new OrderShipped(rows.getString("order_id"), rows.getString("customer_id")))))
        .list();
  }
}
