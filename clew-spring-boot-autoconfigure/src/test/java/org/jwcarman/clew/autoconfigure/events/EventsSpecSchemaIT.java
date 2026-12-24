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
package org.jwcarman.clew.autoconfigure.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Instant;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.jwcarman.clew.api.event.ClewEventOccurrence;
import org.jwcarman.clew.autoconfigure.events.wire.WireApp;
import org.jwcarman.clew.autoconfigure.events.wire.WireApp.Heartbeat;
import org.jwcarman.clew.autoconfigure.events.wire.WireApp.ParcelDelayed;
import org.jwcarman.clew.model.ResultType;
import org.jwcarman.clew.model.event.EventOccurrence;
import org.jwcarman.clew.model.event.EventStreamActive;
import org.jwcarman.clew.model.event.EventStreamError;
import org.jwcarman.clew.model.event.EventStreamError.ErrorObject;
import org.jwcarman.clew.model.event.EventStreamHeartbeat;
import org.jwcarman.clew.model.event.StreamEventsResult;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.slf4j.bridge.SLF4JBridgeHandler;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationEventPublisher;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * What clew answers over HTTP, validated against the Events extension's own schema, pinned under
 * {@code ext-events/537c03d}. The official conformance suite has no events scenarios, so this is
 * the check of clew's wire format against the specification.
 */
@SpringBootTest(
    classes = WireApp.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.main.banner-mode=off",
      "spring.main.log-startup-info=false",
      "server.address=127.0.0.1",
      "clew.events.enabled=true",
      "clew.events.store=memory"
    })
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EventsSpecSchemaIT {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String EVENTS = "io.modelcontextprotocol/events";

  private static final JsonNode SPEC = spec();

  @BeforeAll
  static void routeJulToLogback() {
    // Tomcat logs through java.util.logging; route it to logback, where the test config mutes it.
    SLF4JBridgeHandler.removeHandlersForRootLogger();
    SLF4JBridgeHandler.install();
  }

  @AfterAll
  static void restoreJul() {
    SLF4JBridgeHandler.uninstall();
  }

  @LocalServerPort private int port;

  @Autowired private ApplicationEventPublisher publisher;

  private final HttpClient http = HttpClient.newHttpClient();

  @AfterEach
  void closeClient() {
    http.close();
  }

  // ---------------------------------------------------------------- the schema

  private static JsonNode spec() {
    try (InputStream in =
        Objects.requireNonNull(
            EventsSpecSchemaIT.class.getResourceAsStream("/ext-events/537c03d/schema.json"))) {
      return JSON.readTree(in);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /**
   * Asserts that {@code value} is valid as the schema's {@code $defs} entry {@code name}, formats
   * such as {@code date-time} included. A name the schema does not define fails.
   */
  private static void assertMatches(String name, JsonNode value) {
    assertThat(SPEC.path("$defs").has(name)).as("the schema defines %s", name).isTrue();
    ObjectNode root = (ObjectNode) SPEC.deepCopy();
    root.put("$ref", "#/$defs/" + name);
    assertValid(root, value, name);
  }

  private static void assertValid(JsonNode root, JsonNode value, String name) {
    // A registry of its own: every root made from the extension's schema has the same $id.
    Schema schema =
        SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(root);
    assertThat(
            schema.validate(
                JSON.writeValueAsString(value),
                InputFormat.JSON,
                context -> context.executionConfig(config -> config.formatAssertionsEnabled(true))))
        .as("%s as %s", value, name)
        .isEmpty();
  }

  // ---------------------------------------------------------------- requests

  /** Sends one JSON-RPC request over HTTP and returns the response body. */
  private JsonNode send(String method, ObjectNode params) {
    try {
      JsonNode response =
          JSON.readTree(http.send(request(method, params), BodyHandlers.ofString()).body());
      assertThat(response.required("id").intValue()).isEqualTo(1);
      return response;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  /** One JSON-RPC request with its routing headers. */
  private HttpRequest request(String method, ObjectNode params) {
    ObjectNode meta = params.putObject("_meta");
    meta.put("io.modelcontextprotocol/protocolVersion", ProtocolVersion.CURRENT);
    meta.putObject("io.modelcontextprotocol/clientCapabilities")
        .putObject("extensions")
        .putObject(EVENTS);
    ObjectNode body = JSON.createObjectNode();
    body.put("jsonrpc", "2.0");
    body.put("id", 1);
    body.put("method", method);
    body.set("params", params);
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .header("MCP-Protocol-Version", ProtocolVersion.CURRENT)
            .header("Mcp-Method", method)
            .POST(BodyPublishers.ofString(JSON.writeValueAsString(body)));
    if (params.has("name")) {
      request.header("Mcp-Name", params.required("name").stringValue());
    }
    return request.build();
  }

  private static ObjectNode params(String json) {
    return (ObjectNode) JSON.readTree(json);
  }

  private static ObjectNode pollParams(String name, String cursor) {
    return JSON.createObjectNode().put("name", name).put("cursor", cursor);
  }

  private JsonNode listed() {
    return send("events/list", params("{}")).required("result").required("events");
  }

  /** The schema that {@code events/list} gives for an event's data. */
  private JsonNode payloadSchema(String name) {
    return listed()
        .valueStream()
        .filter(event -> event.required("name").stringValue().equals(name))
        .findFirst()
        .orElseThrow()
        .required("payloadSchema");
  }

  /**
   * Polls, asserts that the response matches the extension's schema and each event's data the
   * event's own, and returns the result.
   */
  private JsonNode poll(ObjectNode params) {
    JsonNode response = send("events/poll", params);
    assertMatches("PollEventsResultResponse", response);
    JsonNode result = response.required("result");
    assertMatches("PollEventsResult", result);
    assertThat(result.required("resultType").stringValue()).isEqualTo("complete");
    for (JsonNode event : result.required("events")) {
      String name = event.required("name").stringValue();
      assertValid(payloadSchema(name), event.required("data"), name + "'s payloadSchema");
    }
    return result;
  }

  private static String cursor(JsonNode result) {
    return result.required("cursor").stringValue();
  }

  private JsonNode error(String method, String params) {
    JsonNode response = send(method, params(params));
    assertMatches("JSONRPCErrorResponse", response);
    return response.required("error");
  }

  // ---------------------------------------------------------------- tests

  @Test
  void events_list_result_matches_ListEventsResult() {
    JsonNode response = send("events/list", params("{}"));

    assertMatches("ListEventsResultResponse", response);
    JsonNode result = response.required("result");
    assertMatches("ListEventsResult", result);
    assertThat(result.required("resultType").stringValue()).isEqualTo("complete");
    assertThat(result.required("events").valueStream())
        .allSatisfy(event ->
            assertThat(event.required("delivery"))
                .hasToString(
                    event.required("name").stringValue().equals("stock_low")
                        ? "[\"poll\"]"
                        : "[\"poll\",\"push\"]"));
    assertThat(result.required("events").valueStream())
        .extracting(event -> event.required("name").stringValue())
        .containsExactly("heartbeat", "parcel_delayed", "stock_low", "vault_opened");
    JsonNode full = result.required("events").get(1);
    assertThat(full.propertyNames())
        .contains("title", "description", "delivery", "inputSchema", "payloadSchema");
    assertThat(full.required("inputSchema").required("properties").has("carrier")).isTrue();
  }

  @Test
  void poll_results_match_PollEventsResult() {
    // A null cursor, and no arguments member at all, then an empty arguments object.
    JsonNode start = poll(pollParams("parcel_delayed", null));
    assertThat(start.required("events")).isEmpty();
    assertThat(start.required("nextPollMs").longValue()).isEqualTo(7000);
    ObjectNode empty = pollParams("heartbeat", null);
    empty.putObject("arguments");
    String heartbeats = cursor(poll(empty));

    // Events behind a filter argument, with maxAgeMs and maxEvents; one is left over.
    ObjectNode byCarrier = pollParams("parcel_delayed", null);
    byCarrier.putObject("arguments").put("carrier", "acme");
    String filtered = cursor(poll(byCarrier.deepCopy()));
    publisher.publishEvent(new ParcelDelayed("p-1", "acme", Optional.of("snow")));
    publisher.publishEvent(new ParcelDelayed("p-2", "other", Optional.empty()));
    publisher.publishEvent(
        ClewEventOccurrence.of(
            "p-3-late",
            Instant.parse("2026-12-22T10:15:30.123456789Z"),
            new ParcelDelayed("p-3", "acme", Optional.empty())));
    ObjectNode one = byCarrier.deepCopy();
    one.put("cursor", filtered).put("maxAgeMs", 3_600_000).put("maxEvents", 1);
    JsonNode first = poll(one);
    assertThat(first.required("events")).hasSize(1);
    assertThat(first.required("hasMore").booleanValue()).isTrue();
    ObjectNode rest = byCarrier.deepCopy();
    rest.put("cursor", cursor(first));
    JsonNode second = poll(rest);
    assertThat(second.required("events").valueStream())
        .extracting(event -> event.required("eventId").stringValue())
        .containsExactly("p-3-late");
    assertThat(second.required("hasMore").booleanValue()).isFalse();

    publisher.publishEvent(new Heartbeat(1));
    assertThat(poll(pollParams("heartbeat", heartbeats)).required("events")).hasSize(1);

    // A cursor that does not open: truncated, from now.
    JsonNode truncated = poll(pollParams("heartbeat", "not-a-cursor"));
    assertThat(truncated.required("truncated").booleanValue()).isTrue();

    // The application's own source: its head, then a page with more to come.
    ObjectNode warehouse = pollParams("stock_low", null);
    warehouse.putObject("arguments").put("warehouse", "north");
    ObjectNode read = warehouse.deepCopy();
    read.put("cursor", cursor(poll(warehouse))).put("maxEvents", 2);
    JsonNode sourced = poll(read);
    assertThat(sourced.required("events")).hasSize(2);
    assertThat(sourced.required("hasMore").booleanValue()).isTrue();
  }

  @Test
  void each_error_matches_its_error_shape() {
    JsonNode notFound = error("events/poll", "{\"name\":\"no_such_event\"}");
    assertMatches("NotFoundError", notFound);
    assertThat(notFound.required("data").required("kind").stringValue()).isEqualTo("event");

    JsonNode forbidden = error("events/poll", "{\"name\":\"vault_opened\"}");
    assertMatches("ForbiddenError", forbidden);

    JsonNode unsupported =
        error("events/stream", "{\"name\":\"stock_low\",\"arguments\":{\"warehouse\":\"north\"}}");
    assertMatches("UnsupportedError", unsupported);

    // The schema has no definition of its own for invalid params; this is JSON-RPC's error.
    JsonNode invalid =
        error("events/poll", "{\"name\":\"parcel_delayed\",\"arguments\":{\"carrier\":5}}");
    assertMatches("Error", invalid);
    assertThat(invalid.required("code").intValue()).isEqualTo(-32602);
  }

  @Test
  void a_stream_sends_what_the_schema_says() throws Exception {
    HttpRequest open = request("events/stream", pollParams("parcel_delayed", null));
    try (Stream<String> lines = http.send(open, BodyHandlers.ofLines()).body()) {
      Iterator<JsonNode> messages =
          lines
              .filter(line -> line.startsWith("data: "))
              .map(line -> JSON.readTree(line.substring(6)))
              .iterator();

      JsonNode active = messages.next();
      assertMatches("EventsActiveNotification", active);
      publisher.publishEvent(new ParcelDelayed("p-1", "acme", Optional.of("snow")));

      JsonNode event = messages.next();
      assertMatches("EventNotification", event);
      assertValid(
          payloadSchema("parcel_delayed"),
          event.required("params").required("data"),
          "parcel_delayed's payloadSchema");
    }
  }

  /** The messages of a stream, as clew's wire types write them. */
  @ParameterizedTest
  @MethodSource
  void each_message_of_a_stream_matches_its_type(String type, Record message) {
    assertMatches(type, JSON.valueToTree(message));
  }

  static Stream<Arguments> each_message_of_a_stream_matches_its_type() {
    Map<String, Object> number = streamMeta(JSON.getNodeFactory().numberNode(7));
    Map<String, Object> string = streamMeta(JSON.getNodeFactory().stringNode("sub-7"));
    ObjectNode data = JSON.createObjectNode().put("parcel", "p-1");
    ErrorObject internal = new ErrorObject(-32603, "Internal error", null);
    ErrorObject withData = new ErrorObject(-32024, "Forbidden", data);
    return Stream.of(
        arguments("EventsActiveNotificationParams", new EventStreamActive("c", true, 5000, number)),
        arguments("EventsActiveNotificationParams", new EventStreamActive("c", false, 1, string)),
        arguments(
            "EventNotificationParams",
            new EventOccurrence("e", "parcel_delayed", "2026-12-22T10:15:30Z", data, "c", number)),
        arguments("EventsHeartbeatNotificationParams", new EventStreamHeartbeat("c", number)),
        arguments("EventsErrorNotificationParams", new EventStreamError(internal, number)),
        arguments("EventsErrorNotificationParams", new EventStreamError(withData, string)),
        arguments("StreamEventsResult", new StreamEventsResult(number, ResultType.COMPLETE)));
  }

  private static Map<String, Object> streamMeta(JsonNode requestId) {
    return Map.of("io.modelcontextprotocol/subscriptionId", requestId);
  }

  @Test
  void the_discover_entry_is_an_empty_object() {
    JsonNode entry =
        send("server/discover", params("{}"))
            .required("result")
            .required("capabilities")
            .required("extensions")
            .required(EVENTS);

    assertMatches("EventsCapability", entry);
    assertThat(entry.isObject()).isTrue();
    assertThat(entry).isEmpty();
  }
}
