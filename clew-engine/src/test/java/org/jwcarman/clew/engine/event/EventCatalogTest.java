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

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.annotation.JsonTypeName;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import io.swagger.v3.oas.annotations.media.Schema;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.event.ClewEventAccess;
import org.jwcarman.clew.api.event.ClewEventContext;
import org.jwcarman.clew.api.event.ClewEventPage;
import org.jwcarman.clew.api.event.ClewEventPredicate;
import org.jwcarman.clew.api.event.ClewEventReadContext;
import org.jwcarman.clew.api.event.ClewEventSource;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.engine.access.HandlerAccess;
import org.jwcarman.clew.engine.access.HandlerGate;
import org.jwcarman.clew.engine.handler.HandlerMethod;
import org.jwcarman.clew.engine.tool.ToolSchemaGenerator;
import org.jwcarman.clew.engine.tool.ToolSignature;
import org.jwcarman.methodical.schema.validation.SchemaValidator;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EventCatalogTest {

  enum Severity {
    LOW,
    HIGH
  }

  record IncidentOpened(
      @Schema(description = "The incident's id") String incidentId,
      String team,
      Severity severity,
      Optional<String> summary) {}

  record IncidentSubscription(
      @Schema(description = "Only this team's incidents") String team,
      Optional<Severity> severity) {}

  record OrderShipped(String orderId) {}

  record IncidentClosed(String team, Optional<Severity> severity) {}

  record ByOwner(String owner) {}

  /** A record the mapper builds through a factory that leaves a component out. */
  record Partial(String team, Optional<Severity> severity) {
    @JsonCreator
    static Partial of(@JsonProperty("team") String team) {
      return new Partial(team, Optional.empty());
    }
  }

  record Comment(String text, List<Comment> replies, @Nullable Comment quoted) {}

  record PrimitiveNullable(@Nullable int count) {}

  @Schema(anyOf = String.class)
  record Replaced(String text) {}

  @JsonFormat(shape = JsonFormat.Shape.ARRAY)
  record Positional(String text) {}

  @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.WRAPPER_ARRAY)
  record Wrapped(String text) {}

  @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind")
  @JsonTypeName("shape")
  record Shape(String label, List<Shape> inner) {}

  @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind")
  @JsonTypeName("point")
  record Point(String label) {}

  @JsonSubTypes(@JsonSubTypes.Type(value = SelfNamed.class, name = "self"))
  record SelfNamed(String label) {}

  static final class NotARecord {}

  public static final class Tools {
    @ClewTool(description = "Returns an incident")
    public IncidentOpened incident() {
      return null;
    }
  }

  static class IncidentAccess implements ClewEventAccess<IncidentOpened, IncidentSubscription> {
    @Override
    public boolean allows(IncidentSubscription subscription, ClewEventContext ctx) {
      return true;
    }

    public boolean allows(String team, ClewEventContext ctx) {
      return team.isEmpty();
    }
  }

  static class IncidentAccessProxy extends IncidentAccess {}

  abstract static class AnyAccess<E, S> implements ClewEventAccess<E, S> {
    @Override
    public boolean allows(S subscription, ClewEventContext ctx) {
      return true;
    }
  }

  /** Its subscription type is known only where the bean is declared. */
  static class OpenAccess<E, S> extends AnyAccess<E, S> {}

  static class InheritedAccess extends AnyAccess<IncidentOpened, IncidentSubscription> {}

  abstract static class HiddenAccess<E> implements ClewEventAccess<E, IncidentSubscription> {
    @Override
    public boolean allows(IncidentSubscription subscription, ClewEventContext ctx) {
      return true;
    }
  }

  /** Public, so the compiler adds a bridge to the method its less visible superclass declares. */
  public static class VisibleAccess extends HiddenAccess<IncidentOpened> {}

  interface DefaultAccess<E> extends ClewEventAccess<E, IncidentSubscription> {
    @Override
    default boolean allows(IncidentSubscription subscription, ClewEventContext ctx) {
      return true;
    }
  }

  static class DefaultedAccess implements DefaultAccess<IncidentOpened> {}

  /** Stands in for a security annotation: the engine knows none. */
  @Retention(RetentionPolicy.RUNTIME)
  @interface Guarded {}

  @FunctionalInterface
  interface GuardedMethodAccess extends ClewEventAccess<IncidentOpened, IncidentSubscription> {
    @Override
    @Guarded
    boolean allows(IncidentSubscription subscription, ClewEventContext ctx);
  }

  @Guarded
  @FunctionalInterface
  interface GuardedTypeAccess extends ClewEventAccess<IncidentOpened, IncidentSubscription> {}

  @FunctionalInterface
  interface PlainSubAccess extends ClewEventAccess<IncidentOpened, IncidentSubscription> {}

  static class OrderAccess implements ClewEventAccess<OrderShipped, Void> {
    @Override
    public boolean allows(Void subscription, ClewEventContext ctx) {
      return true;
    }
  }

  static final class OrderSource implements ClewEventSource<OrderShipped, Void, Long> {
    @Override
    public Long head(Void subscription, ClewEventContext ctx) {
      return 0L;
    }

    @Override
    public ClewEventPage<OrderShipped, Long> read(
        Long after, Void subscription, ClewEventReadContext ctx) {
      return ClewEventPage.of(List.of(), after);
    }
  }

  /** Its subscription type is known only where the bean is declared. */
  static class RawSource<S> implements ClewEventSource<OrderShipped, S, Long> {
    @Override
    public Long head(S subscription, ClewEventContext ctx) {
      return 0L;
    }

    @Override
    public ClewEventPage<OrderShipped, Long> read(
        Long after, S subscription, ClewEventReadContext ctx) {
      return ClewEventPage.of(List.of(), after);
    }
  }

  static final class OwnerSource extends RawSource<ByOwner> {}

  static class IncidentPredicate
      implements ClewEventPredicate<IncidentOpened, IncidentSubscription> {
    @Override
    public boolean accepts(
        IncidentOpened event, IncidentSubscription subscription, ClewEventContext ctx) {
      return true;
    }
  }

  static class OrderPredicateProxy extends OrderPredicate {}

  static class OrderPredicate implements ClewEventPredicate<OrderShipped, Void> {
    @Override
    public boolean accepts(OrderShipped event, Void subscription, ClewEventContext ctx) {
      return true;
    }
  }

  /** Hides every handler, and records what it was asked about. */
  static final class RecordingAccess implements HandlerAccess {
    static final HandlerGate CLOSED =
        new HandlerGate() {
          @Override
          public boolean permits(ClewIdentity caller) {
            return false;
          }

          @Override
          public Object invoke(ClewIdentity caller, boolean taskRun, Supplier<Object> proceed) {
            return proceed.get();
          }
        };

    final List<HandlerMethod> handlers = new ArrayList<>();
    final List<Object> beans = new ArrayList<>();
    final List<Method> checked = new ArrayList<>();
    final List<Object> checkedBeans = new ArrayList<>();

    @Override
    public void requireEnforced(Method method, Class<?> beanClass, Object bean) {
      checked.add(method);
      checkedBeans.add(bean);
    }

    @Override
    public HandlerGate gate(HandlerMethod handler, Object bean) {
      handlers.add(handler);
      beans.add(bean);
      return CLOSED;
    }
  }

  private static final Duration HOUR = Duration.ofHours(1);
  private static final Duration POLL = Duration.ofSeconds(30);

  private final JsonMapper json = JsonMapper.builder().build();
  private final ToolSchemaGenerator schemas = new ToolSchemaGenerator(json);
  private final RecordingAccess recording = new RecordingAccess();

  private static EventDeclaration event(Class<?> payload, String name, Class<?> input) {
    return hosted(payload, name, input, HOUR, POLL);
  }

  private static EventDeclaration hosted(
      Class<?> payload, String name, Class<?> input, Duration retention, Duration poll) {
    return new EventDeclaration(
        payload, name, null, "It happened", input, retention, poll, null, null, null, null);
  }

  private static EventDeclaration sourced(Duration retention) {
    return new EventDeclaration(
        OrderShipped.class,
        "order_shipped",
        null,
        "It shipped",
        Void.class,
        retention,
        POLL,
        null,
        null,
        EventBeans.of(new OrderSource(), Void.class),
        Long.class);
  }

  private static EventDeclaration guarded(
      ClewEventAccess<IncidentOpened, IncidentSubscription> access, Class<?> accessClass) {
    return new EventDeclaration(
        IncidentOpened.class,
        "incident_opened",
        null,
        "It opened",
        IncidentSubscription.class,
        HOUR,
        POLL,
        new EventBean<>(access, accessClass, IncidentSubscription.class),
        null,
        null,
        null);
  }

  private static EventDeclaration served(
      Class<?> input,
      EventBean<ClewEventAccess<?, ?>> access,
      EventBean<ClewEventPredicate<?, ?>> predicate,
      EventBean<ClewEventSource<?, ?, ?>> source) {
    return new EventDeclaration(
        OrderShipped.class,
        "order_shipped",
        null,
        "It shipped",
        input,
        source == null ? HOUR : null,
        POLL,
        access,
        predicate,
        source,
        source == null ? null : Long.class);
  }

  private EventCatalog catalog(EventDeclaration... declarations) {
    return EventCatalog.of(List.of(declarations), schemas, recording);
  }

  private EventType only(EventDeclaration declaration) {
    return catalog(declaration).all().getFirst();
  }

  private void assertRefused(String message, EventDeclaration... declarations) {
    assertThatThrownBy(() -> catalog(declarations))
        .isExactlyInstanceOf(IllegalStateException.class)
        .hasMessage(message);
  }

  @Nested
  class Finding_events {

    private final EventDeclaration order = event(OrderShipped.class, "order_shipped", Void.class);
    private final EventDeclaration incident =
        event(IncidentOpened.class, "incident_opened", IncidentSubscription.class);

    @Test
    void lists_events_in_name_order() {
      assertThat(catalog(order, incident).all())
          .extracting(EventType::declaration)
          .containsExactly(incident, order);
    }

    @Test
    void finds_an_event_by_its_exact_name() {
      EventCatalog catalog = catalog(order, incident);

      assertThat(catalog.find("order_shipped"))
          .get()
          .extracting(EventType::declaration)
          .isEqualTo(order);
      assertThat(catalog.find("Order_shipped")).isEmpty();
    }

    @Test
    void is_empty_only_without_events() {
      assertThat(catalog().isEmpty()).isTrue();
      assertThat(catalog().all()).isEmpty();
      assertThat(catalog(order).isEmpty()).isFalse();
    }

    @Test
    void an_event_is_hosted_unless_it_has_a_source() {
      assertThat(only(order).hosted()).isTrue();
      assertThat(only(sourced(null)).hosted()).isFalse();
    }

    @Test
    void one_input_record_serves_several_events() {
      EventDeclaration other =
          event(IncidentClosed.class, "incident_closed", IncidentSubscription.class);

      assertThat(catalog(incident, other).all())
          .extracting(EventType::inputSchema)
          .containsExactly(only(incident).inputSchema(), only(incident).inputSchema());
    }
  }

  @Nested
  class Startup_checks {

    @Test
    void a_payload_must_be_a_record() {
      assertRefused(
          "@ClewEvent type %s is not a record; an event's payload must be a record"
              .formatted(NotARecord.class.getName()),
          event(NotARecord.class, "thing", Void.class));
    }

    @Test
    void a_name_must_be_unique() {
      assertRefused(
          "Event name 'thing' is declared by both %s and %s; event names must be unique"
              .formatted(IncidentOpened.class.getName(), OrderShipped.class.getName()),
          event(IncidentOpened.class, "thing", Void.class),
          event(OrderShipped.class, "thing", Void.class));
    }

    @Test
    void a_name_follows_the_rule_for_tool_names() {
      assertRefused(
          ("Event %s has the name 'commande_expédiée', which cannot travel in the Mcp-Name header"
                  + " unencoded; clew requires header-safe names and URIs, so Mcp-Name values need"
                  + " no encoding: it has a control or non-ASCII character at index 12; a header"
                  + " value must be printable ASCII")
              .formatted(OrderShipped.class.getName()),
          event(OrderShipped.class, "commande_expédiée", Void.class));
    }

    @Test
    void a_name_must_not_start_as_the_protocols_own_do() {
      assertRefused(
          ("Event %s has the name 'mcp.order_shipped'; names that start with 'mcp.' are kept for"
                  + " the protocol, so choose another")
              .formatted(OrderShipped.class.getName()),
          event(OrderShipped.class, "mcp.order_shipped", Void.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"mcp", "mcpx.foo", "my.mcp.foo"})
    void a_name_that_only_looks_like_the_protocols_is_allowed(String name) {
      assertThat(catalog(event(OrderShipped.class, name, Void.class)).find(name)).isPresent();
    }

    @Test
    void an_input_must_be_a_record() {
      assertRefused(
          ("Event 'order_shipped' (%s): input java.lang.String is not a record; use a record, or"
                  + " leave input out for an event with no arguments")
              .formatted(OrderShipped.class.getName()),
          event(OrderShipped.class, "order_shipped", String.class));
    }

    @Test
    void retention_must_cover_two_poll_intervals() {
      assertRefused(
          ("Event 'order_shipped' (%s): retention PT59S is shorter than twice its poll interval"
                  + " PT30S; raise the retention or shorten the poll interval")
              .formatted(OrderShipped.class.getName()),
          hosted(OrderShipped.class, "order_shipped", Void.class, Duration.ofSeconds(59), POLL));
    }

    @Test
    void retention_of_exactly_two_poll_intervals_is_accepted() {
      EventDeclaration exact =
          hosted(OrderShipped.class, "order_shipped", Void.class, Duration.ofMinutes(1), POLL);

      assertThat(only(exact).declaration()).isEqualTo(exact);
    }

    @Test
    void a_sourced_event_has_no_retention() {
      assertRefused(
          ("Event 'order_shipped' (%s): retention is set, but the event is served by source %s, so"
                  + " clew stores nothing for it; remove retention")
              .formatted(OrderShipped.class.getName(), OrderSource.class.getName()),
          sourced(HOUR));
    }

    @Test
    void a_payload_clew_cannot_describe_is_refused() {
      EventDeclaration declaration = event(PrimitiveNullable.class, "counted", Void.class);

      assertThatThrownBy(() -> catalog(declaration))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith(
              "Event 'counted' (%1$s): no schema for payload %1$s: "
                  .formatted(PrimitiveNullable.class.getName()))
          .hasMessageContaining("is a primitive but carries @Nullable");
    }

    @Test
    void an_input_clew_cannot_describe_is_refused() {
      EventDeclaration declaration =
          event(OrderShipped.class, "order_shipped", PrimitiveNullable.class);

      assertThatThrownBy(() -> catalog(declaration))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith(
              "Event 'order_shipped' (%s): no schema for input %s: "
                  .formatted(OrderShipped.class.getName(), PrimitiveNullable.class.getName()))
          .hasMessageContaining("is a primitive but carries @Nullable");
    }

    /** The data of an occurrence is an object, and so is what the schema describes. */
    @Test
    void a_payload_written_as_an_array_is_refused() {
      assertRefused(
          ("Event 'said' (%1$s): payload %1$s is written as a JSON array, but an event's data is an"
                  + " object; remove @JsonFormat(shape = ARRAY) or the mapper setting that does the"
                  + " same")
              .formatted(Positional.class.getName()),
          event(Positional.class, "said", Void.class));
    }

    @Test
    void a_record_that_is_not_described_as_an_object_is_refused() {
      String problem =
          ": it is not described as an object; use a record that is written as a JSON object, with"
              + " no annotation that changes that, such as @Schema(anyOf) or"
              + " @JsonTypeInfo(include = WRAPPER_ARRAY), or @JsonSubTypes naming the record itself,"
              + " directly or through another record";

      assertRefused(
          "Event 'said' (%1$s): no schema for payload %1$s%2$s"
              .formatted(Replaced.class.getName(), problem),
          event(Replaced.class, "said", Void.class));
      assertRefused(
          "Event 'order_shipped' (%s): no schema for input %s%s"
              .formatted(OrderShipped.class.getName(), Replaced.class.getName(), problem),
          event(OrderShipped.class, "order_shipped", Replaced.class));
      assertRefused(
          "Event 'order_shipped' (%s): no schema for input %s%s"
              .formatted(OrderShipped.class.getName(), SelfNamed.class.getName(), problem),
          event(OrderShipped.class, "order_shipped", SelfNamed.class));
      assertRefused(
          "Event 'named' (%1$s): no schema for payload %1$s%2$s"
              .formatted(SelfNamed.class.getName(), problem),
          event(SelfNamed.class, "named", Void.class));
      assertRefused(
          "Event 'wrapped' (%1$s): no schema for payload %1$s%2$s"
              .formatted(Wrapped.class.getName(), problem),
          event(Wrapped.class, "wrapped", Void.class));
    }
  }

  @Nested
  class Schemas {

    @Test
    void payload_schema_follows_tool_output_rules() throws NoSuchMethodException {
      ObjectNode schema =
          only(event(IncidentOpened.class, "incident_opened", Void.class)).payloadSchema();

      assertThat(schema)
          .isEqualTo(
              json.readTree(
                  """
                  {
                    "type": "object",
                    "properties": {
                      "incidentId": {"type": "string", "description": "The incident's id"},
                      "severity": {"type": "string", "enum": ["LOW", "HIGH"]},
                      "summary": {"type": ["string", "null"]},
                      "team": {"type": "string"}
                    },
                    "required": ["incidentId", "severity", "team"]
                  }
                  """));
      ToolSignature tool = ToolSignature.of(Tools.class.getMethod("incident"), Tools.class);
      assertThat(schemas.outputSchema(tool)).contains(schema);
    }

    @Test
    void input_schema_follows_tool_argument_rules() {
      ObjectNode schema =
          only(event(IncidentOpened.class, "incident_opened", IncidentSubscription.class))
              .inputSchema();

      assertThat(schema)
          .isEqualTo(
              schemas
                  .argumentSchema(IncidentSubscription.class)
                  .put("additionalProperties", false));
      assertThat(schema.path("type").asString()).isEqualTo("object");
      assertThat(schema.at("/properties/team/description").asString())
          .isEqualTo("Only this team's incidents");
      assertThat(schema.path("required")).isEqualTo(json.readTree("[\"team\"]"));
    }

    @Test
    void no_input_gives_an_empty_object_schema() {
      assertThat(only(event(OrderShipped.class, "order_shipped", Void.class)).inputSchema())
          .isEqualTo(
              json.readTree(
                  "{\"type\": \"object\", \"properties\": {}, \"additionalProperties\": false}"));
    }

    @Test
    void a_recursive_record_keeps_an_object_at_the_root() {
      EventType type = only(describedTwice(Comment.class, "commented"));

      assertRecursiveObject(type.inputSchema());
      assertRecursiveObject(type.payloadSchema());
    }

    @ParameterizedTest
    @ValueSource(classes = {Shape.class, Point.class})
    void a_polymorphic_record_keeps_an_object_at_the_root(Class<?> payload) {
      ObjectNode schema = only(event(payload, "drawn", Void.class)).payloadSchema();

      assertThat(schema.has("$ref")).isFalse();
      assertThat(schema.path("type").asString()).isEqualTo("object");
      SchemaValidator validator = SchemaValidator.compile(schema);
      assertThat(validator.validate(shape("shape", "\"a\"")))
          .hasSize(payload == Shape.class ? 0 : 1);
      assertThat(validator.validate(shape("point", "\"a\"")))
          .hasSize(payload == Point.class ? 0 : 1);
      assertThat(validator.validate(shape("drawn", "1"))).hasSize(2);
    }

    /** The record as payload and input, with a predicate, since equality cannot compare a list. */
    private EventDeclaration describedTwice(Class<?> type, String name) {
      ClewEventPredicate<Object, Object> predicate = (event, subscription, ctx) -> true;
      return new EventDeclaration(
          type,
          name,
          null,
          "It happened",
          type,
          HOUR,
          POLL,
          null,
          EventBeans.of(predicate, type),
          null,
          null);
    }

    private JsonNode shape(String kind, String label) {
      return json.readTree(
          "{\"kind\": \"%s\", \"label\": %s, \"inner\": []}".formatted(kind, label));
    }

    private void assertRecursiveObject(ObjectNode schema) {
      assertThat(schema.has("$ref")).isFalse();
      assertThat(schema.path("type").asString()).isEqualTo("object");
      assertThat(schema.path("required")).isEqualTo(json.readTree("[\"replies\", \"text\"]"));
      SchemaValidator validator = SchemaValidator.compile(schema);
      assertThat(validator.validate(comment("{\"text\": \"b\", \"replies\": []}"))).isEmpty();
      assertThat(validator.validate(comment("{\"text\": 1, \"replies\": []}"))).isNotEmpty();
    }

    private JsonNode comment(String reply) {
      return json.readTree(
          "{\"text\": \"a\", \"quoted\": null, \"replies\": [%s]}".formatted(reply));
    }
  }

  @Nested
  class Automatic_filter {

    @Test
    void an_event_with_input_gets_the_equality_filter() {
      AutoFilter filter =
          only(event(IncidentOpened.class, "incident_opened", IncidentSubscription.class))
              .autoFilter();
      IncidentOpened opened =
          new IncidentOpened("INC-1", "payments", Severity.HIGH, Optional.empty());

      assertThat(filter.matches(opened, new IncidentSubscription("payments", Optional.empty())))
          .isTrue();
      assertThat(filter.matches(opened, new IncidentSubscription("search", Optional.empty())))
          .isFalse();
    }

    @Test
    void an_event_without_input_has_no_filter() {
      assertThat(only(event(OrderShipped.class, "order_shipped", Void.class)).autoFilter())
          .isNull();
    }

    @Test
    void an_input_component_without_a_payload_twin_is_refused() {
      assertRefused(
          ("Event 'order_shipped': input component 'owner' (java.lang.String) has no payload"
                  + " component of the same name and type in %s; rename it, or add a"
                  + " ClewEventPredicate to define what it means")
              .formatted(OrderShipped.class.getName()),
          event(OrderShipped.class, "order_shipped", ByOwner.class));
    }

    @Test
    void with_a_predicate_no_auto_filter_and_no_matching_checks() {
      ClewEventPredicate<OrderShipped, ByOwner> predicate = (event, subscription, ctx) -> true;

      assertThat(
              only(served(ByOwner.class, null, EventBeans.of(predicate, ByOwner.class), null))
                  .autoFilter())
          .isNull();
    }

    @Test
    void with_a_source_no_auto_filter_and_no_matching_checks() {
      assertThat(
              only(served(
                      ByOwner.class, null, null, EventBeans.of(new OwnerSource(), ByOwner.class)))
                  .autoFilter())
          .isNull();
    }
  }

  @Nested
  class Closed_input_schemas {

    record Subscription(@JsonAlias("squad") Optional<String> team) {}

    @Schema(additionalProperties = Schema.AdditionalPropertiesValue.TRUE)
    record DeclaredOpen(Optional<String> team) {}

    record Discarding(Optional<String> team) {
      @JsonAnySetter
      void other(String name, Object value) {
        // Drops it.
      }
    }

    record Collecting(Optional<String> team, @JsonAnySetter Map<String, Object> others) {}

    private List<?> violations(Class<?> input, String arguments) {
      ClewEventPredicate<Object, Object> predicate = (event, subscription, ctx) -> true;
      ObjectNode schema =
          only(served(input, null, EventBeans.of(predicate, input), null)).inputSchema();
      return SchemaValidator.compile(schema).validate(json.readTree(arguments));
    }

    @Test
    void the_advertised_name_is_valid() {
      assertThat(violations(Subscription.class, "{\"team\": \"search\"}")).isEmpty();
      assertThat(violations(Subscription.class, "{}")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"taem", "Team", "squad"})
    void a_misspelled_name_another_case_and_an_alias_are_invalid(String name) {
      assertThat(violations(Subscription.class, "{\"%s\": \"search\"}".formatted(name))).hasSize(1);
    }

    @Test
    void an_argument_for_an_event_without_input_is_invalid() {
      assertThat(violations(Void.class, "{}")).isEmpty();
      assertThat(violations(Void.class, "{\"team\": \"search\"}")).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(classes = {DeclaredOpen.class, Discarding.class})
    void a_record_that_would_lose_the_other_names_is_closed_all_the_same(Class<?> input) {
      assertThat(violations(input, "{\"Team\": \"search\"}")).hasSize(1);
    }

    @Test
    void a_component_that_collects_the_other_names_keeps_the_schema_open() {
      String arguments = "{\"others\": {}, \"region\": \"eu\"}";

      assertThat(violations(Collecting.class, arguments)).isEmpty();
      assertThat(json.readValue(arguments, Collecting.class).others())
          .containsEntry("region", "eu");
    }

    record HidingCollector(
        Optional<String> team, @Schema(hidden = true) @JsonAnySetter Map<String, Object> others) {}

    @Test
    void the_collecting_component_may_be_hidden() {
      String arguments = "{\"region\": \"eu\"}";

      assertThat(violations(HidingCollector.class, arguments)).isEmpty();
      assertThat(json.readValue(arguments, HidingCollector.class).others())
          .containsOnly(Map.entry("region", "eu"));
    }

    @Test
    void the_automatic_filter_refuses_a_hidden_collecting_component() {
      EventDeclaration declaration =
          event(IncidentOpened.class, "incident_opened", HidingCollector.class);

      assertThatThrownBy(() -> catalog(declaration))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith(
              "Event 'incident_opened': input component 'others' has type java.util.Map<")
          .hasMessageContaining("which clew cannot compare by equality");
    }

    @Test
    void a_recursive_or_a_polymorphic_input_is_closed_at_the_root() {
      String point = "{\"kind\": \"point\", \"label\": \"a\"%s}";
      String comment = "{\"text\": \"a\", \"replies\": []%s}";

      assertClosed(Point.class, point);
      assertClosed(Comment.class, comment);
    }

    private void assertClosed(Class<?> input, String arguments) {
      assertThat(violations(input, arguments.formatted(""))).isEmpty();
      assertThat(violations(input, arguments.formatted(", \"other\": 1"))).hasSize(1);
    }
  }

  @Nested
  class Input_components_missing_from_the_schema {

    record Hidden(@Schema(hidden = true) String team) {}

    record Unwrapped(@JsonUnwrapped Optional<String> team) {}

    record Ignored(Optional<String> team, @JsonIgnore String note) {}

    record UnwrappedRange(@JsonUnwrapped ByOwner range) {}

    @Test
    void are_refused_whatever_filters_the_event() {
      assertNoProperty(Hidden.class, "team");
      assertNoProperty(Unwrapped.class, "team");
      assertNoProperty(UnwrappedRange.class, "range");
    }

    @Test
    void include_those_of_a_polymorphic_record_that_contains_itself() {
      assertNoProperty(Shape.class, "label");
    }

    private void assertNoProperty(Class<?> input, String component) {
      ClewEventPredicate<Object, Object> predicate = (event, subscription, ctx) -> true;
      String message =
          "Event '%s': input component '%s' of %s has no property of its own at the root of the"
              + " input schema; remove what keeps it out, such as @Schema(hidden = true) or"
              + " @JsonUnwrapped on the component or @JsonTypeInfo on the record, or add"
              + " @JsonIgnore to the component if it is not an argument";

      assertRefused(
          message.formatted("incident_opened", component, input.getName()),
          event(IncidentOpened.class, "incident_opened", input));
      assertRefused(
          message.formatted("order_shipped", component, input.getName()),
          served(input, null, EventBeans.of(predicate, input), null));
      assertRefused(
          message.formatted("order_shipped", component, input.getName()),
          served(input, null, null, EventBeans.of(new RawSource<>(), input)));
    }

    @Test
    void are_accepted_when_the_mapper_ignores_them_too() {
      EventType type = only(event(IncidentOpened.class, "incident_opened", Ignored.class));

      assertThat(type.inputSchema().path("properties").propertyNames()).containsExactly("team");
      assertThat(type.autoFilter()).isNotNull();
    }
  }

  @Nested
  class Input_records {

    private static final String MESSAGE =
        "Event '%s': input is the record %s, but its creator does not take severity; remove the"
            + " extra creator, or make it take every component";

    @Test
    void a_creator_that_leaves_a_component_out_is_refused() {
      assertRefused(
          MESSAGE.formatted("incident_opened", Partial.class.getName()),
          event(IncidentOpened.class, "incident_opened", Partial.class));
    }

    @Test
    void a_creator_that_leaves_a_component_out_is_refused_with_a_predicate_or_source() {
      ClewEventPredicate<OrderShipped, Partial> predicate = (event, subscription, ctx) -> true;
      String message = MESSAGE.formatted("order_shipped", Partial.class.getName());

      assertRefused(
          message, served(Partial.class, null, EventBeans.of(predicate, Partial.class), null));
      assertRefused(
          message,
          served(Partial.class, null, null, EventBeans.of(new RawSource<>(), Partial.class)));
    }
  }

  @Nested
  class Bean_rules {

    @Test
    void a_source_and_a_predicate_together_are_refused() {
      assertRefused(
          ("Event 'order_shipped' has both a ClewEventSource (%s) and a ClewEventPredicate (%s); a"
                  + " source filters in its own query, so remove the predicate")
              .formatted(OrderSource.class.getName(), OrderPredicate.class.getName()),
          served(
              Void.class,
              null,
              new EventBean<>(new OrderPredicateProxy(), OrderPredicate.class, Void.class),
              new EventBean<>(new RawSource<>(), OrderSource.class, Void.class)));
    }

    @Test
    void an_access_bean_for_another_input_is_refused() {
      assertRefused(
          wrongInput("ClewEventAccess", IncidentAccess.class, IncidentSubscription.class),
          served(
              Void.class,
              EventBeans.of(new IncidentAccess(), IncidentSubscription.class),
              null,
              null));
    }

    @Test
    void a_predicate_for_another_input_is_refused() {
      assertRefused(
          wrongInput("ClewEventPredicate", IncidentPredicate.class, IncidentSubscription.class),
          served(
              Void.class,
              null,
              EventBeans.of(new IncidentPredicate(), IncidentSubscription.class),
              null));
    }

    @Test
    void a_source_for_another_input_is_refused() {
      assertRefused(
          wrongInput("ClewEventSource", OwnerSource.class, ByOwner.class),
          served(Void.class, null, null, EventBeans.of(new OwnerSource(), ByOwner.class)));
    }

    @Test
    void beans_for_the_events_input_are_accepted() {
      EventDeclaration order =
          served(
              Void.class,
              EventBeans.of(new OrderAccess(), Void.class),
              EventBeans.of(new OrderPredicate(), Void.class),
              null);
      EventDeclaration incident =
          new EventDeclaration(
              IncidentOpened.class,
              "incident_opened",
              null,
              "It opened",
              IncidentSubscription.class,
              HOUR,
              POLL,
              null,
              EventBeans.of(new IncidentPredicate(), IncidentSubscription.class),
              null,
              null);

      assertThat(catalog(order, incident).all())
          .extracting(EventType::declaration)
          .containsExactly(incident, order);
    }

    @Test
    void lambda_and_generic_beans_go_by_the_type_they_are_declared_with() {
      ClewEventPredicate<OrderShipped, ByOwner> predicate = (event, subscription, ctx) -> true;
      RawSource<ByOwner> source = new RawSource<>();

      assertThat(
              catalog(served(ByOwner.class, null, EventBeans.of(predicate, ByOwner.class), null)))
          .isNotNull();
      assertThat(catalog(served(ByOwner.class, null, null, EventBeans.of(source, ByOwner.class))))
          .isNotNull();
      assertRefused(
          wrongInput("ClewEventPredicate", predicate.getClass(), ByOwner.class),
          served(Void.class, null, EventBeans.of(predicate, ByOwner.class), null));
      assertRefused(
          wrongInput("ClewEventSource", RawSource.class, ByOwner.class),
          served(Void.class, null, null, EventBeans.of(source, ByOwner.class)));
    }

    private static String wrongInput(String kind, Class<?> bean, Class<?> subscription) {
      return "%s %s is for subscription type %s, but event 'order_shipped' takes input java.lang.Void"
          .formatted(kind, bean.getName(), subscription.getName());
    }
  }

  @Nested
  class Access {

    @Test
    void the_access_gate_comes_from_handler_access() throws NoSuchMethodException {
      IncidentAccess bean = new IncidentAccessProxy();

      EventType type = only(guarded(bean, IncidentAccess.class));

      assertThat(type.gate()).isSameAs(RecordingAccess.CLOSED);
      assertThat(recording.beans).containsExactly(bean);
      HandlerMethod handler = recording.handlers.getFirst();
      assertThat(handler.beanClass()).isEqualTo(IncidentAccess.class);
      assertThat(handler.method())
          .isEqualTo(
              IncidentAccess.class.getDeclaredMethod(
                  "allows", IncidentSubscription.class, ClewEventContext.class));
      assertThat(handler.parameters().getLast().isContext()).isTrue();
    }

    @Test
    void an_access_method_inherited_from_a_generic_class_is_found() {
      assertThat(declaringClass(new InheritedAccess())).isEqualTo(AnyAccess.class);
    }

    @Test
    void an_access_method_behind_a_visibility_bridge_is_found() {
      assertThat(declaringClass(new VisibleAccess())).isEqualTo(HiddenAccess.class);
    }

    @Test
    void a_default_access_method_is_found() {
      assertThat(declaringClass(new DefaultedAccess())).isEqualTo(DefaultAccess.class);
    }

    private Class<?> declaringClass(ClewEventAccess<IncidentOpened, IncidentSubscription> bean) {
      assertThat(only(guarded(bean, bean.getClass())).gate()).isSameAs(RecordingAccess.CLOSED);
      return recording.handlers.getFirst().method().getDeclaringClass();
    }

    @Test
    void an_access_bean_for_no_arguments_takes_void() {
      OrderAccess bean = new OrderAccess();
      EventDeclaration declaration =
          new EventDeclaration(
              OrderShipped.class,
              "order_shipped",
              null,
              "It shipped",
              Void.class,
              HOUR,
              POLL,
              EventBeans.of(bean, Void.class),
              null,
              null,
              null);

      assertThat(only(declaration).gate()).isSameAs(RecordingAccess.CLOSED);
    }

    @Test
    void a_lambda_access_bean_has_the_open_gate() {
      ClewEventAccess<IncidentOpened, IncidentSubscription> bean = (subscription, ctx) -> false;

      assertThat(only(guarded(bean, bean.getClass())).gate()).isSameAs(HandlerGate.OPEN);
      assertThat(recording.handlers).isEmpty();
    }

    @Test
    void a_lambda_of_an_interface_with_an_annotated_method_is_refused() {
      GuardedMethodAccess bean = (subscription, ctx) -> true;

      assertLambdaRefused(bean, GuardedMethodAccess.class);
    }

    @Test
    void a_lambda_of_an_annotated_interface_is_refused() {
      GuardedTypeAccess bean = (subscription, ctx) -> true;

      assertLambdaRefused(bean, GuardedTypeAccess.class);
    }

    @Test
    void a_lambda_of_any_other_interface_is_refused() {
      PlainSubAccess bean = (subscription, ctx) -> true;

      assertLambdaRefused(bean, PlainSubAccess.class);
    }

    private void assertLambdaRefused(
        ClewEventAccess<IncidentOpened, IncidentSubscription> bean, Class<?> implemented) {
      assertRefused(
          ("Event 'incident_opened' (%s): its access bean is a lambda or method reference that"
                  + " implements %s, and clew does not read security annotations from a lambda's"
                  + " interface; write the access bean as a class")
              .formatted(IncidentOpened.class.getName(), implemented.getName()),
          guarded(bean, bean.getClass()));
      assertThat(recording.handlers).isEmpty();
    }

    @Test
    void an_event_without_access_has_the_open_gate() {
      EventDeclaration declaration = event(OrderShipped.class, "order_shipped", Void.class);

      assertThat(only(declaration).gate()).isSameAs(HandlerGate.OPEN);
      assertThat(recording.handlers).isEmpty();
    }

    @Test
    void an_access_class_without_the_events_allows_is_refused() {
      assertRefused(
          ("Event 'incident_opened' (%s): access class %s has no allows method for %s; its"
                  + " subscription type must be the event's input")
              .formatted(
                  IncidentOpened.class.getName(),
                  OpenAccess.class.getName(),
                  IncidentSubscription.class.getName()),
          guarded(new IncidentAccess(), OpenAccess.class));
    }
  }

  @Nested
  class Security_annotations_on_a_predicate_or_source {

    interface GuardedPredicate extends ClewEventPredicate<OrderShipped, Void> {}

    @Test
    void a_predicates_method_is_checked_on_the_finished_bean() throws NoSuchMethodException {
      OrderPredicate bean = new OrderPredicateProxy();

      catalog(
          served(Void.class, null, new EventBean<>(bean, OrderPredicate.class, Void.class), null));

      assertThat(recording.checked)
          .containsExactly(
              OrderPredicate.class.getDeclaredMethod(
                  "accepts", OrderShipped.class, Void.class, ClewEventContext.class));
      assertThat(recording.checkedBeans).containsExactly(bean);
    }

    @Test
    void both_methods_of_a_source_are_checked() {
      catalog(sourced(null));

      assertThat(recording.checked)
          .extracting(Method::getName)
          .containsExactlyInAnyOrder("head", "read");
    }

    @Test
    void methods_inherited_from_a_generic_source_are_checked() {
      catalog(served(ByOwner.class, null, null, EventBeans.of(new OwnerSource(), ByOwner.class)));

      assertThat(recording.checked)
          .extracting(Method::getDeclaringClass)
          .hasSize(2)
          .containsOnly(RawSource.class);
    }

    @Test
    void a_plain_lambda_has_nothing_to_check() {
      ClewEventPredicate<OrderShipped, Void> bean = (event, subscription, ctx) -> true;

      catalog(served(Void.class, null, EventBeans.of(bean, Void.class), null));

      assertThat(recording.checked).isEmpty();
    }

    @Test
    void a_lambda_of_another_interface_is_refused() {
      GuardedPredicate bean = (event, subscription, ctx) -> true;

      assertRefused(
          ("Event 'order_shipped' (%s): its predicate bean is a lambda or method reference that"
                  + " implements %s, and clew does not read security annotations from a lambda's"
                  + " interface; write the predicate bean as a class")
              .formatted(OrderShipped.class.getName(), GuardedPredicate.class.getName()),
          served(Void.class, null, EventBeans.of(bean, Void.class), null));
    }

    /**
     * Its accepts is seen only as the interface's own, as when an image lacks the class's hints.
     */
    abstract static class HiddenPredicate implements ClewEventPredicate<OrderShipped, Void> {}

    @ParameterizedTest
    @ValueSource(classes = {String.class, HiddenPredicate.class})
    void a_class_whose_method_cannot_be_found_is_refused(Class<?> beanClass) {
      assertRefused(
          ("Event 'order_shipped' (%s): the accepts method of predicate class %s is not found, so"
                  + " its security annotations cannot be checked; in a native image, declare the"
                  + " bean's own class as the return type of its @Bean method")
              .formatted(OrderShipped.class.getName(), beanClass.getName()),
          served(
              Void.class,
              null,
              new EventBean<>(new OrderPredicate(), beanClass, Void.class),
              null));
    }
  }
}
