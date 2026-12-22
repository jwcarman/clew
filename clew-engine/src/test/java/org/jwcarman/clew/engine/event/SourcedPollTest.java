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
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.micrometer.observation.ObservationRegistry;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Supplier;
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
import org.jwcarman.clew.api.event.ClewEventReadContext;
import org.jwcarman.clew.api.event.ClewEventSource;
import org.jwcarman.clew.engine.RecordingSink;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.access.HandlerGate;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.encryption.EncryptionKeys;
import org.jwcarman.clew.engine.encryption.Sealer;
import org.jwcarman.clew.engine.handler.ExceptionTranslators;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.observe.ClewObservations;
import org.jwcarman.clew.engine.observe.ClewRequestObservationContext;
import org.jwcarman.clew.engine.tool.ToolSchemaGenerator;
import org.slf4j.LoggerFactory;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class SourcedPollTest {

  record OrderShipped(String orderId) {}

  record ByCustomer(String customer) {}

  record OutboxPosition(long seq) {}

  /** {@link OutboxPosition} after its author added a component. */
  record PartitionedPosition(long seq, int partition) {}

  record Checkpoint(String region, Mark mark, long seq) {}

  record Mark(String note, BigDecimal score) {}

  static class NoSecrets extends RuntimeException {
    private static final long serialVersionUID = 1L;

    NoSecrets(String secret) {
      super("cannot show " + secret);
    }
  }

  /** A record that is written only when it says "ok": its accessor quotes any other value. */
  record Refusing(String value) {
    @Override
    public String value() {
      if (!"ok".equals(value)) {
        throw new NoSecrets(value);
      }
      return value;
    }
  }

  record Customer(
      String name, @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) String taxNumber) {}

  record Invoice(BigDecimal amount, Map<String, Object> extras) {}

  record Reading(double value) {}

  /** A source that answers as a test tells it to, and notes what it was asked. */
  static final class Feed<E, C> implements ClewEventSource<E, ByCustomer, C> {

    private final Supplier<C> head;
    private final BiFunction<C, ClewEventReadContext, ClewEventPage<E, C>> read;
    private final List<C> afters = new ArrayList<>();
    private final List<ClewEventReadContext> reads = new ArrayList<>();
    private final List<ClewIdentity> callers = new ArrayList<>();
    private final List<ByCustomer> subscriptions = new ArrayList<>();
    private int heads;

    Feed(Supplier<C> head, BiFunction<C, ClewEventReadContext, ClewEventPage<E, C>> read) {
      this.head = head;
      this.read = read;
    }

    @Override
    public C head(ByCustomer subscription, ClewEventContext ctx) {
      heads++;
      subscriptions.add(subscription);
      callers.add(ctx.identity());
      return head.get();
    }

    @Override
    public ClewEventPage<E, C> read(C after, ByCustomer subscription, ClewEventReadContext ctx) {
      afters.add(after);
      reads.add(ctx);
      subscriptions.add(subscription);
      callers.add(ctx.identity());
      return read.apply(after, ctx);
    }
  }

  private static final String ORDER = "order_shipped";
  private static final String ACME = "{\"customer\":\"acme\"}";
  private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");
  private static final ClewIdentity ALICE = new ClewIdentity(null, "alice", ClewClaims.NONE);

  private final JsonMapper wire = JsonRpcCodec.wireMapper();
  private final Clock clock = Clock.fixed(T0, ZoneOffset.UTC);
  private final EventCursors cursors =
      new EventCursors(new Sealer(EncryptionKeys.ephemeral()), wire);
  private final EventSettings settings = new EventSettings(100, 1000, 10_000);
  private final Logger logger = (Logger) LoggerFactory.getLogger("org.jwcarman.clew.engine");
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

  private final ObservationRegistry registry = ObservationRegistry.create();
  private final ClewObservations observations = new ClewObservations(registry);

  private JsonMapper binding = JsonMapper.builder().build();
  private List<ClewExceptionTranslator<?>> translators = List.of();
  private MethodRegistry methods;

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

  private void serve(
      Class<?> payload,
      ClewEventSource<?, ?, ?> source,
      Type cursorType,
      ClewEventAccess<?, ?> access) {
    EventDeclaration declaration =
        new EventDeclaration(
            payload,
            ORDER,
            null,
            "It happened",
            ByCustomer.class,
            null,
            Duration.ofSeconds(30),
            EventBeans.of(access, ByCustomer.class),
            null,
            EventBeans.of(source, ByCustomer.class),
            cursorType);
    serve(declaration);
  }

  private void serve(EventDeclaration declaration) {
    EventCatalog catalog =
        EventCatalog.of(
            List.of(declaration),
            new ToolSchemaGenerator(binding),
            (handler, bean) -> HandlerGate.OPEN);
    HandlerFailures failures =
        new HandlerFailures(new ExceptionTranslators(translators), wire, binding);
    HostedPoll hosted =
        new HostedPoll(
            new InMemoryEventStore(clock, 10),
            cursors,
            settings,
            binding,
            clock,
            failures,
            observations);
    SourcedPoll sourced =
        new SourcedPoll(cursors, settings, binding, clock, failures, observations);
    methods = new MethodRegistry();
    new EventHandlers(catalog, hosted, sourced, wire, binding, failures, observations)
        .registerWith(methods);
  }

  /** Serves the same event as one clew stores. */
  private void serveHosted() {
    serve(
        new EventDeclaration(
            OrderShipped.class,
            ORDER,
            null,
            "It happened",
            ByCustomer.class,
            Duration.ofHours(1),
            Duration.ofSeconds(30),
            null,
            EventBeans.of((payload, input, ctx) -> true, ByCustomer.class),
            null,
            null));
  }

  private <C> Feed<OrderShipped, C> serve(Feed<OrderShipped, C> feed, Type cursorType) {
    serve(OrderShipped.class, feed, cursorType, null);
    return feed;
  }

  /** Serves a feed whose head is 7 and whose every read gives {@code page}. */
  private Feed<OrderShipped, Long> servePage(ClewEventPage<OrderShipped, Long> page) {
    return serve(new Feed<>(() -> 7L, (after, ctx) -> page), Long.class);
  }

  private static <C> Feed<OrderShipped, C> emptyAt(C head) {
    return new Feed<>(() -> head, (after, ctx) -> ClewEventPage.of(List.of(), after));
  }

  private static ClewEventOccurrence<OrderShipped> order(int number, Instant at) {
    return ClewEventOccurrence.of("E-" + number, at, new OrderShipped("O-" + number));
  }

  private static List<ClewEventOccurrence<OrderShipped>> orders(int count) {
    return IntStream.rangeClosed(1, count).mapToObj(number -> order(number, T0)).toList();
  }

  private JsonNode poll(String cursor, String more) {
    String params =
        "{\"name\":\"%s\",\"arguments\":%s,\"cursor\":%s%s}"
            .formatted(ORDER, ACME, cursor == null ? "null" : '"' + cursor + '"', more);
    return methods
        .find("events/poll")
        .orElseThrow()
        .handle(
            wire.readTree(params),
            new RequestContext(null, ALICE, null, null),
            new RecordingSink());
  }

  private JsonNode poll(String cursor) {
    return poll(cursor, "");
  }

  private String start() {
    return cursor(poll(null));
  }

  private JsonRpcException refusal(String cursor, String more) {
    return catchThrowableOfType(JsonRpcException.class, () -> poll(cursor, more));
  }

  private JsonRpcException refusal(String cursor) {
    return refusal(cursor, "");
  }

  private static String cursor(JsonNode result) {
    return result.required("cursor").stringValue();
  }

  private static List<String> eventIds(JsonNode result) {
    return result
        .required("events")
        .valueStream()
        .map(event -> event.required("eventId").stringValue())
        .toList();
  }

  private static void assertFlags(JsonNode result, boolean truncated, boolean hasMore) {
    assertThat(result.required("truncated").booleanValue()).as("truncated").isEqualTo(truncated);
    assertThat(result.required("hasMore").booleanValue()).as("hasMore").isEqualTo(hasMore);
  }

  private static void assertInternalError(JsonRpcException failed) {
    assertThat(failed.code()).isEqualTo(-32603);
    assertThat(failed).hasMessage("Internal error");
    assertThat(failed.data()).isNull();
  }

  /** Every message logged at any level, with those of the exceptions logged. */
  private String allLogs() {
    StringBuilder text = new StringBuilder();
    for (ILoggingEvent event : List.copyOf(logs.list)) {
      text.append(event.getFormattedMessage()).append('\n');
      for (IThrowableProxy at = event.getThrowableProxy(); at != null; at = at.getCause()) {
        text.append(at.getMessage()).append('\n');
      }
    }
    return text.toString();
  }

  /** One ERROR line, and nothing else, says what the source did wrong. */
  private void assertSourceBug(JsonRpcException failed, String bug) {
    assertInternalError(failed);
    assertThat(logs.list)
        .singleElement()
        .satisfies(event -> {
          assertThat(event.getLevel()).isEqualTo(Level.ERROR);
          assertThat(event.getFormattedMessage())
              .contains("'" + ORDER + "'", Feed.class.getName(), bug);
          assertThat(event.getThrowableProxy()).isNull();
        });
  }

  @Nested
  class The_cursor {

    @Test
    void null_cursor_seals_the_sources_head() {
      Feed<OrderShipped, Long> feed = serve(emptyAt(41L), Long.class);

      JsonNode result = poll(null);

      assertThat(result.required("events")).isEmpty();
      assertFlags(result, false, false);
      assertThat(feed.afters).isEmpty();
      poll(cursor(result));
      assertThat(feed.afters).containsExactly(41L);
    }

    @Test
    void the_source_reads_after_its_own_typed_position() {
      Feed<OrderShipped, OutboxPosition> feed =
          serve(
              new Feed<>(
                  () -> new OutboxPosition(5),
                  (after, ctx) -> ClewEventPage.of(orders(1), new OutboxPosition(after.seq() + 1))),
              OutboxPosition.class);

      JsonNode first = poll(start());
      poll(cursor(first));

      assertThat(eventIds(first)).containsExactly("E-1");
      assertThat(feed.afters).containsExactly(new OutboxPosition(5), new OutboxPosition(6));
      assertThat(feed.heads).isEqualTo(1);
    }

    @Test
    void the_source_gets_the_arguments_and_the_caller() {
      Feed<OrderShipped, Long> feed = serve(emptyAt(1L), Long.class);

      poll(start());

      assertThat(feed.subscriptions)
          .containsExactly(new ByCustomer("acme"), new ByCustomer("acme"));
      assertThat(feed.callers).containsExactly(ALICE, ALICE);
    }

    private void assertStartsAtTheHeadTruncated(Feed<?, ?> feed, String cursor) {
      feed.heads = 0;
      logs.list.clear();

      JsonNode result = poll(cursor);

      assertThat(result.required("events")).isEmpty();
      assertFlags(result, true, false);
      assertThat(feed.heads).isEqualTo(1);
      assertThat(feed.afters).isEmpty();
      assertThat(logs.list)
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.DEBUG);
            assertThat(event.getFormattedMessage())
                .isEqualTo(
                    "Event 'order_shipped': the cursor does not open; the poll starts from now,"
                        + " truncated");
          });
      poll(cursor(result));
      assertThat(feed.afters).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "forged"})
    void a_forged_cursor_starts_at_the_head_truncated(String forged) {
      assertStartsAtTheHeadTruncated(serve(emptyAt(1L), Long.class), forged);
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"5\"", "5", "[]", "[null]", "[\"5\",\"6\"]", "{\"0\":\"5\"}"})
    void only_an_array_of_one_position_opens(String sealed) {
      CursorBinding subscription = CursorBinding.of(ORDER, (ObjectNode) wire.readTree(ACME), ALICE);
      String cursor = cursors.seal(subscription, wire.readTree(sealed));

      assertStartsAtTheHeadTruncated(serve(emptyAt("1"), String.class), cursor);
    }

    @Test
    void a_position_that_no_longer_reads_starts_at_the_head_truncated() {
      serve(emptyAt(new OutboxPosition(5)), OutboxPosition.class);
      String old = start();

      assertStartsAtTheHeadTruncated(
          serve(emptyAt(new PartitionedPosition(9, 1)), PartitionedPosition.class), old);
      assertStartsAtTheHeadTruncated(serve(emptyAt(9L), Long.class), old);
    }

    @Test
    void a_cursor_does_not_survive_the_event_becoming_hosted() {
      serve(emptyAt("5"), String.class);
      String sourced = start();
      serveHosted();

      assertFlags(poll(sourced), true, false);
    }

    @Test
    void a_cursor_does_not_survive_the_event_getting_a_source() {
      serveHosted();
      String hosted = start();

      assertStartsAtTheHeadTruncated(serve(emptyAt("5"), String.class), hosted);
    }
  }

  @Nested
  class Positions {

    private static JsonMapper mapper(JsonInclude.Include inclusion) {
      return JsonMapper.builder()
          .changeDefaultPropertyInclusion(
              value -> value.withValueInclusion(inclusion).withContentInclusion(inclusion))
          .build();
    }

    static Stream<Arguments> positions() {
      Map<Type, List<Object>> positions =
          Map.of(
              Long.class,
              List.of(9_007_199_254_740_993L, Long.MAX_VALUE, 0L),
              BigDecimal.class,
              List.of(new BigDecimal("12345678901234567890.120"), new BigDecimal("1E+3")),
              BigInteger.class,
              List.of(BigInteger.TEN.pow(40).add(BigInteger.ONE)),
              String.class,
              List.of("", "é\u2028\"\\"),
              Checkpoint.class,
              List.of(
                  new Checkpoint(null, null, 1),
                  new Checkpoint("eu", new Mark(null, null), 9_007_199_254_740_993L),
                  new Checkpoint("eu", new Mark(null, new BigDecimal("1.10")), 1)),
              new TypeReference<Map<Integer, Long>>() {}.getType(),
              List.of(Map.of(), Map.of(0, 9_007_199_254_740_993L, 11, 5L, 2, 7L)),
              new TypeReference<Map<String, Object>>() {}.getType(),
              List.of(Map.of("at", new BigDecimal("12345678901234567.890"))));
      return Stream.of(
              Named.of("default", JsonMapper.builder().build()),
              Named.of("NON_NULL", mapper(JsonInclude.Include.NON_NULL)),
              Named.of("NON_DEFAULT", mapper(JsonInclude.Include.NON_DEFAULT)))
          .flatMap(mapper ->
              positions.entrySet().stream()
                  .flatMap(entry ->
                      entry.getValue().stream()
                          .map(position -> arguments(mapper, entry.getKey(), position))));
    }

    @ParameterizedTest
    @MethodSource("positions")
    void a_position_comes_back_exactly_from_the_head_and_from_a_page(
        JsonMapper mapper, Type type, Object position) {
      binding = mapper;
      Feed<OrderShipped, Object> feed = serve(emptyAt(position), type);

      poll(cursor(poll(start())));

      assertThat(feed.afters).containsExactly(position, position);
      assertThat(feed.heads).isEqualTo(1);
    }

    /** Each with a position of the same type that can be sealed. */
    static Stream<Arguments> unusable_positions() {
      return Stream.of(
          arguments(Refusing.class, new Refusing("s3cret"), new Refusing("ok")),
          arguments(Long.class, "s3cret", 1L),
          arguments(String.class, "s3cret".repeat(1000), "1"),
          arguments(BigInteger.class, new BigInteger("7".repeat(1001)), BigInteger.ONE),
          arguments(
              new TypeReference<Map<String, Long>>() {}.getType(),
              Map.of("s3cret\uD800", 1L),
              Map.of("a", 1L)));
    }

    @ParameterizedTest
    @MethodSource("unusable_positions")
    void a_position_that_cannot_be_sealed_is_a_source_bug(
        Type type, Object unusable, Object usable) {
      translators =
          List.of(
              ClewExceptionTranslator.of(
                  RuntimeException.class, e -> ProtocolError.invalidParams("Your fault")));
      serve(emptyAt(unusable), type);

      assertSourceBug(refusal(null), "returned a head position that");
      assertThat(allLogs()).doesNotContain("s3cret", "777");

      logs.list.clear();
      serve(
          new Feed<OrderShipped, Object>(
              () -> usable, (after, ctx) -> ClewEventPage.of(orders(1), unusable)),
          type);
      assertSourceBug(refusal(start()), "returned a next position that");
      assertThat(allLogs()).doesNotContain("s3cret", "777");
    }
  }

  @Nested
  class The_read {

    private ClewEventReadContext contextOf(String more) {
      Feed<OrderShipped, Long> feed = serve(emptyAt(1L), Long.class);
      poll(start(), more);
      return feed.reads.getFirst();
    }

    @Test
    void read_context_carries_max_events_and_not_before() {
      ClewEventReadContext ctx = contextOf(",\"maxEvents\":7,\"maxAgeMs\":60000");

      assertThat(ctx.maxEvents()).isEqualTo(7);
      assertThat(ctx.notBefore()).contains(T0.minusSeconds(60));
      assertThat(ctx.identity()).isEqualTo(ALICE);
    }

    @Test
    void max_events_defaults_to_100_and_caps_at_1000() {
      assertThat(contextOf("").maxEvents()).isEqualTo(100);
      assertThat(contextOf(",\"maxEvents\":1001").maxEvents()).isEqualTo(1000);
    }

    @Test
    void without_a_max_age_or_with_one_before_1970_there_is_no_floor() {
      assertThat(contextOf("").notBefore()).isEmpty();
      assertThat(contextOf(",\"maxAgeMs\":1767225600001").notBefore()).isEmpty();
    }

    @Test
    void occurrences_older_than_the_floor_are_dropped_and_truncated() {
      Instant floor = T0.minusSeconds(60);
      servePage(
          ClewEventPage.of(
              List.of(order(1, floor.minusNanos(1)), order(2, floor), order(3, T0)), 9L));

      JsonNode result = poll(start(), ",\"maxAgeMs\":60000");

      assertThat(eventIds(result)).containsExactly("E-2", "E-3");
      assertFlags(result, true, false);
      assertFlags(poll(start(), ",\"maxAgeMs\":60001"), false, false);
    }

    static Stream<Arguments> flags() {
      return Stream.of(
          arguments(false, false),
          arguments(false, true),
          arguments(true, false),
          arguments(true, true));
    }

    @ParameterizedTest
    @MethodSource("flags")
    void has_more_and_truncated_come_from_the_page(boolean truncated, boolean hasMore) {
      servePage(new ClewEventPage<>(orders(1), 9L, hasMore, truncated));

      assertFlags(poll(start()), truncated, hasMore);
    }
  }

  @Nested
  class The_result {

    @Test
    void the_observation_carries_the_served_count_and_none_skipped() {
      servePage(ClewEventPage.of(orders(2), 9L));
      String cursor = start();
      registry.observationConfig().observationHandler(context -> true);
      ClewRequestObservationContext request =
          new ClewRequestObservationContext(
              null,
              new ClewRequestObservationContext.Subject("events/poll", null),
              "7",
              null,
              ALICE,
              ClewRequestObservationContext.TCP);

      observations
          .request(request)
          .observe(() -> {
            poll(cursor);
          });

      assertThat(request.getTarget()).isEqualTo(ORDER);
      assertThat(request.getEventsServed()).isEqualTo(2);
      assertThat(request.getEventsSkipped()).isZero();
    }

    @Test
    void a_page_is_written_as_the_extension_says() {
      servePage(
          new ClewEventPage<>(
              List.of(order(1, T0.plusMillis(500)), order(2, T0)), 9L, true, false));

      ObjectNode result = (ObjectNode) poll(start());

      assertThat(result.remove("cursor").isString()).isTrue();
      assertThat(wire.writeValueAsString(result))
          .isEqualTo(
              "{\"resultType\":\"complete\",\"events\":["
                  + "{\"eventId\":\"E-1\",\"name\":\"order_shipped\","
                  + "\"timestamp\":\"2026-01-01T00:00:00.500Z\",\"data\":{\"orderId\":\"O-1\"}},"
                  + "{\"eventId\":\"E-2\",\"name\":\"order_shipped\","
                  + "\"timestamp\":\"2026-01-01T00:00:00Z\",\"data\":{\"orderId\":\"O-2\"}}],"
                  + "\"truncated\":false,\"hasMore\":true,\"nextPollMs\":30000}");
    }

    private <E> void serveOne(Class<E> type, E payload) {
      ClewEventPage<E, Long> page =
          ClewEventPage.of(List.of(ClewEventOccurrence.of("E-s3cret", T0, payload)), 9L);
      serve(type, new Feed<E, Long>(() -> 7L, (after, ctx) -> page), Long.class, null);
    }

    @Test
    void a_hidden_component_is_not_sent() {
      serveOne(Customer.class, new Customer("Ada", "T-1"));

      assertThat(wire.writeValueAsString(poll(start())))
          .contains("\"data\":{\"name\":\"Ada\"}")
          .doesNotContain("T-1");
    }

    @Test
    void decimals_keep_their_value_and_scale() {
      BigDecimal exact = new BigDecimal("12345678901234567.890");
      serveOne(Invoice.class, new Invoice(exact, Map.of("exact", exact)));

      assertThat(wire.writeValueAsString(poll(start())))
          .contains(
              "\"data\":{\"amount\":12345678901234567.890,"
                  + "\"extras\":{\"exact\":12345678901234567.890}}");
    }

    @Test
    void a_number_that_is_not_finite_is_an_internal_error() {
      serveOne(Reading.class, new Reading(Double.POSITIVE_INFINITY));

      assertInternalError(refusal(start()));
      assertThat(allLogs()).contains(ORDER, Feed.class.getName()).doesNotContain("s3cret");
    }

    @Test
    void an_accessor_that_throws_is_an_internal_error_whose_warning_leaks_nothing() {
      serveOne(Refusing.class, new Refusing("s3cret"));

      assertInternalError(refusal(start()));
      assertThat(logs.list)
          .filteredOn(event -> event.getLevel() == Level.WARN)
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getFormattedMessage())
                .contains(ORDER, NoSecrets.class.getName())
                .doesNotContain("s3cret");
            assertThat(event.getThrowableProxy()).isNull();
          });
    }
  }

  @Nested
  class Source_bugs {

    @Test
    void a_null_head_is_a_source_bug() {
      serve(emptyAt(null), Long.class);

      assertSourceBug(refusal(null), "returned a null head");
    }

    @Test
    void a_null_page_is_a_source_bug() {
      servePage(null);

      assertSourceBug(refusal(start()), "returned a null page");
    }

    @Test
    void more_than_max_events_is_a_source_bug_even_if_some_are_too_old() {
      servePage(ClewEventPage.of(List.of(order(1, Instant.EPOCH), order(2, T0)), 9L));

      assertSourceBug(
          refusal(start(), ",\"maxEvents\":1,\"maxAgeMs\":1000"),
          "returned 2 events, more than maxEvents 1");
    }

    @Test
    void exactly_max_events_is_no_bug() {
      servePage(ClewEventPage.of(orders(100), 9L));

      assertThat(poll(start()).required("events")).hasSize(100);
    }

    static Stream<ClewEventOccurrence<OrderShipped>> incomplete_occurrences() {
      OrderShipped payload = new OrderShipped("s3cret");
      return Stream.of(
          ClewEventOccurrence.of(null, T0, payload),
          ClewEventOccurrence.of("", T0, payload),
          ClewEventOccurrence.of("E-s3cret", null, payload),
          // Too old to send, and still a bug.
          ClewEventOccurrence.of(null, Instant.EPOCH, payload));
    }

    @ParameterizedTest
    @MethodSource("incomplete_occurrences")
    void an_occurrence_without_an_id_or_a_time_is_a_source_bug(
        ClewEventOccurrence<OrderShipped> occurrence) {
      servePage(ClewEventPage.of(List.of(order(1, T0), occurrence), 9L));

      assertSourceBug(
          refusal(start(), ",\"maxAgeMs\":1000"),
          "returned an occurrence with no eventId or timestamp");
      assertThat(allLogs()).doesNotContain("s3cret");
    }
  }

  @Nested
  class Failures {

    /** What the client gets when {@code head}, or else {@code read}, throws. */
    private JsonRpcException failure(RuntimeException thrown, boolean atHead) {
      Supplier<Long> failing =
          () -> {
            throw thrown;
          };
      serve(
          new Feed<OrderShipped, Long>(
              atHead ? failing : () -> 7L,
              (after, ctx) -> ClewEventPage.of(List.of(), failing.get())),
          Long.class);
      return refusal(atHead ? null : start());
    }

    private void assertLoggedWhole(Class<?> type, String message) {
      assertThat(logs.list)
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getFormattedMessage()).contains(ORDER, Feed.class.getName());
            assertThat(event.getThrowableProxy().getClassName()).isEqualTo(type.getName());
            assertThat(event.getThrowableProxy().getMessage()).isEqualTo(message);
          });
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void a_source_exception_is_translated(boolean atHead) {
      translators =
          List.of(
              ClewExceptionTranslator.of(
                  NoSecrets.class, e -> ProtocolError.of(-32050, "Feed is down")));

      JsonRpcException failed = failure(new NoSecrets("s3cret"), atHead);

      assertThat(failed.code()).isEqualTo(-32050);
      assertThat(failed).hasMessage("Feed is down");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void a_source_exception_with_no_translator_is_logged_whole(boolean atHead) {
      assertInternalError(failure(new IllegalStateException("no database"), atHead));
      assertLoggedWhole(IllegalStateException.class, "no database");
    }

    @Test
    void a_page_with_no_next_position_fails_inside_the_source() {
      serve(
          new Feed<OrderShipped, Long>(() -> 7L, (after, ctx) -> ClewEventPage.of(orders(1), null)),
          Long.class);

      assertInternalError(refusal(start()));
      assertLoggedWhole(
          NullPointerException.class, "a page needs a next position, even with no events");
    }

    @Test
    void a_sources_protocol_error_is_sent() {
      assertThat(failure(new ClewProtocolException(ProtocolError.of(-32050, "Later")), false))
          .hasMessage("Later");
    }

    @Test
    void an_error_from_a_source_is_not_caught() {
      serve(
          new Feed<OrderShipped, Long>(
              () -> {
                throw new AssertionError("broken");
              },
              (after, ctx) -> null),
          Long.class);

      assertThatThrownBy(() -> poll(null)).isExactlyInstanceOf(AssertionError.class);
    }
  }

  @Nested
  class Access {

    @Test
    void access_applies_to_sourced_events() {
      Feed<OrderShipped, Long> feed = emptyAt(1L);
      ClewEventAccess<OrderShipped, ByCustomer> none = (subscription, ctx) -> false;
      serve(OrderShipped.class, feed, Long.class, none);

      assertThat(refusal(null).code()).isEqualTo(-32024);
      assertThat(feed.heads).isZero();
    }
  }
}
