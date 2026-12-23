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
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.jwcarman.clew.api.event.ClewEventContext;
import org.jwcarman.clew.api.event.ClewEventOccurrence;
import org.jwcarman.clew.api.event.ClewEventPage;
import org.jwcarman.clew.api.event.ClewEventReadContext;
import org.jwcarman.clew.api.event.ClewEventSource;
import org.jwcarman.clew.engine.access.HandlerAccess;
import org.jwcarman.clew.engine.observe.ClewObservations;
import org.jwcarman.clew.engine.tool.ToolSchemaGenerator;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ValueSerializer;
import tools.jackson.databind.annotation.JsonSerialize;
import tools.jackson.databind.json.JsonMapper;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EventAppenderTest {

  record IncidentOpened(@JsonProperty("incident") String incidentId, String owningTeam) {}

  record OrderShipped(String orderId) {}

  record Unlisted(String text) {}

  record Reading(double value, Float precise, List<Double> history) {}

  record Invoice(
      BigDecimal amount,
      BigDecimal exact,
      BigDecimal huge,
      Instant issuedAt,
      LocalDate due,
      Optional<String> note,
      Optional<String> reference) {}

  /** A record whose accessor fails, with the value in its message. */
  record Unwritable(String secret) {
    @Override
    public String secret() {
      throw new IllegalStateException("cannot show " + secret);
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

  /** Records each batch it is given. */
  private static final class RecordingStore implements EventStore {

    private final List<List<NewEvent>> batches = new ArrayList<>();

    @Override
    public void append(List<NewEvent> events) {
      batches.add(events);
    }

    @Override
    public String head(String name) {
      throw new UnsupportedOperationException("head");
    }

    @Override
    public EventRead read(String name, String after, Instant notBefore, int limit) {
      throw new UnsupportedOperationException("read");
    }

    @Override
    public void trim(String name, Instant appendedBefore) {
      throw new UnsupportedOperationException("trim");
    }
  }

  private static final Instant T0 = Instant.parse("2026-01-01T00:00:00.123456789Z");
  private static final Instant T0_MILLIS = Instant.parse("2026-01-01T00:00:00.123Z");
  private static final IncidentOpened INCIDENT = new IncidentOpened("INC-42", "payments");

  private final JsonMapper binding =
      JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build();
  private final RecordingStore store = new RecordingStore();
  private final EventAppender appender =
      new EventAppender(
          EventCatalog.of(
              List.of(
                  event(IncidentOpened.class, "incident_opened", null),
                  event(Unwritable.class, "unwritable", null),
                  event(Reading.class, "reading_taken", null),
                  event(Invoice.class, "invoice_sent", null),
                  event(OrderShipped.class, "order_shipped", new OrderSource())),
              new ToolSchemaGenerator(binding),
              HandlerAccess.OPEN),
          store,
          binding,
          Clock.fixed(T0, ZoneOffset.UTC),
          ClewObservations.NOOP);

  private static EventDeclaration event(
      Class<?> payload, String name, ClewEventSource<?, ?, ?> source) {
    return new EventDeclaration(
        payload,
        name,
        null,
        "It happened",
        Void.class,
        source == null ? Duration.ofHours(1) : null,
        Duration.ofSeconds(30),
        null,
        null,
        EventBeans.of(source, Void.class),
        source == null ? null : Long.class);
  }

  private NewEvent stored(Object published) {
    return appender.toNewEvent(published).orElseThrow();
  }

  private static void assertGeneratedId(NewEvent event) {
    UUID id = UUID.fromString(event.eventId());
    assertThat(id.version()).isEqualTo(7);
    assertThat(id.getMostSignificantBits() >>> 16).isEqualTo(T0.toEpochMilli());
  }

  @Nested
  class Identity_and_time {

    @Test
    void a_payload_gets_a_uuid_v7_and_the_clock_time() {
      NewEvent event = stored(INCIDENT);

      assertThat(event.name()).isEqualTo("incident_opened");
      assertGeneratedId(event);
      assertThat(event.occurredAt()).isEqualTo(T0_MILLIS);
      assertThat(stored(INCIDENT).eventId()).isGreaterThan(event.eventId());
    }

    @Test
    void an_occurrence_keeps_its_id_and_time() {
      Instant openedAt = Instant.parse("2020-02-29T23:59:59.5Z");

      NewEvent event = stored(ClewEventOccurrence.of("PD-7781", openedAt, INCIDENT));

      assertThat(event)
          .isEqualTo(new NewEvent("incident_opened", "PD-7781", openedAt, stored(INCIDENT).json()));
    }

    @Test
    void an_occurrences_time_is_kept_to_the_millisecond() {
      assertThat(stored(new ClewEventOccurrence<>("PD-7781", T0, INCIDENT)).occurredAt())
          .isEqualTo(T0_MILLIS);
    }

    @Test
    void an_occurrence_with_no_id_gets_one_and_keeps_its_time() {
      Instant openedAt = Instant.parse("2020-02-29T23:59:59.5Z");

      NewEvent event = stored(new ClewEventOccurrence<>(null, openedAt, INCIDENT));

      assertGeneratedId(event);
      assertThat(event.occurredAt()).isEqualTo(openedAt);
    }

    @Test
    void an_occurrence_with_no_time_gets_the_clocks_and_keeps_its_id() {
      NewEvent event = stored(new ClewEventOccurrence<>("PD-7781", null, INCIDENT));

      assertThat(event.eventId()).isEqualTo("PD-7781");
      assertThat(event.occurredAt()).isEqualTo(T0_MILLIS);
    }

    @Test
    void an_occurrence_with_neither_gets_both() {
      NewEvent event = stored(ClewEventOccurrence.of(INCIDENT));

      assertGeneratedId(event);
      assertThat(event.occurredAt()).isEqualTo(T0_MILLIS);
    }
  }

  @Nested
  class Writing_the_payload {

    @Test
    void the_payload_is_written_with_the_binding_mapper() {
      assertThat(stored(INCIDENT).json())
          .isEqualTo("{\"incident\":\"INC-42\",\"owning_team\":\"payments\"}");
    }

    @Test
    void a_payload_the_mapper_cannot_write_is_named_without_its_value() {
      Unwritable payload = new Unwritable("s3cret");

      assertThatThrownBy(() -> appender.toNewEvent(payload))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage(
              "Event 'unwritable': the application's JsonMapper cannot write a payload of type "
                  + Unwritable.class.getName()
                  + " as a JSON object")
          .hasRootCauseInstanceOf(IllegalStateException.class)
          .hasRootCauseMessage("cannot show s3cret");
    }

    static Stream<Arguments> non_finite() {
      return Stream.of(
          arguments(new Reading(Double.NaN, 1f, List.of()), "NaN", "/value"),
          arguments(new Reading(Double.NEGATIVE_INFINITY, 1f, List.of()), "-Infinity", "/value"),
          arguments(new Reading(1, Float.POSITIVE_INFINITY, List.of()), "Infinity", "/precise"),
          arguments(new Reading(1, 1f, List.of(2.0, Double.NaN)), "NaN", "/history/1"));
    }

    @ParameterizedTest
    @MethodSource("non_finite")
    void a_non_finite_number_is_refused(Reading payload, String number, String at) {
      assertThatThrownBy(() -> appender.toNewEvent(payload))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage(
              "Event 'reading_taken': the application's JsonMapper cannot write a payload of type "
                  + Reading.class.getName()
                  + " as a JSON object")
          .hasRootCauseMessage(
              "a non-finite number (%s) at '%s' of its payload, which JSON cannot carry"
                  .formatted(number, at));
    }

    @Test
    void decimals_dates_and_optionals_read_back_as_they_were() {
      Invoice invoice =
          new Invoice(
              new BigDecimal("1.10"),
              new BigDecimal("12345678901234567.89"),
              new BigDecimal("1.5E+400"),
              T0,
              LocalDate.of(2026, 1, 31),
              Optional.of("thanks"),
              Optional.empty());

      String json = stored(invoice).json();

      assertThat(json)
          .isEqualTo(
              "{\"amount\":1.10,\"exact\":12345678901234567.89,\"huge\":1.5E+400,"
                  + "\"issued_at\":\"2026-01-01T00:00:00.123456789Z\",\"due\":\"2026-01-31\","
                  + "\"note\":\"thanks\",\"reference\":null}")
          .isEqualTo(binding.writeValueAsString(invoice));
      assertThat(binding.readValue(json, Invoice.class)).isEqualTo(invoice);
    }
  }

  /** A poll reads a stored payload and writes it again; one that fails either never arrives. */
  @Nested
  class Reading_the_payload_back {

    record Ignored(String name, @JsonIgnore int hidden) {}

    record Derived(int severity) {
      public boolean isUrgent() {
        return severity > 5;
      }
    }

    /** Leaves out {@code hidden} when it is 7, as in the record the other constructor makes. */
    @JsonInclude(JsonInclude.Include.NON_DEFAULT)
    record DefaultsOfItsOwn(String name, int hidden) {
      DefaultsOfItsOwn() {
        this("x", 7);
      }
    }

    record CustomInclusion(
        String name,
        @JsonInclude(value = JsonInclude.Include.CUSTOM, valueFilter = Seven.class) int hidden) {}

    /** Equals what is to be left out. */
    static final class Seven {
      @Override
      public boolean equals(Object other) {
        return Integer.valueOf(7).equals(other);
      }

      @Override
      public int hashCode() {
        return 7;
      }
    }

    record AsText(@JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal amount) {}

    /** Reads back with no card, so the getter throws when a poll writes the data. */
    record Paid(String name, @JsonIgnore String card) {
      public String getLast4() {
        return card.substring(card.length() - 4);
      }
    }

    static Stream<Arguments> undeliverable() {
      JsonMapper plain = JsonMapper.builder().build();
      JsonMapper strict =
          JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();
      JsonMapper uncoerced =
          JsonMapper.builder().disable(MapperFeature.ALLOW_COERCION_OF_SCALARS).build();
      return Stream.of(
          arguments(plain, new Ignored("n", 7)),
          arguments(strict, new Derived(7)),
          arguments(plain, new DefaultsOfItsOwn("n", 7)),
          arguments(plain, new CustomInclusion("n", 7)),
          arguments(uncoerced, new AsText(new BigDecimal("7.10"))),
          arguments(plain, new Paid("n", "4111111111111111")));
    }

    @ParameterizedTest
    @MethodSource("undeliverable")
    void a_payload_no_poll_could_deliver_is_refused_and_not_stored(
        JsonMapper mapper, Record payload) {
      EventAppender strict =
          new EventAppender(
              EventCatalog.of(
                  List.of(event(payload.getClass(), "unreadable", null)),
                  new ToolSchemaGenerator(mapper),
                  HandlerAccess.OPEN),
              store,
              mapper,
              Clock.systemUTC(),
              ClewObservations.NOOP);

      assertThatThrownBy(() -> strict.toNewEvent(payload))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage(
              ("Event 'unreadable': the application's JsonMapper cannot read back a payload of type"
                      + " %s and write it again, as a poll does; make the record readable, and"
                      + " writable once read")
                  .formatted(payload.getClass().getName()));
      assertThat(store.batches).isEmpty();
    }
  }

  /** What a payload's own serializer may write, though an event's data is an object. */
  @Nested
  class Anything_but_an_object {

    @JsonSerialize(using = AsNothing.class)
    record WrittenAsNull(String name) {}

    static final class AsNothing extends ValueSerializer<WrittenAsNull> {
      @Override
      public void serialize(WrittenAsNull value, JsonGenerator json, SerializationContext context) {
        json.writeNull();
      }
    }

    @JsonSerialize(using = AsName.class)
    record WrittenAsText(String name) {}

    static final class AsName extends ValueSerializer<WrittenAsText> {
      @Override
      public void serialize(WrittenAsText value, JsonGenerator json, SerializationContext context) {
        json.writeString(value.name());
      }
    }

    static Stream<Record> payloads() {
      return Stream.of(new WrittenAsNull("n"), new WrittenAsText("n"));
    }

    @ParameterizedTest
    @MethodSource("payloads")
    void is_refused_and_not_stored(Record payload) {
      EventAppender scalarAppender =
          new EventAppender(
              EventCatalog.of(
                  List.of(event(payload.getClass(), "scalar", null)),
                  new ToolSchemaGenerator(binding),
                  HandlerAccess.OPEN),
              store,
              binding,
              Clock.systemUTC(),
              ClewObservations.NOOP);

      assertThatThrownBy(() -> scalarAppender.toNewEvent(payload))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage(
              "Event 'scalar': the application's JsonMapper cannot write a payload of type %s as a"
                  + " JSON object",
              payload.getClass().getName());
      assertThat(store.batches).isEmpty();
    }
  }

  @Nested
  class Which_types {

    @Test
    void a_payload_type_of_two_events_is_refused() {
      EventCatalog catalog =
          EventCatalog.of(
              List.of(
                  event(IncidentOpened.class, "incident_opened", null),
                  event(IncidentOpened.class, "incident_raised", null)),
              new ToolSchemaGenerator(binding),
              HandlerAccess.OPEN);
      Clock clock = Clock.systemUTC();

      assertThatThrownBy(
              () -> new EventAppender(catalog, store, binding, clock, ClewObservations.NOOP))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage(
              "Payload type %s is declared for both event 'incident_opened' and event"
                      .formatted(IncidentOpened.class.getName())
                  + " 'incident_raised'; clew finds a published payload's event by its type, so"
                  + " give each event a record of its own");
    }

    @Test
    void a_sourced_or_unknown_type_is_not_appended() {
      OrderShipped sourced = new OrderShipped("O-1");
      Unlisted unknown = new Unlisted("hello");

      assertThat(appender.toNewEvent(sourced)).isEmpty();
      assertThat(appender.toNewEvent(ClewEventOccurrence.of(sourced))).isEmpty();
      assertThat(appender.toNewEvent(unknown)).isEmpty();
      assertThat(appender.toNewEvent(ClewEventOccurrence.of(unknown))).isEmpty();
      assertThat(store.batches).isEmpty();
    }

    @Test
    void hosted_and_sourced_events_are_both_served() {
      assertThat(appender.serves(IncidentOpened.class)).isTrue();
      assertThat(appender.serves(OrderShipped.class)).isTrue();
      assertThat(appender.serves(Unlisted.class)).isFalse();
    }
  }

  @Nested
  class Appending {

    private NewEvent named(String name, String id) {
      return new NewEvent(name, id, T0_MILLIS, "{}");
    }

    @Test
    void append_sorts_by_event_name_and_keeps_order_within_a_name() {
      NewEvent b1 = named("b", "9");
      NewEvent a1 = named("a", "8");
      NewEvent b2 = named("b", "1");
      NewEvent a2 = named("a", "2");

      appender.append(List.of(b1, a1, b2, a2));

      assertThat(store.batches).containsExactly(List.of(a1, a2, b1, b2));
    }

    @Test
    void appending_nothing_does_not_call_the_store() {
      appender.append(List.of());

      assertThat(store.batches).isEmpty();
    }
  }
}
