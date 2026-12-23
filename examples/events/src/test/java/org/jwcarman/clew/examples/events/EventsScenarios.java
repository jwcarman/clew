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

import java.net.URI;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.jwcarman.clew.examples.support.McpResponse;
import org.jwcarman.clew.examples.support.McpTestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * What the example does, whatever store keeps the events: run against the app over each store, and
 * against its native image. Every test starts at the head and uses its own ids, so events other
 * tests left in a shared store do not show.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
abstract class EventsScenarios {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  // The example's demo password (SecurityConfig): it protects nothing.
  private static final String PASSWORD = "local-only";
  private static final String INCIDENT_OPENED = "incident_opened";
  private static final String ORDER_SHIPPED = "order_shipped";

  /** The MCP endpoint of the running app. */
  protected abstract URI mcpUri();

  @Test
  void opening_an_incident_is_polled_by_its_team_only() {
    McpTestClient alice = caller("alice");
    McpTestClient bob = caller("bob");
    Map<String, Object> payments = Map.of("team", "payments");
    Map<String, Object> search = Map.of("team", "search");
    String aliceCursor = head(alice, INCIDENT_OPENED, payments);
    String bobCursor = head(bob, INCIDENT_OPENED, search);
    String id = "INC-" + UUID.randomUUID();

    openIncident(alice, id, "payments", "HIGH");

    assertThat(ids(poll(alice, INCIDENT_OPENED, payments, aliceCursor), "incidentId"))
        .containsExactly(id);
    assertThat(ids(poll(bob, INCIDENT_OPENED, search, bobCursor), "incidentId")).isEmpty();
    assertThat(errorCode(bob, INCIDENT_OPENED, payments)).isEqualTo(-32024);
  }

  @Test
  void a_severity_means_that_severity_or_worse() {
    McpTestClient alice = caller("alice");
    Map<String, Object> serious = Map.of("team", "payments", "severity", "MEDIUM");
    String cursor = head(alice, INCIDENT_OPENED, serious);
    String low = "INC-" + UUID.randomUUID();
    String medium = "INC-" + UUID.randomUUID();
    String high = "INC-" + UUID.randomUUID();

    openIncident(alice, low, "payments", "LOW");
    openIncident(alice, medium, "payments", "MEDIUM");
    openIncident(alice, high, "payments", "HIGH");
    openIncident(alice, "INC-" + UUID.randomUUID(), "search", "HIGH");

    assertThat(ids(poll(alice, INCIDENT_OPENED, serious, cursor), "incidentId"))
        .containsExactly(medium, high);
  }

  @Test
  @Timeout(30)
  void an_incident_is_pushed_to_an_open_stream() {
    McpTestClient alice = caller("alice");
    ObjectNode params = params(INCIDENT_OPENED, Map.of("team", "payments"), null);
    String id = "INC-" + UUID.randomUUID();

    try (Stream<JsonNode> stream = alice.stream("events/stream", INCIDENT_OPENED, params)) {
      Iterator<JsonNode> messages = stream.iterator();
      assertThat(messages.next().path("method").asString())
          .isEqualTo("notifications/events/active");
      openIncident(alice, "INC-" + UUID.randomUUID(), "search", "HIGH");
      openIncident(alice, id, "payments", "HIGH");

      JsonNode pushed = messages.next();
      assertThat(pushed.path("method").asString()).isEqualTo("notifications/events/event");
      assertThat(pushed.at("/params/data/incidentId").asString()).isEqualTo(id);
    }
  }

  @Test
  void orders_are_read_from_the_outbox_source() {
    McpTestClient alice = caller("alice");
    Map<String, Object> mine = Map.of("customerId", "alice");
    String cursor = head(alice, ORDER_SHIPPED, mine);
    String first = "A-" + UUID.randomUUID();
    String second = "A-" + UUID.randomUUID();

    ship(alice, first, "alice");
    ship(alice, "B-" + UUID.randomUUID(), "bob");
    ship(alice, second, "alice");

    JsonNode page = poll(alice, ORDER_SHIPPED, mine, cursor, 1);
    assertThat(ids(page, "orderId")).containsExactly(first);
    assertThat(page.path("hasMore").asBoolean()).isTrue();
    JsonNode rest = poll(alice, ORDER_SHIPPED, mine, page.path("cursor").asString());
    assertThat(ids(rest, "orderId")).containsExactly(second);
    assertThat(rest.path("hasMore").asBoolean()).isFalse();
  }

  @Test
  void a_customers_orders_are_followed_by_that_customer_only() {
    McpTestClient bob = caller("bob");

    assertThat(errorCode(bob, ORDER_SHIPPED, Map.of("customerId", "alice"))).isEqualTo(-32024);
  }

  @Test
  void a_caller_without_oncall_is_forbidden() {
    McpTestClient carol = caller("carol");

    assertThat(errorCode(carol, INCIDENT_OPENED, Map.of("team", "payments"))).isEqualTo(-32024);
  }

  protected final McpTestClient caller(String user) {
    return new McpTestClient(mcpUri()).withBasicAuth(user, PASSWORD);
  }

  protected static void ship(McpTestClient client, String orderId, String customerId) {
    McpResponse response =
        client.callTool("ship_order", Map.of("orderId", orderId, "customerId", customerId));
    assertThat(response.result().path("isError").asBoolean()).as(response.toString()).isFalse();
  }

  private static void openIncident(McpTestClient client, String id, String team, String severity) {
    McpResponse response =
        client.callTool(
            "open_incident",
            Map.of("incidentId", id, "team", team, "severity", severity, "summary", "DB down"));
    assertThat(response.result().path("isError").asBoolean()).as(response.toString()).isFalse();
  }

  private static McpResponse send(
      McpTestClient client,
      String event,
      Map<String, Object> arguments,
      String cursor,
      int maxEvents) {
    ObjectNode params = params(event, arguments, cursor);
    if (maxEvents > 0) {
      params.put("maxEvents", maxEvents);
    }
    return client.send("events/poll", event, params);
  }

  private static ObjectNode params(String event, Map<String, Object> arguments, String cursor) {
    ObjectNode params = JSON.createObjectNode();
    params.put("name", event);
    params.set("arguments", JSON.valueToTree(arguments));
    params.put("cursor", cursor);
    return params;
  }

  protected static JsonNode poll(
      McpTestClient client, String event, Map<String, Object> arguments, String cursor) {
    return poll(client, event, arguments, cursor, 0);
  }

  private static JsonNode poll(
      McpTestClient client,
      String event,
      Map<String, Object> arguments,
      String cursor,
      int maxEvents) {
    McpResponse response = send(client, event, arguments, cursor, maxEvents);
    assertThat(response.error().isMissingNode()).as(response.toString()).isTrue();
    return response.result();
  }

  /** The cursor of a first poll, which starts from now. */
  protected static String head(McpTestClient client, String event, Map<String, Object> arguments) {
    return poll(client, event, arguments, null).path("cursor").asString();
  }

  private static int errorCode(McpTestClient client, String event, Map<String, Object> arguments) {
    return send(client, event, arguments, null, 0).error().path("code").asInt();
  }

  private static List<String> ids(JsonNode result, String field) {
    return result
        .path("events")
        .valueStream()
        .map(event -> event.path("data").path(field).asString())
        .toList();
  }
}
