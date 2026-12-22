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
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonAnyGetter;
import com.fasterxml.jackson.annotation.JsonFilter;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.fasterxml.jackson.annotation.JsonView;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.ClewClaims;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.error.ClewExceptionTranslator;
import org.jwcarman.clew.api.error.ClewProtocolException;
import org.jwcarman.clew.api.error.ProtocolError;
import org.jwcarman.clew.api.event.ClewEventAccess;
import org.jwcarman.clew.api.event.ClewEventContext;
import org.jwcarman.clew.api.event.ClewEventOccurrence;
import org.jwcarman.clew.api.event.ClewEventPage;
import org.jwcarman.clew.api.event.ClewEventPredicate;
import org.jwcarman.clew.api.event.ClewEventReadContext;
import org.jwcarman.clew.api.event.ClewEventSource;
import org.jwcarman.clew.engine.RecordingSink;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.access.HandlerGate;
import org.jwcarman.clew.engine.access.SubjectGate;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.handler.ExceptionTranslators;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.replay.ReplayKeys;
import org.jwcarman.clew.engine.replay.Sealer;
import org.jwcarman.clew.engine.tool.ToolSchemaGenerator;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JsonGenerator;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.ValueSerializer;
import tools.jackson.databind.annotation.JsonDeserialize;
import tools.jackson.databind.annotation.JsonSerialize;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.ser.std.SimpleBeanPropertyFilter;
import tools.jackson.databind.ser.std.SimpleFilterProvider;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class HostedPollTest {

  record IncidentOpened(String id, String team, int severity) {}

  record ByTeam(String team) {}

  record OrderShipped(String orderId) {}

  record TicketMoved(UUID ticket) {}

  record ByTicket(Optional<UUID> ticket) {}

  record Invoice(BigDecimal exact, BigDecimal amount, Map<String, Object> extras) {}

  record Reading(double value) {}

  /** A payload whose hidden component is still in what was stored before it was hidden. */
  record Customer(
      String name, @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) String taxNumber) {}

  static class NoSecrets extends RuntimeException {
    private static final long serialVersionUID = 1L;

    NoSecrets(String secret) {
      super("cannot show " + secret);
    }
  }

  /** A payload whose accessor fails, with the value in its message. */
  record Unreadable(String secret) {
    @Override
    public String secret() {
      throw new NoSecrets(secret);
    }
  }

  record BySecret(String secret) {}

  /** An input whose constructor refuses what its schema allows. */
  record Window(int hours) {
    Window {
      if (hours > 24) {
        throw new IllegalArgumentException("too many hours: " + hours);
      }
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

  /** A clock that stands still until a test moves it. */
  private static final class ManualClock extends Clock {

    private Instant now;

    ManualClock(Instant start) {
      this.now = start;
    }

    void advance(Duration by) {
      now = now.plus(by);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      throw new UnsupportedOperationException("withZone");
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  /** Passes every call on, and notes each read, before which it runs {@code beforeRead}. */
  private static final class WatchedStore implements EventStore {

    private final EventStore store;
    private final List<Integer> limits = new ArrayList<>();
    private final List<Instant> floors = new ArrayList<>();
    private Runnable beforeRead = () -> {};

    WatchedStore(EventStore store) {
      this.store = store;
    }

    @Override
    public void append(List<NewEvent> events) {
      store.append(events);
    }

    @Override
    public String head(String name) {
      return store.head(name);
    }

    @Override
    public EventRead read(String name, String after, Instant notBefore, int limit) {
      limits.add(limit);
      floors.add(notBefore);
      beforeRead.run();
      return store.read(name, after, notBefore, limit);
    }

    @Override
    public void trim(String name, Instant appendedBefore) {
      store.trim(name, appendedBefore);
    }
  }

  private static final String INCIDENT = "incident_opened";
  private static final String ORDER = "order_shipped";
  private static final String PAYMENTS = "{\"team\":\"payments\"}";
  private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");
  private static final ClewIdentity ALICE = new ClewIdentity(null, "alice", ClewClaims.NONE);
  private static final ClewIdentity BOB = new ClewIdentity(null, "bob", ClewClaims.NONE);

  private final JsonMapper wire = JsonRpcCodec.wireMapper();
  private final ManualClock clock = new ManualClock(T0);
  private final EventCursors cursors =
      new EventCursors(new Sealer(ReplayKeys.of(key(), List.of())), wire);
  private final Logger logger = (Logger) LoggerFactory.getLogger("org.jwcarman.clew.engine");
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

  private JsonMapper binding = JsonMapper.builder().build();
  private WatchedStore store = new WatchedStore(new InMemoryEventStore(clock, 10_000));
  private EventSettings settings = new EventSettings(100, 1000, 10_000);
  private HandlerGate gate = HandlerGate.OPEN;
  private List<ClewExceptionTranslator<?>> translators = List.of();
  private MethodRegistry methods;
  private EventAppender appender;

  private static String key() {
    byte[] bytes = new byte[32];
    new SecureRandom().nextBytes(bytes);
    return Base64.getEncoder().encodeToString(bytes);
  }

  @BeforeEach
  void attach_log_appender() {
    logger.setLevel(Level.DEBUG);
    logger.setAdditive(false);
    logs.start();
    logger.addAppender(logs);
  }

  @AfterEach
  void detach_log_appender() {
    logger.detachAppender(logs);
    logger.setLevel(null);
    logger.setAdditive(true);
    logs.stop();
  }

  private static EventDeclaration event(
      Class<?> payload,
      String name,
      Class<?> input,
      ClewEventAccess<?, ?> access,
      ClewEventPredicate<?, ?> predicate) {
    return new EventDeclaration(
        payload,
        name,
        null,
        "It happened",
        input,
        Duration.ofHours(1),
        Duration.ofSeconds(30),
        access,
        access == null ? null : access.getClass(),
        predicate,
        null,
        null);
  }

  private void serve(EventDeclaration... declarations) {
    EventCatalog catalog =
        EventCatalog.of(
            List.of(declarations), new ToolSchemaGenerator(binding), (handler, bean) -> gate);
    HandlerFailures failures =
        new HandlerFailures(new ExceptionTranslators(translators), wire, binding);
    appender = new EventAppender(catalog, store, binding, clock);
    methods = new MethodRegistry();
    HostedPoll hosted = new HostedPoll(store, cursors, settings, binding, clock, failures);
    new EventHandlers(catalog, hosted, wire, binding, failures).registerWith(methods);
  }

  /** Serves the incident event, filtered by team, and the order event, which has no input. */
  private void serveBoth() {
    serve(
        event(IncidentOpened.class, INCIDENT, ByTeam.class, null, null),
        event(OrderShipped.class, ORDER, Void.class, null, null));
  }

  private void serveOrders(ClewEventPredicate<OrderShipped, Void> predicate) {
    serve(event(OrderShipped.class, ORDER, Void.class, null, predicate));
  }

  private void publish(Object... payloads) {
    appender.append(
        Stream.of(payloads).map(payload -> appender.toNewEvent(payload).orElseThrow()).toList());
  }

  private void publishOrders(int from, int to) {
    publish(IntStream.rangeClosed(from, to).mapToObj(HostedPollTest::order).toArray());
  }

  private static OrderShipped order(int number) {
    return new OrderShipped("O-" + number);
  }

  private static List<String> orders(int from, int to) {
    return IntStream.rangeClosed(from, to).mapToObj(number -> "O-" + number).toList();
  }

  private void store(String name, String eventId, String json) {
    store.append(List.of(new NewEvent(name, eventId, T0, json)));
  }

  private JsonNode poll(ClewIdentity caller, String params) {
    return methods
        .find("events/poll")
        .orElseThrow()
        .handle(
            wire.readTree(params),
            new RequestContext(null, caller, null, null),
            new RecordingSink());
  }

  private static String params(String name, String arguments, String cursor, String more) {
    return "{\"name\":\"%s\",\"arguments\":%s,\"cursor\":%s%s}"
        .formatted(name, arguments, cursor == null ? "null" : '"' + cursor + '"', more);
  }

  private JsonNode poll(String name, String arguments, String cursor) {
    return poll(ALICE, params(name, arguments, cursor, ""));
  }

  private JsonNode pollOrders(String cursor, String more) {
    return poll(ALICE, params(ORDER, "null", cursor, more));
  }

  private JsonRpcException refusal(String params) {
    return catchThrowableOfType(JsonRpcException.class, () -> poll(ALICE, params));
  }

  private static String cursor(JsonNode result) {
    return result.required("cursor").stringValue();
  }

  private String start(String name, String arguments) {
    return cursor(poll(name, arguments, null));
  }

  private String startOrders() {
    return start(ORDER, "null");
  }

  private static List<String> values(JsonNode result, String component) {
    return result
        .required("events")
        .valueStream()
        .map(event -> event.required("data").required(component).asString())
        .toList();
  }

  private static List<String> orderIds(JsonNode result) {
    return values(result, "orderId");
  }

  private static void assertFlags(JsonNode result, boolean truncated, boolean hasMore) {
    assertThat(result.required("truncated").booleanValue()).as("truncated").isEqualTo(truncated);
    assertThat(result.required("hasMore").booleanValue()).as("hasMore").isEqualTo(hasMore);
  }

  private static void assertInvalid(JsonRpcException refused, String... parts) {
    assertThat(refused).isInstanceOf(JsonRpcException.InvalidParams.class);
    assertThat(refused.code()).isEqualTo(-32602);
    assertThat(refused.getMessage()).contains(parts);
  }

  private static void assertNotFound(JsonRpcException refused) {
    assertThat(refused.code()).isEqualTo(-32023);
    assertThat(refused).hasMessage("Event not found");
    assertThat(refused.data()).hasToString("{\"kind\":\"event\"}");
  }

  /** Every message and stack trace message logged above DEBUG. */
  private String loudLogs() {
    StringBuilder text = new StringBuilder();
    for (ILoggingEvent event : List.copyOf(logs.list)) {
      if (event.getLevel().isGreaterOrEqual(Level.INFO)) {
        text.append(event.getFormattedMessage()).append('\n');
        for (IThrowableProxy at = event.getThrowableProxy(); at != null; at = at.getCause()) {
          text.append(at.getMessage()).append('\n');
        }
      }
    }
    return text.toString();
  }

  private String allMessages() {
    return String.join("\n", logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
  }

  @Nested
  class The_params {

    static Stream<Arguments> wrong_members() {
      return Stream.of(
          arguments("{}", "name"),
          arguments("{\"name\":null}", "name"),
          arguments("{\"name\":5}", "name"),
          arguments("{\"name\":\"\"}", "name"),
          arguments("{\"name\":\"order_shipped\",\"arguments\":[]}", "arguments"),
          arguments("{\"name\":\"order_shipped\",\"arguments\":\"\"}", "arguments"),
          arguments("{\"name\":\"order_shipped\",\"cursor\":5}", "cursor"),
          arguments("{\"name\":\"order_shipped\",\"cursor\":{}}", "cursor"),
          arguments("{\"name\":\"order_shipped\",\"maxAgeMs\":1.5}", "maxAgeMs"),
          arguments("{\"name\":\"order_shipped\",\"maxAgeMs\":\"5\"}", "maxAgeMs"),
          arguments("{\"name\":\"order_shipped\",\"maxAgeMs\":-1}", "maxAgeMs"),
          arguments("{\"name\":\"order_shipped\",\"maxAgeMs\":-99999999999999999999}", "maxAgeMs"),
          arguments("{\"name\":\"order_shipped\",\"maxEvents\":1.5}", "maxEvents"),
          arguments("{\"name\":\"order_shipped\",\"maxEvents\":\"\"}", "maxEvents"),
          arguments("{\"name\":\"order_shipped\",\"maxEvents\":true}", "maxEvents"),
          arguments("{\"name\":\"order_shipped\",\"maxEvents\":0}", "maxEvents"));
    }

    @ParameterizedTest
    @MethodSource("wrong_members")
    void a_wrong_member_is_named(String params, String member) {
      serveBoth();

      assertInvalid(refusal(params), "events/poll " + member + " must be ");
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "[]", "\"order_shipped\""})
    void params_that_are_not_an_object_are_refused(String params) {
      serveBoth();

      assertInvalid(refusal(params), "params must be an object");
    }

    @Test
    void absent_params_are_refused() {
      serveBoth();
      RequestContext ctx = RequestContext.of(null);
      RecordingSink sink = new RecordingSink();
      var handler = methods.find("events/poll").orElseThrow();

      assertThatThrownBy(() -> handler.handle(null, ctx, sink))
          .isInstanceOf(JsonRpcException.InvalidParams.class);
    }

    @Test
    void an_explicit_null_reads_as_absent() {
      serveBoth();

      JsonNode result =
          poll(
              ALICE,
              "{\"name\":\"order_shipped\",\"arguments\":null,\"cursor\":null,"
                  + "\"maxAgeMs\":null,\"maxEvents\":null}");

      assertFlags(result, false, false);
    }
  }

  @Nested
  class Finding_the_event {

    @Test
    void unknown_event_is_not_found_with_kind_event() {
      serveBoth();

      assertNotFound(refusal("{\"name\":\"nothing\"}"));
    }

    @Test
    void a_hidden_event_is_not_found() {
      gate = SubjectGate.allowing("bob");
      serve(
          event(IncidentOpened.class, INCIDENT, ByTeam.class, new AllowsAll(), null),
          event(OrderShipped.class, ORDER, Void.class, null, null));

      assertNotFound(refusal(params(INCIDENT, PAYMENTS, null, "")));
      assertThat(poll(BOB, params(INCIDENT, PAYMENTS, null, "")).required("events")).isEmpty();
    }

    @Test
    void an_event_served_by_a_source_fails_naming_it() {
      serve(
          new EventDeclaration(
              OrderShipped.class,
              ORDER,
              null,
              "It happened",
              Void.class,
              null,
              Duration.ofSeconds(30),
              null,
              null,
              null,
              new OrderSource(),
              Long.class));

      assertThatThrownBy(() -> poll(ORDER, "null", null))
          .isExactlyInstanceOf(UnsupportedOperationException.class)
          .hasMessageContaining(ORDER);
    }
  }

  static class AllowsAll implements ClewEventAccess<IncidentOpened, ByTeam> {
    @Override
    public boolean allows(ByTeam subscription, ClewEventContext ctx) {
      return true;
    }
  }

  @Nested
  class The_arguments {

    @Test
    void arguments_failing_the_input_schema_are_invalid_params() {
      serveBoth();

      assertInvalid(refusal(params(INCIDENT, "{\"team\":7}", null, "")), INCIDENT, "/team");
      assertInvalid(refusal(params(INCIDENT, "null", null, "")), INCIDENT, "/team");
      assertInvalid(
          refusal(params(INCIDENT, "{\"team\":\"payments\",\"taem\":\"x\"}", null, "")), "/taem");
    }

    @Test
    void arguments_on_an_event_without_input_are_invalid_params() {
      serveBoth();

      assertInvalid(refusal(params(ORDER, "{\"team\":\"payments\"}", null, "")), ORDER, "/team");
      assertThat(poll(ORDER, "{}", null).required("events")).isEmpty();
    }

    @Test
    void an_empty_string_for_a_uuid_does_not_widen_the_subscription() {
      serve(event(TicketMoved.class, "ticket_moved", ByTicket.class, null, null));

      assertInvalid(refusal(params("ticket_moved", "{\"ticket\":\"\"}", null, "")), "/ticket");
    }

    record BadPattern(@Schema(pattern = "[") String orderId) {}

    @Test
    void an_input_schema_that_cannot_validate_fails_startup() {
      ClewEventPredicate<OrderShipped, BadPattern> all = (event, input, ctx) -> true;
      EventDeclaration declaration = event(OrderShipped.class, ORDER, BadPattern.class, null, all);

      assertThatThrownBy(() -> serve(declaration))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith(
              "Event 'order_shipped' (%s): its input schema cannot be used for validation: "
                  .formatted(OrderShipped.class.getName()));
    }

    @Test
    void arguments_the_input_record_refuses_are_invalid_params_without_its_message() {
      ClewEventPredicate<OrderShipped, Window> all = (event, window, ctx) -> true;
      serve(event(OrderShipped.class, ORDER, Window.class, null, all));

      JsonRpcException refused = refusal(params(ORDER, "{\"hours\":25}", null, ""));

      assertInvalid(refused, ORDER);
      assertThat(refused.getMessage()).doesNotContain("too many hours");
      assertThat(allMessages()).doesNotContain("too many hours");
    }

    @Test
    void the_input_is_read_with_the_applications_mapper() {
      binding =
          JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build();
      serve(event(OrderShipped.class, ORDER, OrderShipped.class, null, null));
      String cursor = start(ORDER, "{\"order_id\":\"O-2\"}");
      publishOrders(1, 3);

      assertThat(values(poll(ORDER, "{\"order_id\":\"O-2\"}", cursor), "order_id"))
          .containsExactly("O-2");
    }
  }

  @Nested
  class Access {

    private void serveWith(ClewEventAccess<IncidentOpened, ByTeam> access) {
      serve(event(IncidentOpened.class, INCIDENT, ByTeam.class, access, null));
    }

    @Test
    void access_false_is_forbidden_without_data() {
      serveWith((subscription, ctx) -> false);

      JsonRpcException refused = refusal(params(INCIDENT, PAYMENTS, null, ""));

      assertThat(refused.code()).isEqualTo(-32024);
      assertThat(refused).hasMessage("Forbidden");
      assertThat(refused.data()).isNull();
    }

    @Test
    void access_sees_the_arguments_and_the_caller() {
      serveWith((subscription, ctx) ->
          subscription.team().equals("payments") && ctx.identity().equals(ALICE));

      assertThat(poll(INCIDENT, PAYMENTS, null).required("events")).isEmpty();
      assertThat(refusal(params(INCIDENT, "{\"team\":\"search\"}", null, "")).code())
          .isEqualTo(-32024);
      assertThatThrownBy(() -> poll(BOB, params(INCIDENT, PAYMENTS, null, "")))
          .hasMessage("Forbidden");
    }

    @Test
    void access_that_throws_is_an_internal_error_that_leaks_nothing() {
      serveWith((subscription, ctx) -> {
        throw new NoSecrets("s3cret");
      });

      JsonRpcException failed = refusal(params(INCIDENT, PAYMENTS, null, ""));

      assertThat(failed.code()).isEqualTo(-32603);
      assertThat(failed).hasMessage("Internal error");
      assertThat(loudLogs()).contains(INCIDENT, NoSecrets.class.getName()).doesNotContain("s3cret");
    }

    @Test
    void what_access_throws_goes_through_the_translators() {
      translators =
          List.of(
              ClewExceptionTranslator.of(
                  NoSecrets.class, e -> ProtocolError.of(-32050, "Directory is down")));
      serveWith((subscription, ctx) -> {
        throw new NoSecrets("s3cret");
      });

      JsonRpcException failed = refusal(params(INCIDENT, PAYMENTS, null, ""));

      assertThat(failed.code()).isEqualTo(-32050);
      assertThat(failed).hasMessage("Directory is down");
    }

    @Test
    void an_error_from_access_is_not_caught() {
      serveWith((subscription, ctx) -> {
        throw new AssertionError("broken");
      });

      assertThatThrownBy(() -> poll(INCIDENT, PAYMENTS, null))
          .isExactlyInstanceOf(AssertionError.class);
    }
  }

  @Nested
  class The_cursor {

    @Test
    void a_null_cursor_returns_the_head_and_no_events() {
      serveBoth();
      publishOrders(1, 3);

      JsonNode result = poll(ORDER, "null", null);
      publishOrders(4, 4);

      assertThat(result.required("events")).isEmpty();
      assertFlags(result, false, false);
      assertThat(orderIds(pollOrders(cursor(result), ""))).containsExactly("O-4");
    }

    private void assertStartsAtTheHeadTruncated(JsonNode result) {
      assertThat(result.required("events")).isEmpty();
      assertFlags(result, true, false);
    }

    @Test
    void a_cursor_from_other_arguments_starts_at_the_head_truncated() {
      serveBoth();
      String search = start(INCIDENT, "{\"team\":\"search\"}");
      publish(new IncidentOpened("INC-1", "payments", 1));

      JsonNode result = poll(INCIDENT, PAYMENTS, search);
      publish(new IncidentOpened("INC-2", "payments", 1));

      assertStartsAtTheHeadTruncated(result);
      JsonNode next = poll(INCIDENT, PAYMENTS, cursor(result));
      assertThat(values(next, "id")).containsExactly("INC-2");
      assertFlags(next, false, false);
    }

    @Test
    void a_cursor_from_another_caller_starts_at_the_head_truncated() {
      serveBoth();
      String alices = startOrders();
      publishOrders(1, 1);

      assertStartsAtTheHeadTruncated(poll(BOB, params(ORDER, "null", alices, "")));
    }

    @Test
    void a_cursor_of_another_event_starts_at_the_head_truncated() {
      serve(
          event(OrderShipped.class, ORDER, Void.class, null, null),
          event(TicketMoved.class, "ticket_moved", Void.class, null, null));
      String other = start("ticket_moved", "null");
      publishOrders(1, 1);

      assertStartsAtTheHeadTruncated(pollOrders(other, ""));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "forged"})
    void a_forged_cursor_starts_at_the_head_truncated_and_is_not_logged(String forged) {
      serveBoth();
      publishOrders(1, 1);

      assertStartsAtTheHeadTruncated(pollOrders(forged, ""));
      assertThat(loudLogs()).isEmpty();
      assertThat(logs.list)
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.DEBUG);
            assertThat(event.getArgumentArray()).containsExactly(ORDER);
          });
    }

    @Test
    void a_position_that_is_not_a_string_starts_at_the_head_truncated() {
      serveBoth();
      publishOrders(1, 1);
      JsonNode position = wire.createObjectNode().put("offset", 0);
      String sourced = cursors.seal(CursorBinding.of(ORDER, null, ALICE), position);

      assertStartsAtTheHeadTruncated(pollOrders(sourced, ""));
    }

    @Test
    void a_cursor_from_a_replaced_store_starts_at_the_head_truncated() {
      serveBoth();
      String old = startOrders();
      store = new WatchedStore(new InMemoryEventStore(clock, 10));
      serveBoth();
      publishOrders(1, 1);

      assertStartsAtTheHeadTruncated(pollOrders(old, ""));
    }

    @Test
    void a_cursor_is_bound_to_the_arguments_as_sent() {
      serveBoth();
      ObjectNode sent = (ObjectNode) wire.readTree(PAYMENTS);

      String cursor = start(INCIDENT, PAYMENTS);

      assertThat(cursors.open(CursorBinding.of(INCIDENT, sent, ALICE), cursor)).isPresent();
    }
  }

  @Nested
  class The_events {

    @Test
    void events_after_the_cursor_are_returned_with_ids_names_timestamps_and_data() {
      serveBoth();
      publish(new IncidentOpened("INC-0", "payments", 1));
      String cursor = start(INCIDENT, PAYMENTS);
      Instant openedAt = Instant.parse("2025-12-31T23:59:59.5Z");
      publish(
          ClewEventOccurrence.of("PD-1", openedAt, new IncidentOpened("INC-1", "payments", 2)),
          ClewEventOccurrence.of("PD-2", T0, new IncidentOpened("INC-2", "payments", 3)));

      ObjectNode result = (ObjectNode) poll(INCIDENT, PAYMENTS, cursor);

      assertThat(result.remove("cursor").isString()).isTrue();
      assertThat(wire.writeValueAsString(result))
          .isEqualTo(
              "{\"resultType\":\"complete\",\"events\":["
                  + "{\"eventId\":\"PD-1\",\"name\":\"incident_opened\","
                  + "\"timestamp\":\"2025-12-31T23:59:59.500Z\","
                  + "\"data\":{\"id\":\"INC-1\",\"team\":\"payments\",\"severity\":2}},"
                  + "{\"eventId\":\"PD-2\",\"name\":\"incident_opened\","
                  + "\"timestamp\":\"2026-01-01T00:00:00Z\","
                  + "\"data\":{\"id\":\"INC-2\",\"team\":\"payments\",\"severity\":3}}],"
                  + "\"truncated\":false,\"hasMore\":false,\"nextPollMs\":30000}");
    }

    @Test
    void the_auto_filter_drops_non_matching_events_and_the_cursor_moves_past_them() {
      serveBoth();
      String cursor = start(INCIDENT, PAYMENTS);
      publish(
          new IncidentOpened("INC-1", "search", 1),
          new IncidentOpened("INC-2", "payments", 1),
          new IncidentOpened("INC-3", "search", 1));

      JsonNode result = poll(INCIDENT, PAYMENTS, cursor);
      store.trim(INCIDENT, Instant.MAX);

      assertThat(values(result, "id")).containsExactly("INC-2");
      // Nothing was left unread, so trimming it all is no gap.
      assertFlags(poll(INCIDENT, PAYMENTS, cursor(result)), false, false);
    }

    @Test
    void a_predicate_replaces_the_auto_filter() {
      List<ClewIdentity> callers = new ArrayList<>();
      ClewEventPredicate<IncidentOpened, ByTeam> others =
          (event, subscription, ctx) -> {
            callers.add(ctx.identity());
            return !event.team().equals(subscription.team());
          };
      serve(event(IncidentOpened.class, INCIDENT, ByTeam.class, null, others));
      String cursor = start(INCIDENT, PAYMENTS);
      publish(new IncidentOpened("INC-1", "search", 1), new IncidentOpened("INC-2", "payments", 1));

      assertThat(values(poll(INCIDENT, PAYMENTS, cursor), "id")).containsExactly("INC-1");
      assertThat(callers).containsExactly(ALICE, ALICE);
    }

    @Test
    void a_predicate_on_an_event_without_input_gets_null() {
      serveOrders((event, subscription, ctx) -> subscription == null);
      String cursor = startOrders();
      publishOrders(1, 1);

      assertThat(orderIds(pollOrders(cursor, ""))).containsExactly("O-1");
    }

    @Test
    void decimals_keep_their_value_and_scale_from_publish_to_the_wire() {
      serve(event(Invoice.class, "invoice_sent", Void.class, null, null));
      String cursor = start("invoice_sent", "null");
      BigDecimal exact = new BigDecimal("12345678901234567.89");
      BigDecimal amount = new BigDecimal("1.10");
      publish(new Invoice(exact, amount, Map.of("exact", exact)));

      String json = wire.writeValueAsString(poll("invoice_sent", "null", cursor));

      assertThat(json)
          .contains(
              "\"data\":{\"exact\":12345678901234567.89,\"amount\":1.10,"
                  + "\"extras\":{\"exact\":12345678901234567.89}}");
    }

    @Test
    void a_component_hidden_since_publishing_is_not_sent() {
      serve(event(Customer.class, "customer_added", Void.class, null, null));
      String cursor = start("customer_added", "null");
      store("customer_added", "E-1", "{\"name\":\"Ada\",\"taxNumber\":\"T-1\",\"gone\":\"T-2\"}");

      String json = wire.writeValueAsString(poll("customer_added", "null", cursor));

      assertThat(json).contains("\"data\":{\"name\":\"Ada\"}").doesNotContain("T-1", "T-2");
    }

    @ParameterizedTest
    @ValueSource(
        strings = {"{\"id\":\"INC-1\",\"team\":\"payments\"}", "null", "{\"severity\":\"s3cret\"}"})
    void an_event_that_no_longer_reads_is_skipped_and_passed(String json) {
      serveBoth();
      String cursor = start(INCIDENT, PAYMENTS);
      store(INCIDENT, "E-\n1", json);
      publish(new IncidentOpened("INC-2", "payments", 1));

      JsonNode result = poll(INCIDENT, PAYMENTS, cursor);

      assertThat(values(result, "id")).containsExactly("INC-2");
      assertFlags(result, false, false);
      assertThat(poll(INCIDENT, PAYMENTS, cursor(result)).required("events")).isEmpty();
      assertThat(logs.list)
          .filteredOn(event -> event.getLevel() == Level.WARN)
          .singleElement()
          .satisfies(event ->
              assertThat(event.getFormattedMessage())
                  .contains(INCIDENT, "E-1")
                  .doesNotContain("\n"));
      assertThat(loudLogs()).doesNotContain("s3cret");
    }

    @Test
    void a_poll_warns_of_the_first_skipped_event_and_then_of_their_number() {
      serveBoth();
      String cursor = start(INCIDENT, PAYMENTS);
      for (int number = 1; number <= 150; number++) {
        store(INCIDENT, "E-" + number, "{\"severity\":\"s3cret\"}");
      }

      JsonNode result = poll(INCIDENT, PAYMENTS, cursor);

      assertFlags(result, false, false);
      List<String> warnings = messages(Level.WARN);
      assertThat(warnings).hasSize(2);
      assertThat(warnings.getFirst()).contains(INCIDENT, "'E-1'");
      assertThat(warnings.getLast()).contains(INCIDENT, "150");
      assertThat(messages(Level.DEBUG))
          .filteredOn(message -> message.contains("'E-"))
          .hasSize(150)
          .last()
          .asString()
          .contains("'E-150'");
    }

    private List<String> messages(Level level) {
      return logs.list.stream()
          .filter(event -> event.getLevel() == level)
          .map(ILoggingEvent::getFormattedMessage)
          .toList();
    }
  }

  /** Events the present code publishes must all arrive, whatever the mapper leaves out of them. */
  @Nested
  class Members_left_out {

    record Plain(
        String text,
        List<String> list,
        Map<String, String> map,
        Integer boxed,
        int primitive,
        BigDecimal decimal,
        Optional<String> optional,
        OptionalInt optionalInt,
        boolean flag) {}

    record PerComponent(
        @JsonInclude(JsonInclude.Include.NON_NULL) String nonNull,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) String nonEmpty,
        @JsonInclude(JsonInclude.Include.NON_DEFAULT) String nonDefault,
        @JsonInclude(JsonInclude.Include.NON_ABSENT) Optional<String> nonAbsent,
        @JsonInclude(JsonInclude.Include.ALWAYS) String always,
        @JsonInclude(content = JsonInclude.Include.NON_NULL) Map<String, String> content) {}

    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    record PerClass(String text, List<String> list, int number) {}

    record WriteOnly(
        String name, @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) String hidden) {}

    record ReadOnly(
        String name, @JsonProperty(access = JsonProperty.Access.READ_ONLY) String shown) {}

    @JsonIgnoreProperties("hidden")
    record Ignoring(String name, String hidden) {}

    @JsonIgnoreProperties(value = "hidden", allowSetters = true)
    record AllowingSetters(String name, String hidden) {}

    interface Internal {}

    record Viewed(String name, @JsonView(Internal.class) String hidden) {}

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME)
    record Typed(String name) {}

    record WithOthers(String name, @JsonAnyGetter Map<String, Object> others) {}

    record Inner(String text) {}

    record Unwrapped(String name, @JsonUnwrapped Inner inner) {}

    @JsonFilter("brief")
    record Filtered(String name, String hidden) {}

    @JsonSerialize(using = NameOnly.class)
    record OwnSerializer(String name, String hidden) {}

    record RegisteredSerializer(String name, String hidden) {}

    /** The mapper writes {@code isUrgent} and {@code label} too, which no component reads. */
    record Derived(int severity) {
      public boolean isUrgent() {
        return severity == 0;
      }

      @JsonProperty
      String label() {
        return "S" + severity;
      }
    }

    record Omitting(
        @JsonIgnore int ignored,
        @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) int writeOnly,
        @JsonProperty(access = JsonProperty.Access.READ_ONLY) int readOnly) {}

    @JsonFilter("brief")
    record FilteredNumber(String name, int hidden) {}

    @JsonSerialize(using = NameOnly.class)
    record OwnSerializerNumber(String name, int hidden) {}

    record Line(int cents, boolean paid) {}

    record Nested(Line line, List<Line> lines) {}

    record NestedOmitting(Omitting omitting, FilteredNumber filtered, OwnSerializerNumber own) {}

    /** Writes only a name, whatever else the record has. */
    static final class NameOnly extends ValueSerializer<Record> {
      @Override
      public void serialize(Record value, JsonGenerator json, SerializationContext context) {
        json.writeStartObject();
        json.writeStringProperty("name", "n");
        json.writeEndObject();
      }
    }

    private static JsonMapper.Builder mapper(JsonInclude.Include inclusion) {
      return JsonMapper.builder()
          .changeDefaultPropertyInclusion(
              value -> value.withValueInclusion(inclusion).withContentInclusion(inclusion))
          .filterProvider(
              new SimpleFilterProvider()
                  .addFilter("brief", SimpleBeanPropertyFilter.serializeAllExcept("hidden")))
          .addModule(new SimpleModule().addSerializer(RegisteredSerializer.class, new NameOnly()));
    }

    /** Strict with what a client sends, as an application may be. */
    private static JsonMapper strict(JsonInclude.Include inclusion) {
      return mapper(inclusion)
          .enable(
              DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
              DeserializationFeature.FAIL_ON_IGNORED_PROPERTIES,
              DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES,
              DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
          .build();
    }

    static Stream<JsonMapper> mappers() {
      return Stream.of(
          strict(JsonInclude.Include.ALWAYS),
          strict(JsonInclude.Include.NON_NULL),
          strict(JsonInclude.Include.NON_DEFAULT),
          mapper(JsonInclude.Include.ALWAYS).build(),
          mapper(JsonInclude.Include.NON_NULL).build(),
          mapper(JsonInclude.Include.NON_ABSENT).build(),
          mapper(JsonInclude.Include.NON_EMPTY).build(),
          mapper(JsonInclude.Include.NON_DEFAULT).build(),
          mapper(JsonInclude.Include.ALWAYS)
              .enable(SerializationFeature.WRAP_ROOT_VALUE)
              .enable(DeserializationFeature.UNWRAP_ROOT_VALUE)
              .build());
    }

    private static List<Record> published() {
      return List.of(
          new Plain(null, null, null, null, 0, null, null, null, false),
          new Plain(
              "",
              List.of(),
              Map.of(),
              0,
              0,
              BigDecimal.ZERO,
              Optional.empty(),
              OptionalInt.empty(),
              false),
          new PerComponent(null, null, null, null, null, null),
          new PerComponent("", "", "", Optional.empty(), "", Map.of()),
          new PerClass(null, null, 0),
          new PerClass("", List.of(), 0),
          new WriteOnly("n", "h"),
          new ReadOnly("n", "s"),
          new Ignoring("n", "h"),
          new AllowingSetters("n", "h"),
          new Viewed("n", "h"),
          new Typed("n"),
          new WithOthers("n", Map.of("k", 1)),
          new Unwrapped("n", null),
          new Unwrapped("n", new Inner("t")),
          new Filtered("n", "h"),
          new OwnSerializer("n", "h"),
          new RegisteredSerializer("n", "h"),
          new Derived(0),
          new Omitting(7, 7, 7),
          new FilteredNumber("n", 7),
          new OwnSerializerNumber("n", 7),
          new Nested(new Line(0, false), List.of(new Line(0, false))),
          new NestedOmitting(
              new Omitting(7, 7, 7), new FilteredNumber("n", 7), new OwnSerializerNumber("n", 7)));
    }

    @ParameterizedTest
    @MethodSource("mappers")
    void every_event_published_now_arrives(JsonMapper mapper) {
      binding = mapper;
      assertThat(published())
          .allSatisfy(payload -> {
            serve(event(payload.getClass(), "published", Void.class, null, null));
            String cursor = start("published", "null");
            publish(payload);

            JsonNode result = poll("published", "null", cursor);

            assertThat(result.required("events")).hasSize(1);
            assertFlags(result, false, false);
          });
    }

    @ParameterizedTest
    @MethodSource("mappers")
    void an_event_with_a_component_since_removed_arrives(JsonMapper mapper) {
      binding = mapper;
      serve(event(OrderShipped.class, ORDER, Void.class, null, null));
      String cursor = startOrders();
      String stored = "{\"orderId\":\"O-1\",\"carrier\":\"C\"}";
      store(
          ORDER,
          "E-1",
          mapper.isEnabled(DeserializationFeature.UNWRAP_ROOT_VALUE)
              ? "{\"OrderShipped\":" + stored + "}"
              : stored);

      JsonNode result = pollOrders(cursor, "");

      assertThat(result.required("events")).hasSize(1);
      assertFlags(result, false, false);
    }

    record Renamed(@JsonAlias("team") String owner) {}

    @Test
    void a_member_stored_under_an_alias_is_there() {
      serve(event(Renamed.class, "renamed", Void.class, null, null));
      String cursor = start("renamed", "null");
      store("renamed", "E-1", "{\"team\":\"payments\"}");

      assertThat(values(poll("renamed", "null", cursor), "owner")).containsExactly("payments");
    }

    record Acknowledged(String name, boolean acknowledged) {}

    @JsonSerialize(using = NameOnly.class)
    record AcknowledgedOwnSerializer(String name, boolean acknowledged) {}

    @JsonDeserialize(using = NeverAcknowledged.class)
    record AcknowledgedOwnDeserializer(String name, boolean acknowledged) {}

    @JsonFilter("brief")
    record AcknowledgedFiltered(String name, @JsonAlias("seen") boolean acknowledged) {}

    static final class NeverAcknowledged extends ValueDeserializer<AcknowledgedOwnDeserializer> {
      @Override
      public AcknowledgedOwnDeserializer deserialize(
          JsonParser parser, DeserializationContext context) {
        parser.skipChildren();
        return new AcknowledgedOwnDeserializer("n", false);
      }
    }

    static Stream<Arguments> nulls_for_a_primitive() {
      return mappers()
          .flatMap(mapper ->
              Stream.of(
                      Acknowledged.class,
                      AcknowledgedOwnSerializer.class,
                      AcknowledgedOwnDeserializer.class,
                      AcknowledgedFiltered.class)
                  .map(type -> arguments(mapper, type)));
    }

    /** As when a {@code Boolean} became a {@code boolean}: false was never published. */
    @ParameterizedTest
    @MethodSource("nulls_for_a_primitive")
    void a_null_stored_for_what_is_now_a_primitive_is_skipped(JsonMapper mapper, Class<?> type) {
      binding = mapper;
      serve(event(type, "acknowledged", Void.class, null, null));
      String cursor = start("acknowledged", "null");
      String name = type == AcknowledgedFiltered.class ? "seen" : "acknowledged";
      for (String value : List.of("null", "false")) {
        String stored = "{\"name\":\"n\",\"%s\":%s}".formatted(name, value);
        store(
            "acknowledged",
            "E-" + value,
            mapper.isEnabled(DeserializationFeature.UNWRAP_ROOT_VALUE)
                ? "{\"%s\":%s}".formatted(type.getSimpleName(), stored)
                : stored);
      }

      JsonNode result = poll("acknowledged", "null", cursor);

      assertThat(result.required("events").valueStream())
          .extracting(event -> event.required("eventId").stringValue())
          .containsExactly("E-false");
      assertFlags(result, false, false);
      assertThat(loudLogs()).contains("E-null");
    }

    static Stream<Arguments> predicates() {
      ClewEventPredicate<IncidentOpened, Void> dereferences =
          (event, subscription, ctx) -> !event.team().isEmpty();
      return Stream.of(
          arguments(Named.of("no predicate", null)),
          arguments(Named.of("a predicate", dereferences)));
    }

    @ParameterizedTest
    @MethodSource("predicates")
    void an_event_stored_before_a_required_string_was_added_is_skipped_and_passed(
        ClewEventPredicate<IncidentOpened, Void> predicate) {
      serve(event(IncidentOpened.class, INCIDENT, Void.class, null, predicate));
      String before = start(INCIDENT, "null");
      store(INCIDENT, "E-1", "{\"id\":\"INC-1\",\"severity\":1}");

      JsonNode skipped = poll(INCIDENT, "null", before);
      publish(new IncidentOpened("INC-2", "payments", 1));

      assertThat(skipped.required("events")).isEmpty();
      assertFlags(skipped, false, false);
      assertThat(loudLogs()).contains(INCIDENT, "E-1").doesNotContain("INC-1");
      logs.list.clear();
      assertThat(values(poll(INCIDENT, "null", cursor(skipped)), "id")).containsExactly("INC-2");
      assertThat(loudLogs()).isEmpty();
    }
  }

  @Nested
  class Failures {

    @Test
    void a_predicate_that_throws_leaks_nothing_and_moves_nothing() {
      boolean[] failing = {true};
      serveOrders((event, subscription, ctx) -> {
        if (failing[0] && event.orderId().equals("O-2")) {
          throw new NoSecrets(event.orderId());
        }
        return true;
      });
      String cursor = startOrders();
      publishOrders(1, 3);

      JsonRpcException failed = refusal(params(ORDER, "null", cursor, ""));

      assertThat(failed.code()).isEqualTo(-32603);
      assertThat(failed).hasMessage("Internal error");
      assertThat(failed.data()).isNull();
      assertThat(loudLogs()).contains(ORDER, NoSecrets.class.getName()).doesNotContain("O-2");
      failing[0] = false;
      JsonNode retried = pollOrders(cursor, "");
      assertThat(orderIds(retried)).containsExactly("O-1", "O-2", "O-3");
      assertFlags(retried, false, false);
    }

    @Test
    void a_predicates_protocol_error_is_sent() {
      serveOrders((event, subscription, ctx) -> {
        throw new ClewProtocolException(ProtocolError.of(-32050, "Try later"));
      });
      String cursor = startOrders();
      publishOrders(1, 1);

      assertThat(refusal(params(ORDER, "null", cursor, ""))).hasMessage("Try later");
    }

    static Stream<Arguments> unreadable_events() {
      return Stream.of(
          // The filter reads the component.
          arguments(BySecret.class, "{\"secret\":\"s3cret\"}"),
          // Only the mapper reads it, to write the data.
          arguments(Void.class, "null"));
    }

    @ParameterizedTest
    @MethodSource("unreadable_events")
    void an_accessor_that_throws_leaks_nothing(Class<?> input, String arguments) {
      serve(event(Unreadable.class, "unreadable", input, null, null));
      String cursor = start("unreadable", arguments);
      store("unreadable", "E-1", "{\"secret\":\"s3cret\"}");

      JsonRpcException failed = refusal(params("unreadable", arguments, cursor, ""));

      assertThat(failed).hasMessage("Internal error");
      assertThat(loudLogs())
          .contains("unreadable", NoSecrets.class.getName())
          .doesNotContain("s3cret");
    }

    @ParameterizedTest
    @MethodSource("unreadable_events")
    void what_an_accessor_throws_goes_through_the_translators(Class<?> input, String arguments) {
      translators =
          List.of(
              ClewExceptionTranslator.of(
                  NoSecrets.class, e -> ProtocolError.of(-32050, "No secrets")));
      serve(event(Unreadable.class, "unreadable", input, null, null));
      String cursor = start("unreadable", arguments);
      store("unreadable", "E-1", "{\"secret\":\"s3cret\"}");

      assertThat(refusal(params("unreadable", arguments, cursor, ""))).hasMessage("No secrets");
    }

    @Test
    void a_number_that_is_not_finite_is_an_internal_error() {
      translators =
          List.of(
              ClewExceptionTranslator.of(
                  IllegalArgumentException.class, e -> ProtocolError.invalidParams("Your fault")));
      serve(event(Reading.class, "reading_taken", Void.class, null, null));
      String cursor = start("reading_taken", "null");
      store("reading_taken", "E-1", "{\"value\":\"NaN\"}");

      JsonRpcException failed = refusal(params("reading_taken", "null", cursor, ""));

      assertThat(failed.code()).isEqualTo(-32603);
      assertThat(loudLogs()).contains("reading_taken", "E-1");
    }

    @Test
    void a_store_that_fails_is_left_to_the_transport() {
      serveBoth();
      String cursor = startOrders();
      IllegalStateException down = new IllegalStateException("no database");
      store.beforeRead =
          () -> {
            throw down;
          };

      assertThatThrownBy(() -> pollOrders(cursor, "")).isSameAs(down);
    }
  }

  @Nested
  class Max_age {

    @Test
    void max_age_is_ignored_with_a_null_cursor() {
      serveBoth();
      publishOrders(1, 1);
      clock.advance(Duration.ofMinutes(5));

      JsonNode result = pollOrders(null, ",\"maxAgeMs\":0");

      assertThat(result.required("events")).isEmpty();
      assertFlags(result, false, false);
    }

    @Test
    void max_age_zero_with_an_old_cursor_is_truncated_with_no_older_events() {
      serveBoth();
      String cursor = startOrders();
      publishOrders(1, 2);
      clock.advance(Duration.ofMillis(1));

      JsonNode result = pollOrders(cursor, ",\"maxAgeMs\":0");
      publishOrders(3, 3);

      assertThat(result.required("events")).isEmpty();
      assertFlags(result, true, false);
      JsonNode next = pollOrders(cursor(result), ",\"maxAgeMs\":0");
      assertThat(orderIds(next)).containsExactly("O-3");
      assertFlags(next, false, false);
    }

    @Test
    void older_events_are_left_out_and_reported() {
      serveBoth();
      String cursor = startOrders();
      publishOrders(1, 1);
      clock.advance(Duration.ofMinutes(5));
      publishOrders(2, 2);

      JsonNode result = pollOrders(cursor, ",\"maxAgeMs\":60000");

      assertThat(orderIds(result)).containsExactly("O-2");
      assertFlags(result, true, false);
      assertFlags(pollOrders(cursor, ",\"maxAgeMs\":300000"), false, false);
    }

    /** The last reaches back to one millisecond before 1970. */
    @ParameterizedTest
    @ValueSource(strings = {"99999999999999999999999", "9223372036854775807", "1767225600001"})
    void an_age_reaching_back_before_1970_is_no_floor(String maxAgeMs) {
      serveBoth();
      String cursor = startOrders();
      publishOrders(1, 1);

      JsonNode result = pollOrders(cursor, ",\"maxAgeMs\":" + maxAgeMs);

      assertThat(orderIds(result)).containsExactly("O-1");
      assertFlags(result, false, false);
      assertThat(store.floors).hasSize(1).containsOnlyNulls();
    }

    @Test
    void an_age_reaching_back_to_1970_is_a_floor() {
      serveBoth();

      pollOrders(startOrders(), ",\"maxAgeMs\":1767225600000");

      assertThat(store.floors).containsExactly(Instant.EPOCH);
    }

    @Test
    void every_batch_gets_the_same_floor() {
      serve(event(IncidentOpened.class, INCIDENT, ByTeam.class, null, null));
      String cursor = start(INCIDENT, PAYMENTS);
      publishIncidents("search", 250);
      store.beforeRead = () -> clock.advance(Duration.ofMinutes(1));

      JsonNode result = poll(ALICE, params(INCIDENT, PAYMENTS, cursor, ",\"maxAgeMs\":1000"));

      assertFlags(result, false, false);
      assertThat(store.floors).hasSize(3).containsOnly(T0.minusMillis(1000));
    }
  }

  private void publishIncidents(String team, int count) {
    publish(
        IntStream.rangeClosed(1, count)
            .mapToObj(number -> new IncidentOpened(team + "-" + number, team, 1))
            .toArray());
  }

  @Nested
  class Limits {

    @Test
    void max_events_defaults_to_100_and_caps_at_1000() {
      serveBoth();
      String cursor = startOrders();
      publishOrders(1, 1001);

      assertThat(orderIds(pollOrders(cursor, ""))).isEqualTo(orders(1, 100));
      assertThat(orderIds(pollOrders(cursor, ",\"maxEvents\":7"))).isEqualTo(orders(1, 7));
      assertThat(orderIds(pollOrders(cursor, ",\"maxEvents\":1001"))).isEqualTo(orders(1, 1000));
      // 2^32 + 1, which is 1 as an int, and one past every long.
      assertThat(orderIds(pollOrders(cursor, ",\"maxEvents\":4294967297"))).hasSize(1000);
      assertThat(orderIds(pollOrders(cursor, ",\"maxEvents\":99999999999999999999"))).hasSize(1000);
    }

    @Test
    void has_more_is_true_when_the_read_stopped_before_the_end() {
      serveBoth();
      String cursor = startOrders();
      publishOrders(1, 101);

      JsonNode result = pollOrders(cursor, "");

      assertFlags(result, false, true);
      JsonNode rest = pollOrders(cursor(result), "");
      assertThat(orderIds(rest)).containsExactly("O-101");
      assertFlags(rest, false, false);
    }

    @Test
    void a_poll_that_stops_inside_a_batch_resumes_without_a_repeat_or_a_gap() {
      serveBoth();
      String cursor = startOrders();
      publishOrders(1, 5);

      JsonNode first = pollOrders(cursor, ",\"maxEvents\":2");
      JsonNode second = pollOrders(cursor(first), ",\"maxEvents\":2");
      JsonNode third = pollOrders(cursor(second), ",\"maxEvents\":2");

      assertThat(orderIds(first)).containsExactly("O-1", "O-2");
      assertThat(orderIds(second)).containsExactly("O-3", "O-4");
      assertThat(orderIds(third)).containsExactly("O-5");
      assertFlags(first, false, true);
      assertFlags(second, false, true);
      assertFlags(third, false, false);
    }

    @Test
    void exactly_max_events_that_end_the_log_leave_no_more() {
      serveBoth();
      String cursor = startOrders();
      publishOrders(1, 100);

      assertFlags(pollOrders(cursor, ""), false, false);
      assertFlags(pollOrders(cursor, ",\"maxEvents\":99"), false, true);
    }

    @Test
    void trimmed_past_the_cursor_is_truncated() {
      serveBoth();
      String cursor = startOrders();
      publishOrders(1, 2);
      clock.advance(Duration.ofHours(2));
      publishOrders(3, 3);
      store.trim(ORDER, clock.instant());

      JsonNode result = pollOrders(cursor, "");

      assertThat(orderIds(result)).containsExactly("O-3");
      assertFlags(result, true, false);
    }

    @Test
    void a_trim_that_only_the_second_batch_meets_is_truncated() {
      serveBoth();
      String cursor = start(INCIDENT, PAYMENTS);
      publishIncidents("search", 120);
      clock.advance(Duration.ofHours(2));
      publishIncidents("payments", 1);
      store.beforeRead =
          () -> {
            if (store.limits.size() == 2) {
              store.trim(INCIDENT, clock.instant());
            }
          };

      JsonNode result = poll(INCIDENT, PAYMENTS, cursor);

      assertThat(values(result, "id")).containsExactly("payments-1");
      assertFlags(result, true, false);
    }

    @Test
    void a_gap_in_the_first_batch_is_still_reported_after_the_second() {
      serveBoth();
      String cursor = start(INCIDENT, PAYMENTS);
      publishIncidents("payments", 1);
      clock.advance(Duration.ofHours(2));
      publishIncidents("search", 150);
      store.trim(INCIDENT, clock.instant());

      assertFlags(poll(INCIDENT, PAYMENTS, cursor), true, false);
      assertThat(store.limits).hasSize(2);
    }

    @Test
    void a_poll_that_stops_inside_the_second_batch_keeps_the_gap_of_the_first() {
      serveBoth();
      String cursor = start(INCIDENT, PAYMENTS);
      publishIncidents("payments", 1);
      clock.advance(Duration.ofHours(2));
      publishIncidents("search", 120);
      publishIncidents("payments", 3);
      store.trim(INCIDENT, clock.instant());

      JsonNode result = poll(ALICE, params(INCIDENT, PAYMENTS, cursor, ",\"maxEvents\":2"));
      JsonNode rest = poll(INCIDENT, PAYMENTS, cursor(result));

      assertThat(store.limits).startsWith(100, 100);
      assertThat(values(result, "id")).containsExactly("payments-1", "payments-2");
      assertFlags(result, true, true);
      assertThat(values(rest, "id")).containsExactly("payments-3");
      assertFlags(rest, false, false);
    }

    @Test
    void a_narrow_filter_stops_at_the_scan_limit_with_has_more() {
      store = new WatchedStore(new InMemoryEventStore(clock, 30_000));
      serveBoth();
      String cursor = start(INCIDENT, PAYMENTS);
      publishIncidents("search", 25_000);

      JsonNode first = poll(INCIDENT, PAYMENTS, cursor);
      JsonNode second = poll(INCIDENT, PAYMENTS, cursor(first));
      JsonNode third = poll(INCIDENT, PAYMENTS, cursor(second));
      publishIncidents("payments", 1);
      JsonNode fourth = poll(INCIDENT, PAYMENTS, cursor(third));

      assertThat(List.of(first, second, third))
          .allSatisfy(result -> assertThat(result.required("events")).isEmpty());
      assertFlags(first, false, true);
      assertFlags(second, false, true);
      assertFlags(third, false, false);
      assertThat(values(fourth, "id")).containsExactly("payments-1");
      assertFlags(fourth, false, false);
    }

    @Test
    void a_scan_limit_that_ends_the_log_leaves_no_more() {
      settings = new EventSettings(100, 1000, 250);
      serveBoth();
      String cursor = start(INCIDENT, PAYMENTS);
      publishIncidents("search", 250);

      assertFlags(poll(INCIDENT, PAYMENTS, cursor), false, false);
      assertThat(store.limits).containsExactly(100, 100, 50);
    }

    @Test
    void a_batch_holds_at_least_100_and_as_many_as_the_client_may_get() {
      serveBoth();
      String cursor = startOrders();

      pollOrders(cursor, ",\"maxEvents\":1");
      pollOrders(cursor, ",\"maxEvents\":300");

      assertThat(store.limits).containsExactly(100, 300);
    }
  }

  @Nested
  class Concurrently {

    @Test
    void paging_while_another_thread_publishes_returns_each_event_once() {
      int count = 5_000;
      serveOrders((event, subscription, ctx) -> true);
      String cursor = startOrders();
      List<String> seen = new ArrayList<>();
      CompletableFuture<Void> publisher =
          CompletableFuture.runAsync(() -> {
            for (int number = 1; number <= count; number++) {
              publishOrders(number, number);
            }
          });

      boolean finished;
      JsonNode result;
      do {
        finished = publisher.isDone();
        result = pollOrders(cursor, ",\"maxEvents\":7");
        assertThat(result.required("truncated").booleanValue()).isFalse();
        seen.addAll(orderIds(result));
        cursor = cursor(result);
      } while (!finished || result.required("hasMore").booleanValue());

      publisher.join();
      assertThat(seen).isEqualTo(orders(1, count));
    }
  }
}
