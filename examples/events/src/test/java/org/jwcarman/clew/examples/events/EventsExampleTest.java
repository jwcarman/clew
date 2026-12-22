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

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.event.ClewEventPage;
import org.jwcarman.clew.api.event.ClewEventReadContext;
import org.jwcarman.clew.examples.support.McpTestClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;

/** The default profile: the in-memory store and an in-memory H2 outbox, so it needs only Java. */
class EventsExampleTest extends RunningAppScenarios {

  @Autowired private JdbcClient jdbc;
  @Autowired private OrderOutbox outbox;
  @Autowired private OrderShippedSource source;

  private record Poll(ClewIdentity identity, int maxEvents, Optional<Instant> notBefore)
      implements ClewEventReadContext {}

  /**
   * Else, once old rows are removed, its position would be before the first, a gap at each poll.
   */
  @Test
  void a_subscriber_without_orders_goes_on_from_the_end_of_the_outbox() {
    long before = outbox.latest();
    outbox.add("B-1", "bob");

    ClewEventPage<OrderShipped, Long> page =
        source.read(
            before,
            new OrderSubscription("alice"),
            new Poll(ClewIdentity.ANONYMOUS, 10, Optional.empty()));

    assertThat(page).isEqualTo(ClewEventPage.of(List.of(), before + 1));
  }

  @Test
  void a_cursor_past_the_end_of_the_outbox_is_a_gap() {
    McpTestClient alice = caller("alice");
    Map<String, Object> mine = Map.of("customerId", "alice");
    ship(alice, "A-1", "alice");
    String cursor = head(alice, "order_shipped", mine);
    // As after the database is reset or restored from a backup.
    jdbc.sql("DELETE FROM order_outbox").update();
    jdbc.sql("UPDATE order_outbox_position SET last_position = 0").update();

    JsonNode result = poll(alice, "order_shipped", mine, cursor);

    assertThat(result.path("truncated").asBoolean()).isTrue();
    assertThat(result.path("events")).isEmpty();
  }
}
