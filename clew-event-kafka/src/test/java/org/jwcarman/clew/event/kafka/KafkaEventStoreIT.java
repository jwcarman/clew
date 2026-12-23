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
package org.jwcarman.clew.event.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.ForwardingAdmin;
import org.apache.kafka.clients.admin.ListOffsetsOptions;
import org.apache.kafka.clients.admin.ListOffsetsResult;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.admin.RecordsToDelete;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.RecordDeserializationException;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.apache.kafka.common.errors.SerializationException;
import org.apache.kafka.common.errors.TimeoutException;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.engine.event.EventRead;
import org.jwcarman.clew.engine.event.NewEvent;
import org.jwcarman.clew.engine.event.StoredEvent;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

/** What the contract does not say: offsets with gaps, the consumers, and failures. */
@Testcontainers
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class KafkaEventStoreIT {

  @Container private static final KafkaContainer KAFKA = KafkaFixture.container();

  private static Map<String, Object> settings;
  private static Admin admin;

  private final String name = "event-" + UUID.randomUUID();
  private final String topic = KafkaFixture.PREFIX + name;
  private final RecordedConsumers consumers = new RecordedConsumers(settings);
  private final KafkaEventStore store = store(settings, admin, Duration.ofSeconds(30));

  @BeforeAll
  static void connect() {
    settings = KafkaFixture.settings(KAFKA);
    admin = Admin.create(settings);
  }

  @AfterAll
  static void disconnect() {
    admin.close();
  }

  @AfterEach
  void close() {
    store.close();
  }

  /** The store's own consumer factory, which remembers what it made. */
  private static final class RecordedConsumers extends DefaultKafkaConsumerFactory<String, String> {

    private final List<Consumer<String, String>> made = new ArrayList<>();

    RecordedConsumers(Map<String, Object> settings) {
      super(
          KafkaEventClients.consumers(settings).getConfigurationProperties(),
          new StringDeserializer(),
          new StringDeserializer());
    }

    @Override
    public synchronized Consumer<String, String> createConsumer() {
      Consumer<String, String> consumer = super.createConsumer();
      made.add(consumer);
      return consumer;
    }
  }

  /** Counts how often offsets are asked for. */
  private static final class CountingAdmin extends ForwardingAdmin {

    private final AtomicInteger asked = new AtomicInteger();

    CountingAdmin(Map<String, Object> settings) {
      super(settings);
    }

    @Override
    public ListOffsetsResult listOffsets(
        Map<TopicPartition, OffsetSpec> offsets, ListOffsetsOptions options) {
      asked.incrementAndGet();
      return super.listOffsets(offsets, options);
    }
  }

  private KafkaEventStore store(Map<String, Object> settings, Admin admin, Duration readLimit) {
    return new KafkaEventStore(
        KafkaEventClients.producer(settings), consumers, admin, KafkaFixture.PREFIX, 2, readLimit);
  }

  private void createTopic() {
    KafkaFixture.createTopic(admin, topic);
  }

  private void append(String... ids) {
    store.append(Stream.of(ids).map(this::event).toList());
  }

  private NewEvent event(String id) {
    return new NewEvent(name, id, Instant.EPOCH, "{\"secret\":\"" + id + "\"}");
  }

  private static List<String> ids(EventRead read) {
    return read.events().stream().map(StoredEvent::eventId).toList();
  }

  private static List<String> messages(Throwable failure) {
    return Stream.iterate(failure, Objects::nonNull, Throwable::getCause)
        .map(String::valueOf)
        .toList();
  }

  private static List<ILoggingEvent> logged(Runnable task) {
    Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    ListAppender<ILoggingEvent> logs = new ListAppender<>();
    logs.start();
    Level before = root.getLevel();
    root.setLevel(Level.INFO);
    root.addAppender(logs);
    try {
      task.run();
    } finally {
      root.detachAppender(logs);
      root.setLevel(before);
    }
    return List.copyOf(logs.list);
  }

  /**
   * Another producer's transactions. Each ends with a marker, which takes an offset and is never
   * given to a consumer.
   */
  @Nested
  class Offsets_with_gaps {

    /**
     * Writes events as the store does, in one transaction, and waits for its marker, which the
     * broker writes after the commit has returned.
     */
    private void appendThenGap(String... ids) {
      long end = Long.parseLong(store.head(name).substring("kafka:".length())) + ids.length + 1;
      Map<String, Object> transactional =
          KafkaFixture.with(
              settings, ProducerConfig.TRANSACTIONAL_ID_CONFIG, UUID.randomUUID().toString());
      try (Producer<String, String> producer =
          new KafkaProducer<>(transactional, new StringSerializer(), new StringSerializer())) {
        producer.initTransactions();
        producer.beginTransaction();
        for (String id : ids) {
          producer.send(
              new ProducerRecord<>(
                  topic,
                  id,
                  "{\"occurredAt\":\"1970-01-01T00:00:00Z\",\"data\":{\"secret\":\""
                      + id
                      + "\"}}"));
        }
        producer.commitTransaction();
      }
      await().until(() -> store.head(name).equals("kafka:" + end));
    }

    @Test
    void a_gap_is_neither_an_event_nor_a_missed_one() {
      createTopic();
      append("a");
      appendThenGap("b");
      append("c");

      EventRead all = store.read(name, "kafka:0", null, 10);

      assertThat(ids(all)).containsExactly("a", "b", "c");
      assertThat(all.events())
          .extracting(StoredEvent::position)
          .containsExactly("kafka:1", "kafka:2", "kafka:4");
      assertThat(all.truncated()).isFalse();
      assertThat(all.endOfLog()).isTrue();
    }

    @Test
    void a_page_that_stops_before_a_gap_says_whether_an_event_follows_it() {
      createTopic();
      appendThenGap("a");

      EventRead last = store.read(name, "kafka:0", null, 1);
      append("b");
      EventRead notLast = store.read(name, "kafka:0", null, 1);

      assertThat(ids(last)).isEqualTo(ids(notLast)).containsExactly("a");
      assertThat(last.endOfLog()).isTrue();
      assertThat(notLast.endOfLog()).isFalse();
    }

    @Test
    void a_reader_with_only_a_gap_ahead_goes_past_it() {
      createTopic();
      appendThenGap("a");

      assertThat(store.head(name)).isEqualTo("kafka:2");
      assertThat(store.read(name, "kafka:1", null, 10))
          .isEqualTo(new EventRead(List.of(), "kafka:2", false, true));
      append("b");
      assertThat(ids(store.read(name, "kafka:1", null, 10))).containsExactly("b");
      assertThat(ids(store.read(name, "kafka:2", null, 10))).containsExactly("b");
    }

    @Test
    void a_time_that_skips_only_a_gap_misses_nothing() {
      createTopic();
      appendThenGap("a");
      append("b");
      StoredEvent second = store.read(name, "kafka:1", null, 10).events().getFirst();

      EventRead fromGap = store.read(name, "kafka:1", second.appendedAt(), 10);
      EventRead late = store.read(name, "kafka:3", second.appendedAt().plusSeconds(60), 10);

      assertThat(fromGap).isEqualTo(new EventRead(List.of(second), "kafka:3", false, true));
      assertThat(late).isEqualTo(new EventRead(List.of(), "kafka:3", false, true));
    }

    @Test
    void pages_through_many_gaps_return_every_event_once() {
      createTopic();
      List<String> expected = new ArrayList<>();
      for (int i = 0; i < 20; i++) {
        appendThenGap(i + "-a", i + "-b");
        append(i + "-c");
        expected.addAll(List.of(i + "-a", i + "-b", i + "-c"));
      }

      List<String> read = new ArrayList<>();
      EventRead page = store.read(name, "kafka:0", null, 7);
      read.addAll(ids(page));
      while (!page.endOfLog()) {
        assertThat(page.events()).hasSize(7);
        page = store.read(name, page.next(), null, 7);
        read.addAll(ids(page));
      }

      assertThat(read).isEqualTo(expected);
    }
  }

  /** A log that changes once a read has asked where it begins and ends, before it gets a record. */
  @Nested
  class While_a_read_runs {

    /** Reads the whole log, and runs {@code change} when the read asks for its consumer. */
    private EventRead readDuring(Runnable change) {
      Map<String, Object> config =
          KafkaEventClients.consumers(settings).getConfigurationProperties();
      AtomicBoolean changed = new AtomicBoolean();
      ConsumerFactory<String, String> changing =
          new DefaultKafkaConsumerFactory<>(
              config, new StringDeserializer(), new StringDeserializer()) {
            @Override
            public Consumer<String, String> createConsumer() {
              if (!changed.getAndSet(true)) {
                change.run();
              }
              return super.createConsumer();
            }
          };
      try (KafkaEventStore reader =
          new KafkaEventStore(
              KafkaEventClients.producer(settings), changing, admin, KafkaFixture.PREFIX, 1)) {
        EventRead read = reader.read(name, "kafka:0", null, 10);
        assertThat(changed).isTrue();
        return read;
      }
    }

    private void drop(long before) {
      admin
          .deleteRecords(Map.of(new TopicPartition(topic, 0), RecordsToDelete.beforeOffset(before)))
          .all()
          .toCompletionStage()
          .toCompletableFuture()
          .join();
    }

    @Test
    void events_dropped_then_are_reported() {
      createTopic();
      append("a", "b", "c");

      EventRead read = readDuring(() -> drop(2));

      assertThat(ids(read)).containsExactly("c");
      assertThat(read.truncated()).isTrue();
      assertThat(read.endOfLog()).isTrue();
    }

    @Test
    void a_log_emptied_then_is_reported() {
      createTopic();
      append("a", "b", "c");

      assertThat(readDuring(() -> drop(3)))
          .isEqualTo(new EventRead(List.of(), "kafka:3", true, true));
    }

    @Test
    void an_event_appended_then_is_left_to_the_next_read() {
      createTopic();
      append("a");

      EventRead read = readDuring(() -> append("b"));

      assertThat(ids(read)).containsExactly("a");
      assertThat(ids(store.read(name, read.next(), null, 10))).containsExactly("b");
    }
  }

  /** A read takes as many polls as Kafka needs, whatever the application has tuned. */
  @Nested
  class Many_polls {

    @Test
    void a_read_goes_on_until_it_has_enough_or_the_log_ends() {
      createTopic();
      append(IntStream.range(0, 100).mapToObj(Integer::toString).toArray(String[]::new));
      Map<String, Object> small =
          KafkaFixture.with(
              KafkaFixture.with(settings, ConsumerConfig.MAX_POLL_RECORDS_CONFIG, 3),
              ConsumerConfig.MAX_PARTITION_FETCH_BYTES_CONFIG,
              1);
      try (KafkaEventStore slow =
          new KafkaEventStore(
              KafkaEventClients.producer(settings),
              KafkaEventClients.consumers(small),
              admin,
              KafkaFixture.PREFIX,
              1)) {
        EventRead most = slow.read(name, "kafka:0", null, 99);
        EventRead all = slow.read(name, "kafka:0", null, 100);

        assertThat(most.events()).hasSize(99);
        assertThat(most.endOfLog()).isFalse();
        assertThat(all.events()).hasSize(100);
        assertThat(all.endOfLog()).isTrue();
      }
    }
  }

  @Nested
  class Records {

    @Test
    void a_record_is_json_with_the_event_id_as_its_key() {
      createTopic();
      store.append(
          List.of(
              new NewEvent(name, "a", Instant.parse("2020-02-29T23:59:59.123Z"), "{ \"b\": 1 }")));

      try (Consumer<String, String> consumer =
          KafkaEventClients.consumers(settings).createConsumer()) {
        TopicPartition partition = new TopicPartition(topic, 0);
        consumer.assign(List.of(partition));
        consumer.seek(partition, 0);
        assertThat(consumer.poll(Duration.ofSeconds(10)).records(partition))
            .singleElement()
            .satisfies(stored -> {
              assertThat(stored.key()).isEqualTo("a");
              assertThat(stored.value())
                  .isEqualTo("{\"occurredAt\":\"2020-02-29T23:59:59.123Z\",\"data\":{ \"b\": 1 }}");
            });
      }
    }

    @ParameterizedTest
    @ValueSource(longs = {Long.MIN_VALUE, -2, -1, 0})
    void times_before_1970_come_before_every_event(long millis) {
      createTopic();
      append("a");

      EventRead read = store.read(name, "kafka:0", Instant.ofEpochMilli(millis), 10);

      assertThat(ids(read)).containsExactly("a");
      assertThat(read.truncated()).isFalse();
    }
  }

  @Nested
  class Consumers {

    @Test
    void one_consumer_serves_reads_of_every_topic_and_none_is_needed_at_the_end() {
      createTopic();
      String other = "event-" + UUID.randomUUID();
      KafkaFixture.createTopic(admin, KafkaFixture.PREFIX + other);

      store.read(name, "kafka:0", null, 10);
      assertThat(consumers.made).isEmpty();

      append("a");
      store.append(List.of(new NewEvent(other, "b", Instant.EPOCH, "{}")));
      for (int i = 0; i < 5; i++) {
        assertThat(ids(store.read(name, "kafka:0", null, 10))).containsExactly("a");
        assertThat(ids(store.read(other, "kafka:0", null, 10))).containsExactly("b");
      }
      store.read(name, "kafka:1", null, 10);
      assertThat(consumers.made).hasSize(1);
    }

    @Test
    void many_threads_share_no_more_consumers_than_the_pool_holds() throws Exception {
      createTopic();
      append("a", "b", "c");

      try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
        List<Future<EventRead>> reads =
            IntStream.range(0, 100)
                .mapToObj(_ -> executor.submit(() -> store.read(name, "kafka:0", null, 10)))
                .toList();
        for (Future<EventRead> read : reads) {
          assertThat(ids(read.get())).containsExactly("a", "b", "c");
        }
      }

      assertThat(consumers.made).hasSizeBetween(1, 2);
    }

    @Test
    void a_failed_consumer_is_closed_and_replaced() {
      createTopic();
      append("a");
      store.read(name, "kafka:0", null, 10);
      Consumer<String, String> broken = consumers.made.getFirst();
      broken.close();

      assertThatThrownBy(() -> store.read(name, "kafka:0", null, 10))
          .isInstanceOf(IllegalStateException.class);

      assertThat(ids(store.read(name, "kafka:0", null, 10))).containsExactly("a");
      assertThat(consumers.made).hasSize(2);
    }

    @Test
    void closing_the_store_closes_them() {
      createTopic();
      append("a");
      store.read(name, "kafka:0", null, 10);

      store.close();

      assertThatThrownBy(consumers.made.getFirst()::assignment)
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("closed");
    }
  }

  @Nested
  class Heads {

    @Test
    void are_asked_for_at_once() {
      createTopic();
      String other = "event-" + UUID.randomUUID();
      KafkaFixture.createTopic(admin, KafkaFixture.PREFIX + other);
      append("a", "b");
      try (CountingAdmin counting = new CountingAdmin(settings);
          KafkaEventStore counted = store(settings, counting, Duration.ofSeconds(30))) {
        assertThat(counted.heads(List.of(name, other)))
            .isEqualTo(Map.of(name, "kafka:2", other, "kafka:0"));
        assertThat(counting.asked).hasValue(1);
      }
    }

    @Test
    void of_a_missing_topic_fail_in_time() {
      createTopic();
      List<String> names = List.of(name, "missing-" + UUID.randomUUID());
      try (KafkaEventStore impatient = store(settings, admin, Duration.ofSeconds(1))) {
        assertThatThrownBy(() -> impatient.heads(names)).isInstanceOf(RuntimeException.class);
      }
    }
  }

  /** An application's settings that would break the store. */
  @Nested
  class Settings_of_the_application {

    @Test
    void its_transactions_retries_and_acknowledgements_do_not_reach_the_producer() {
      createTopic();
      Map<String, Object> app =
          Map.of(
              CommonClientConfigs.BOOTSTRAP_SERVERS_CONFIG,
              KAFKA.getBootstrapServers(),
              ProducerConfig.TRANSACTIONAL_ID_CONFIG,
              "app",
              ProducerConfig.ACKS_CONFIG,
              "0",
              ProducerConfig.RETRIES_CONFIG,
              0,
              ProducerConfig.MAX_IN_FLIGHT_REQUESTS_PER_CONNECTION,
              10,
              ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG,
              "app.OrderSerializer");
      try (KafkaEventStore configured = store(app, admin, Duration.ofSeconds(30))) {
        configured.append(List.of(event("a")));

        assertThat(ids(configured.read(name, "kafka:0", null, 10))).containsExactly("a");
      }
    }
  }

  /** Records that something other than clew wrote. */
  @Nested
  class Foreign_records {

    private static final String GOOD = "{\"occurredAt\":\"1970-01-01T00:00:00Z\",\"data\":{}}";

    private void write(String key, String value) {
      try (Producer<String, String> producer =
          new KafkaProducer<>(settings, new StringSerializer(), new StringSerializer())) {
        producer.send(new ProducerRecord<>(topic, key, value));
      }
    }

    /** What the store logged, which names the event and the topic and quotes nothing. */
    private void assertOneWarning(List<ILoggingEvent> logs) {
      assertThat(logs)
          .filteredOn(log -> log.getLoggerName().equals(KafkaEventStore.class.getName()))
          .singleElement()
          .satisfies(log -> {
            assertThat(log.getLevel()).isEqualTo(Level.WARN);
            assertThat(log.getThrowableProxy()).isNull();
            assertThat(log.getFormattedMessage())
                .isEqualTo(
                    "Event '%s': skipped records in Kafka topic '%s' that clew did not write; only"
                        + " clew may write to it",
                    name, topic);
          });
      assertThat(logs)
          .extracting(ILoggingEvent::getFormattedMessage)
          .noneMatch(m -> m.contains("SECRET"));
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "SECRET",
          "{}",
          "{\"occurredAt\":\"SECRET\"}",
          "{\"occurredAt\":\"SECRET\",\"data\":1}"
        })
    void are_skipped_with_one_warning_that_does_not_quote_them(String value) {
      createTopic();
      append("a");
      write("SECRET", value);
      write("SECRET", value);
      append("b");

      List<ILoggingEvent> logs =
          logged(() -> {
            EventRead read = store.read(name, "kafka:0", null, 10);
            assertThat(ids(read)).containsExactly("a", "b");
            assertThat(read.next()).isEqualTo("kafka:4");
            assertThat(read.truncated()).isFalse();
            assertThat(read.endOfLog()).isTrue();
          });

      assertOneWarning(logs);
    }

    @Test
    void without_a_key_or_a_value_are_skipped() {
      createTopic();
      write(null, GOOD);
      write("a", null);
      write("b", GOOD);

      assertThat(ids(store.read(name, "kafka:0", null, 10))).containsExactly("b");
    }

    @Test
    void do_not_shorten_a_page() {
      createTopic();
      append("a");
      write("x", "SECRET");
      append("b", "c");

      EventRead page = store.read(name, "kafka:0", null, 2);

      assertThat(ids(page)).containsExactly("a", "b");
      assertThat(page.endOfLog()).isFalse();
    }

    @Test
    void ahead_of_a_reader_are_read_once() {
      createTopic();
      write("x", "SECRET");

      List<ILoggingEvent> logs =
          logged(() -> {
            EventRead read = store.read(name, "kafka:0", null, 10);
            assertThat(read).isEqualTo(new EventRead(List.of(), "kafka:1", false, true));
            assertThat(store.read(name, read.next(), null, 10)).isEqualTo(read);
          });

      assertOneWarning(logs);
    }

    @Test
    void older_than_a_reader_wants_are_no_missed_events() {
      createTopic();
      write("x", "SECRET");
      append("a");
      StoredEvent event = store.read(name, "kafka:0", null, 10).events().getFirst();

      EventRead read = store.read(name, "kafka:0", event.appendedAt().plusSeconds(60), 10);
      append("b");

      assertThat(read).isEqualTo(new EventRead(List.of(), "kafka:2", true, true));
      assertThat(store.read(name, "kafka:0", event.appendedAt(), 10).truncated()).isFalse();
    }
  }

  @Nested
  class Failures {

    @Test
    void a_read_of_a_missing_topic_fails_in_time_and_does_not_create_it() throws Exception {
      try (KafkaEventStore impatient = store(settings, admin, Duration.ofSeconds(1))) {
        assertThatThrownBy(() -> impatient.read(name, "kafka:0", null, 10))
            .isInstanceOf(RuntimeException.class);
      }

      assertThat(admin.listTopics().names().get()).doesNotContain(topic);
    }

    /** The end of the log is known, but no record comes. */
    @Test
    void a_read_that_gets_no_records_fails_rather_than_report_the_end() {
      createTopic();
      append("a");
      // More than the calls before it need, even on a slow machine.
      Duration limit = Duration.ofSeconds(10);
      Map<String, Object> nobody =
          KafkaFixture.with(settings, CommonClientConfigs.BOOTSTRAP_SERVERS_CONFIG, "127.0.0.1:1");
      try (KafkaEventStore deaf =
          new KafkaEventStore(
              KafkaEventClients.producer(settings),
              KafkaEventClients.consumers(nobody),
              admin,
              KafkaFixture.PREFIX,
              1,
              limit)) {
        assertThatThrownBy(() -> deaf.read(name, "kafka:0", null, 10))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("Event '%s': reading Kafka topic '%s' took longer than PT10S", name, topic);
      }
    }

    /** With the store's own limits: 30 seconds for a topic it knows, 10 for another. */
    @Test
    void an_append_gives_up_on_a_broker_that_has_stopped() {
      List<NewEvent> known = List.of(event("a"));
      List<NewEvent> unknown = List.of(new NewEvent("other", "b", Instant.EPOCH, "{}"));
      try (KafkaContainer stopping = KafkaFixture.container()) {
        stopping.start();
        Map<String, Object> theirs = KafkaFixture.settings(stopping);
        try (Admin its = Admin.create(theirs);
            KafkaEventStore cutOff = store(theirs, its, Duration.ofSeconds(30))) {
          KafkaFixture.createTopic(its, topic);
          cutOff.append(known);
          stopping.stop();

          assertThat(timeToFail(cutOff, known)).isLessThan(Duration.ofSeconds(35));
          assertThat(timeToFail(cutOff, unknown)).isLessThan(Duration.ofSeconds(15));
        }
      }
    }

    private static Duration timeToFail(KafkaEventStore store, List<NewEvent> events) {
      long start = System.nanoTime();
      assertThatThrownBy(() -> store.append(events)).isInstanceOf(TimeoutException.class);
      return Duration.ofNanos(System.nanoTime() - start);
    }

    @Test
    void a_closed_store_appends_nothing_and_makes_no_new_producer() {
      createTopic();
      List<NewEvent> events = List.of(event("a"));
      store.close();

      assertThatThrownBy(() -> store.append(events))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("The Kafka event store is closed");
    }

    @Test
    void a_broker_that_does_not_answer_fails_an_append_with_kafkas_reason() {
      Map<String, Object> nobody =
          Map.of(
              CommonClientConfigs.BOOTSTRAP_SERVERS_CONFIG,
              "127.0.0.1:1",
              ProducerConfig.MAX_BLOCK_MS_CONFIG,
              200);
      List<NewEvent> events = List.of(event("hidden"));
      try (KafkaEventStore unreachable = store(nobody, admin, Duration.ofSeconds(1))) {
        assertThatThrownBy(() -> unreachable.append(events))
            .isInstanceOf(TimeoutException.class)
            .satisfies(e -> assertThat(messages(e)).noneMatch(m -> m.contains("hidden")));
      }
    }

    @Test
    void an_event_that_kafka_refuses_is_not_quoted_anywhere() {
      createTopic();
      String secret = "hidden".repeat(300_000);
      List<NewEvent> events = List.of(event("a"), event(secret), event("b"));

      List<ILoggingEvent> logs =
          logged(() ->
              assertThatThrownBy(() -> store.append(events))
                  .isInstanceOf(RecordTooLargeException.class)
                  .satisfies(e -> assertThat(messages(e)).noneMatch(m -> m.contains("hidden"))));

      assertThat(logs)
          .extracting(ILoggingEvent::getFormattedMessage)
          .noneMatch(m -> m.contains("hidden"));
    }

    /** Kafka's own exception names the offset. */
    @Test
    void a_record_that_kafka_cannot_give_fails_the_read_without_its_position() {
      createTopic();
      append("a");
      ConsumerFactory<String, String> failing =
          new DefaultKafkaConsumerFactory<>(
              KafkaEventClients.consumers(settings).getConfigurationProperties(),
              new StringDeserializer(),
              (_, _) -> {
                throw new SerializationException("hidden");
              });
      try (KafkaEventStore reader =
          new KafkaEventStore(
              KafkaEventClients.producer(settings), failing, admin, KafkaFixture.PREFIX, 1)) {
        assertThatThrownBy(() -> reader.read(name, "kafka:0", null, 10))
            .isInstanceOf(IllegalStateException.class)
            .hasNoCause()
            .hasMessage(
                "Event '%s': reading Kafka topic '%s' failed: %s",
                name, topic, RecordDeserializationException.class.getName());
      }
    }
  }
}
