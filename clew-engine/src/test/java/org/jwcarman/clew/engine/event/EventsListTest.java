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
package org.jwcarman.clew.engine.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.ClewClaims;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.event.ClewEventAccess;
import org.jwcarman.clew.api.event.ClewEventContext;
import org.jwcarman.clew.engine.RecordingSink;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.access.HandlerGate;
import org.jwcarman.clew.engine.access.SubjectGate;
import org.jwcarman.clew.engine.dispatch.MethodHandler;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.encryption.EncryptionKeys;
import org.jwcarman.clew.engine.encryption.Sealer;
import org.jwcarman.clew.engine.handler.ExceptionTranslators;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.observe.ClewObservations;
import org.jwcarman.clew.engine.tool.ToolSchemaGenerator;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EventsListTest {

  record IncidentOpened(String id, String team) {}

  record ByTeam(String team) {}

  record OrderShipped(String orderId) {}

  static class IncidentAccess implements ClewEventAccess<IncidentOpened, ByTeam> {
    @Override
    public boolean allows(ByTeam subscription, ClewEventContext ctx) {
      throw new AssertionError("a list has no arguments to check");
    }
  }

  /** Decides as {@code decision} does, for every caller. */
  private static HandlerGate gate(BooleanSupplier decision) {
    return new HandlerGate() {
      @Override
      public boolean permits(ClewIdentity caller) {
        return decision.getAsBoolean();
      }

      @Override
      public Object invoke(ClewIdentity caller, boolean taskRun, Supplier<Object> proceed) {
        return proceed.get();
      }
    };
  }

  private static final ClewIdentity ALICE = new ClewIdentity(null, "alice", ClewClaims.NONE);
  private static final ClewIdentity BOB = new ClewIdentity(null, "bob", ClewClaims.NONE);
  private static final String INCIDENT_JSON =
      "{\"name\":\"incident_opened\",\"title\":\"Incident opened\","
          + "\"description\":\"An incident was opened\",\"delivery\":[\"poll\"],"
          + "\"inputSchema\":{\"type\":\"object\",\"properties\":{\"team\":{\"type\":\"string\"}},"
          + "\"required\":[\"team\"],\"additionalProperties\":false},"
          + "\"payloadSchema\":{\"type\":\"object\",\"properties\":{\"id\":{\"type\":\"string\"},"
          + "\"team\":{\"type\":\"string\"}},\"required\":[\"id\",\"team\"]}}";
  private static final String ORDER_JSON =
      "{\"name\":\"order_shipped\",\"description\":\"An order was shipped\","
          + "\"delivery\":[\"poll\"],"
          + "\"inputSchema\":{\"type\":\"object\",\"properties\":{},"
          + "\"additionalProperties\":false},"
          + "\"payloadSchema\":{\"type\":\"object\","
          + "\"properties\":{\"orderId\":{\"type\":\"string\"}},\"required\":[\"orderId\"]}}";

  private final JsonMapper wire = JsonRpcCodec.wireMapper();
  private final MethodRegistry methods = new MethodRegistry();

  /** Events declared out of name order; {@code incidents} is the gate of the incident event. */
  private MethodHandler listing(HandlerGate incidents) {
    EventDeclaration order =
        new EventDeclaration(
            OrderShipped.class,
            "order_shipped",
            null,
            "An order was shipped",
            Void.class,
            Duration.ofHours(1),
            Duration.ofSeconds(30),
            null,
            null,
            null,
            null);
    EventDeclaration incident =
        new EventDeclaration(
            IncidentOpened.class,
            "incident_opened",
            "Incident opened",
            "An incident was opened",
            ByTeam.class,
            Duration.ofHours(1),
            Duration.ofSeconds(30),
            EventBeans.of(new IncidentAccess(), ByTeam.class),
            null,
            null,
            null);
    register(List.of(order, incident), incidents);
    return methods.find("events/list").orElseThrow();
  }

  private void register(List<EventDeclaration> declarations, HandlerGate gate) {
    JsonMapper binding = JsonMapper.builder().build();
    ToolSchemaGenerator schemas = new ToolSchemaGenerator(binding);
    EventCatalog catalog = EventCatalog.of(declarations, schemas, (handler, bean) -> gate);
    HandlerFailures failures =
        new HandlerFailures(new ExceptionTranslators(List.of()), wire, binding);
    Clock clock = Clock.systemUTC();
    EventCursors cursors = new EventCursors(new Sealer(EncryptionKeys.ephemeral()), wire);
    EventSettings settings = new EventSettings(100, 1000, 10_000);
    HostedPoll hosted =
        new HostedPoll(
            new InMemoryEventStore(clock, 1),
            cursors,
            settings,
            binding,
            clock,
            failures,
            ClewObservations.NOOP);
    SourcedPoll sourced =
        new SourcedPoll(cursors, settings, binding, clock, failures, ClewObservations.NOOP);
    new EventHandlers(
            catalog, hosted, sourced, wire, binding, failures, ClewObservations.NOOP, null)
        .registerWith(methods);
  }

  private String list(MethodHandler handler, ClewIdentity caller) {
    JsonNode result =
        handler.handle(null, new RequestContext(null, caller, null, null), new RecordingSink());
    return wire.writeValueAsString(result);
  }

  private static String result(String... events) {
    return "{\"resultType\":\"complete\",\"events\":[" + String.join(",", events) + "]}";
  }

  @Nested
  class Descriptors {

    @Test
    void lists_every_event_with_both_schemas_and_poll_delivery() {
      MethodHandler handler = listing(HandlerGate.OPEN);

      assertThat(list(handler, ClewIdentity.ANONYMOUS))
          .isEqualTo(result(INCIDENT_JSON, ORDER_JSON));
    }

    @Test
    void every_request_gets_the_same_result_when_every_event_is_visible_to_all() {
      MethodHandler handler = listing(HandlerGate.OPEN);
      RequestContext ctx = RequestContext.of(null);

      JsonNode first = handler.handle(null, ctx, new RecordingSink());

      assertThat(handler.handle(null, ctx, new RecordingSink())).isSameAs(first);
    }

    @ParameterizedTest
    @CsvSource({"events/stream, push", "events/subscribe, webhook", "events/unsubscribe, webhook"})
    void a_delivery_mode_clew_does_not_offer_is_unsupported(String method, String mode) {
      listing(HandlerGate.OPEN);
      MethodHandler handler = methods.find(method).orElseThrow();
      RequestContext ctx = RequestContext.of(null);
      RecordingSink sink = new RecordingSink();

      assertThatThrownBy(() -> handler.handle(null, ctx, sink))
          .isInstanceOfSatisfying(
              JsonRpcException.class,
              e -> {
                assertThat(e.code()).isEqualTo(-32026);
                assertThat(e).hasMessage("Unsupported");
                assertThat(e.data())
                    .hasToString("{\"feature\":\"deliveryMode\",\"value\":\"" + mode + "\"}");
              });
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "events/list",
          "events/poll",
          "events/stream",
          "events/subscribe",
          "events/unsubscribe"
        })
    void an_empty_catalog_registers_nothing(String method) {
      register(List.of(), HandlerGate.OPEN);

      assertThat(methods.find(method)).isEmpty();
    }
  }

  @Nested
  class Visibility {

    @Test
    void an_event_hidden_by_its_gate_is_not_listed() {
      MethodHandler handler = listing(gate(() -> false));

      assertThat(list(handler, ClewIdentity.ANONYMOUS)).isEqualTo(result(ORDER_JSON));
    }

    @Test
    void the_gate_is_asked_about_each_requests_own_caller() {
      MethodHandler handler = listing(SubjectGate.allowing("alice"));

      assertThat(list(handler, ALICE)).isEqualTo(result(INCIDENT_JSON, ORDER_JSON));
      assertThat(list(handler, BOB)).isEqualTo(result(ORDER_JSON));
    }

    @Test
    void a_gate_that_throws_fails_the_request() {
      IllegalStateException failure = new IllegalStateException("no directory");
      MethodHandler handler =
          listing(
              gate(() -> {
                throw failure;
              }));

      assertThatThrownBy(() -> list(handler, ClewIdentity.ANONYMOUS)).isSameAs(failure);
    }
  }

  @Nested
  class A_cursor {

    @Test
    void a_cursor_on_events_list_is_rejected() {
      MethodHandler handler = listing(HandlerGate.OPEN);
      JsonNode params = wire.readTree("{\"cursor\":\"next\"}");
      RequestContext ctx = RequestContext.of(null);
      RecordingSink sink = new RecordingSink();

      assertThatThrownBy(() -> handler.handle(params, ctx, sink))
          .isInstanceOf(JsonRpcException.InvalidParams.class)
          .hasMessage("Invalid cursor");
    }
  }
}
