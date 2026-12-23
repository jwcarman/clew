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

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.ListOffsetsOptions;
import org.apache.kafka.clients.admin.ListOffsetsResult;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.consumer.CloseOptions;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.OffsetOutOfRangeException;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.TopicPartition;
import org.jwcarman.clew.api.ClewBeta;
import org.jwcarman.clew.engine.event.EventRead;
import org.jwcarman.clew.engine.event.EventStore;
import org.jwcarman.clew.engine.event.NewEvent;
import org.jwcarman.clew.engine.event.StoredEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.core.NestedRuntimeException;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

/**
 * An {@link EventStore} in Kafka. The events of one name are the records of one topic, {@code
 * <prefix><name>}, which has one partition and {@code message.timestamp.type=LogAppendTime}. The
 * application creates the topics, and {@link KafkaTopicCheck} checks them. A record's key is the
 * event's ID, and its value is {@code {"occurredAt":"<time>","data":<payload>}}.
 *
 * <p>A position is {@code kafka:} and the offset after an event's record, and the append time is
 * the record's timestamp, which the broker sets. Kafka drops old events by the topic's own
 * retention, so {@link #trim} does nothing.
 *
 * <p>Only clew may write to the topics. A read skips a record that is not in that format, and logs
 * one warning, because it is no event, and failing would stop every reader there.
 *
 * <p>An event is stored at once and never joins the caller's transaction.
 *
 * <p>Kafka's consumer logs at INFO which topic and offset it is sent to, so each read that finds
 * events logs two lines. To silence them, set {@code
 * logging.level.org.apache.kafka.clients.consumer} to {@code warn}.
 *
 * <p><strong>What can go wrong.</strong>
 *
 * <ul>
 *   <li>clew's bridge appends after the transaction has committed. The events are lost if the
 *       process ends before that, and lost, and logged, if Kafka fails just then.
 *   <li>Every in-sync replica has an event before its append returns. If the topic's {@code
 *       min.insync.replicas} is 1, that may be one broker, and the event is lost with it.
 *   <li>A topic that is deleted and created again starts its positions again. A client whose
 *       position is past the new head is told that it missed events; any other client is not.
 *   <li>With {@code unclean.leader.election.enable}, a new leader may lack the newest events, and
 *       later ones take their positions. A client that has read past those is not told.
 *   <li>If a topic is deleted while the application runs, a broker with {@code
 *       auto.create.topics.enable} creates it again, with the broker's defaults, for the next
 *       append. Turn that setting off, or restart the application, which checks the topics.
 *   <li>Append times come from the clock of the partition's leader. They may step back when another
 *       broker with a slower clock takes over, and a read by time is then only as exact as that.
 * </ul>
 */
@ClewBeta
public final class KafkaEventStore implements EventStore, AutoCloseable {

  private static final Logger LOG = LoggerFactory.getLogger(KafkaEventStore.class);

  /** What a position starts with, so that no other store's is taken for one of this store's. */
  private static final String PREFIX = "kafka:";

  /** How long a read may take, a wait for a consumer included. */
  private static final Duration READ_LIMIT = Duration.ofSeconds(30);

  /** Past every log's end: what a position that this store did not make is read as. */
  private static final long LOST = Long.MAX_VALUE;

  private static final int PARTITION = 0;

  /** What {@link #value} writes. The payload is kept as it is, character for character. */
  private static final Pattern VALUE =
      Pattern.compile("\\{\"occurredAt\":\"([^\"]+)\",\"data\":(.+)}", Pattern.DOTALL);

  private final KafkaTemplate<String, String> producer;
  private final ConsumerFactory<String, String> consumers;
  private final Admin admin;
  private final String topicPrefix;
  private final Duration readLimit;

  /** One permit for each consumer that may be in use. */
  private final Semaphore permits;

  /** The last one used goes out first, so its connection stays warm. */
  private final Deque<Consumer<String, String>> idle = new ConcurrentLinkedDeque<>();

  private volatile boolean closed;

  /**
   * Creates a store over clients of its own.
   *
   * @param producer sends the events, as {@link KafkaEventClients#producer} makes it; the store
   *     closes it
   * @param consumers makes the consumers, as {@link KafkaEventClients#consumers} does; the store
   *     closes them
   * @param admin finds where logs begin and end; the caller closes it, after the store
   * @param topicPrefix what the name of every topic starts with
   * @param consumerPool how many consumers may read at once; each is made when first needed
   */
  public KafkaEventStore(
      KafkaTemplate<String, String> producer,
      ConsumerFactory<String, String> consumers,
      Admin admin,
      String topicPrefix,
      int consumerPool) {
    this(producer, consumers, admin, topicPrefix, consumerPool, READ_LIMIT);
  }

  KafkaEventStore(
      KafkaTemplate<String, String> producer,
      ConsumerFactory<String, String> consumers,
      Admin admin,
      String topicPrefix,
      int consumerPool,
      Duration readLimit) {
    this.producer = Objects.requireNonNull(producer, "producer");
    this.consumers = Objects.requireNonNull(consumers, "consumers");
    this.admin = Objects.requireNonNull(admin, "admin");
    this.topicPrefix = Objects.requireNonNull(topicPrefix, "topicPrefix");
    this.permits = new Semaphore(consumerPool, true);
    this.readLimit = readLimit;
  }

  /**
   * {@inheritDoc}
   *
   * <p>This waits until every in-sync replica has every event, or Kafka gives up. With a broker
   * that does not answer, that takes as long as the producer's {@code max.block.ms} and {@code
   * delivery.timeout.ms} allow. A publisher in a transaction keeps its database connection
   * meanwhile.
   */
  @Override
  public void append(List<NewEvent> events) {
    if (closed) {
      throw new IllegalStateException("The Kafka event store is closed");
    }
    try {
      List<CompletableFuture<SendResult<String, String>>> sent =
          events.stream()
              .map(event ->
                  producer.send(
                      topicPrefix + event.name(), PARTITION, event.eventId(), value(event)))
              .toList();
      producer.flush();
      sent.forEach(CompletableFuture::join);
    } catch (CompletionException | NestedRuntimeException e) {
      // Kafka's own exception says what is wrong; those around it only that a send failed.
      throw NestedExceptionUtils.getMostSpecificCause(e) instanceof KafkaException cause
          ? cause
          : e;
    }
  }

  private static String value(NewEvent event) {
    return "{\"occurredAt\":\"" + event.occurredAt() + "\",\"data\":" + event.json() + "}";
  }

  @Override
  public String head(String name) {
    return format(new Log(name).offset(OffsetSpec.latest()));
  }

  /**
   * {@inheritDoc}
   *
   * <p>This is one call, which fails if it takes longer than 30 seconds, as it does if one of the
   * topics is missing.
   */
  @Override
  public Map<String, String> heads(Collection<String> names) {
    Map<TopicPartition, OffsetSpec> latest =
        names.stream().collect(Collectors.toMap(this::partition, _ -> OffsetSpec.latest()));
    ListOffsetsResult found = offsets(latest, readLimit);
    return names.stream()
        .collect(
            Collectors.toMap(Function.identity(), name -> format(offset(found, partition(name)))));
  }

  private TopicPartition partition(String name) {
    return new TopicPartition(topicPrefix + name, PARTITION);
  }

  private ListOffsetsResult offsets(Map<TopicPartition, OffsetSpec> specs, Duration limit) {
    return admin.listOffsets(specs, new ListOffsetsOptions().timeoutMs((int) limit.toMillis()));
  }

  private static long offset(ListOffsetsResult found, TopicPartition partition) {
    return found
        .partitionResult(partition)
        .toCompletionStage()
        .toCompletableFuture()
        .join()
        .offset();
  }

  /**
   * {@inheritDoc}
   *
   * <p>This fails if it takes longer than 30 seconds.
   */
  @Override
  public EventRead read(String name, String after, Instant notBefore, int limit) {
    if (limit < 1) {
      throw new IllegalArgumentException("limit must be at least 1, not " + limit);
    }
    Log log = new Log(name);
    while (true) {
      try {
        return log.read(after, notBefore, limit);
      } catch (OffsetOutOfRangeException _) {
        // Kafka dropped records that were about to be read. The next try finds them missing.
      }
    }
  }

  /** {@inheritDoc} Here it does nothing: the topic's {@code retention.ms} drops old events. */
  @Override
  public void trim(String name, Instant appendedBefore) {
    // Kafka does it.
  }

  /** Closes the producer, once what it is sending is stored or refused, and the consumers. */
  @Override
  public void close() {
    closed = true;
    closeIdle();
    producer.getProducerFactory().reset();
  }

  private void closeIdle() {
    for (Consumer<String, String> consumer = idle.poll();
        consumer != null;
        consumer = idle.poll()) {
      close(consumer);
    }
  }

  private static void close(Consumer<String, String> consumer) {
    // It has no group to leave and nothing to commit, so there is nothing to wait for.
    consumer.close(CloseOptions.timeout(Duration.ZERO));
  }

  private static String format(long offset) {
    return PREFIX + offset;
  }

  /** The offset a position stands for, or {@link #LOST}. */
  private static long parse(String position) {
    if (!position.startsWith(PREFIX)) {
      return LOST;
    }
    try {
      long offset = Long.parseLong(position.substring(PREFIX.length()));
      return offset < 0 ? LOST : offset;
    } catch (NumberFormatException _) {
      return LOST;
    }
  }

  /** One operation on the log of one event name, which must end in time. */
  private final class Log {

    private final String name;
    private final TopicPartition partition;
    private final long deadline = System.nanoTime() + readLimit.toNanos();
    private boolean warned;

    Log(String name) {
      this.name = name;
      this.partition = partition(name);
    }

    /** The time left, or an exception if there is none. */
    private Duration left() {
      Duration left = Duration.ofNanos(deadline - System.nanoTime());
      if (left.toMillis() < 1) {
        throw tooSlow();
      }
      return left;
    }

    private IllegalStateException tooSlow() {
      return new IllegalStateException(
          "Event '%s': reading Kafka topic '%s' took longer than %s"
              .formatted(name, partition.topic(), readLimit));
    }

    /** The offset {@code spec} asks for; -1 if it asks for a time later than every record. */
    long offset(OffsetSpec spec) {
      return KafkaEventStore.offset(offsets(Map.of(partition, spec), left()), partition);
    }

    /**
     * Reads the log as it is when this is called: where it begins and ends is asked first, in that
     * order. Offsets may have gaps, so whether there is an event between two of them, or after the
     * last one returned, is seen only by reading.
     */
    EventRead read(String after, Instant notBefore, int limit) {
      long from = parse(after);
      long begin = offset(OffsetSpec.earliest());
      long end = offset(OffsetSpec.latest());
      if (from > end) {
        return new EventRead(List.of(), format(end), true, true);
      }
      long kept = Math.max(from, begin);
      long floor = notBefore == null || kept >= end ? kept : floor(notBefore, end);
      boolean truncated = begin > from || !events(kept, floor, 1).isEmpty();
      // One more than asked for shows whether the log goes on; no list holds more than that
      // maximum.
      int most = Math.min(limit, Integer.MAX_VALUE - 1) + 1;
      List<StoredEvent> found = events(Math.max(kept, floor), end, most);
      List<StoredEvent> events = found.stream().limit(limit).toList();
      return new EventRead(
          events,
          events.isEmpty() ? format(end) : events.getLast().position(),
          truncated,
          found.size() <= limit);
    }

    /** The offset of the first record appended at or after a time, or {@code end} if none is. */
    private long floor(Instant notBefore, long end) {
      // Kafka gives negative times a meaning of their own.
      long offset = offset(OffsetSpec.forTimestamp(Math.max(0, notBefore.toEpochMilli())));
      return offset < 0 ? end : Math.min(offset, end);
    }

    /**
     * The events from one offset up to but not including another, at most {@code most}. A poll that
     * gives none says nothing: only the consumer's position tells that the end is reached.
     */
    private List<StoredEvent> events(long start, long end, int most) {
      if (start >= end) {
        return List.of();
      }
      return withConsumer(consumer -> {
        consumer.assign(List.of(partition));
        consumer.seek(partition, start);
        List<StoredEvent> events = new ArrayList<>();
        while (events.size() < most && consumer.position(partition, left()) < end) {
          for (ConsumerRecord<String, String> polled : poll(consumer)) {
            if (polled.offset() < end && events.size() < most) {
              event(polled).ifPresent(events::add);
            }
          }
        }
        return events;
      });
    }

    /** Polls, and keeps the offsets that Kafka puts into its messages out of ours. */
    private ConsumerRecords<String, String> poll(Consumer<String, String> consumer) {
      Duration left = left();
      try {
        return consumer.poll(left);
      } catch (OffsetOutOfRangeException e) {
        throw e;
      } catch (KafkaException | IllegalStateException e) {
        throw new IllegalStateException(
            "Event '%s': reading Kafka topic '%s' failed: %s"
                .formatted(name, partition.topic(), e.getClass().getName()));
      }
    }

    /** The event in a record, or empty if clew did not write it: that is one more gap. */
    private Optional<StoredEvent> event(ConsumerRecord<String, String> stored) {
      Matcher value = VALUE.matcher(Objects.requireNonNullElse(stored.value(), ""));
      if (stored.key() != null && value.matches()) {
        try {
          return Optional.of(
              new StoredEvent(
                  format(stored.offset() + 1),
                  stored.key(),
                  Instant.parse(value.group(1)),
                  Instant.ofEpochMilli(stored.timestamp()),
                  value.group(2)));
        } catch (DateTimeParseException _) {
          // Its message would quote the record.
        }
      }
      if (!warned) {
        warned = true;
        LOG.warn(
            "Event '{}': skipped records in Kafka topic '{}' that clew did not write; only clew may"
                + " write to it",
            name,
            partition.topic());
      }
      return Optional.empty();
    }

    /** Lends a consumer, which serves one thread at a time. One that failed is not used again. */
    private <T> T withConsumer(Function<Consumer<String, String>, T> work) {
      acquire();
      try {
        Consumer<String, String> consumer = idle.poll();
        if (consumer == null) {
          consumer = consumers.createConsumer();
        }
        boolean usable = false;
        try {
          T result = work.apply(consumer);
          usable = true;
          return result;
        } finally {
          giveBack(consumer, usable);
        }
      } finally {
        permits.release();
      }
    }

    private void acquire() {
      try {
        if (!permits.tryAcquire(left().toNanos(), TimeUnit.NANOSECONDS)) {
          throw tooSlow();
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(
            "Event '%s': interrupted while waiting to read".formatted(name), e);
      }
    }

    private void giveBack(Consumer<String, String> consumer, boolean usable) {
      if (usable) {
        idle.push(consumer);
      } else {
        close(consumer);
      }
      if (closed) {
        closeIdle();
      }
    }
  }
}
