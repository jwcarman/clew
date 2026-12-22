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

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.examples.support.McpTestClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;

/** The default profile: the in-memory store and an in-memory H2 outbox, so it needs only Java. */
class EventsExampleTest extends RunningAppScenarios {

  @Autowired private JdbcClient jdbc;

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
