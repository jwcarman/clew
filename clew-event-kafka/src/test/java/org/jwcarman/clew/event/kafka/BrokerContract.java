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

import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.admin.RecordsToDelete;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.TestInstance;
import org.jwcarman.clew.engine.event.EventStore;
import org.jwcarman.clew.event.tck.EventStoreContract;
import org.springframework.kafka.core.KafkaTemplate;

/** The contract on one broker, whose own clock gives the append times. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class BrokerContract extends EventStoreContract {

  /** A topic of the test's own, whose append times tell the broker's time. */
  private static final String CLOCK = "clock";

  private Admin admin;
  private KafkaTemplate<String, String> clock;
  private KafkaEventStore store;

  /** Returns how to connect to the broker, which has started. */
  abstract Map<String, Object> settings();

  @BeforeAll
  void connect() {
    Map<String, Object> settings = settings();
    admin = Admin.create(settings);
    clock = KafkaEventClients.producer(settings);
    store =
        new KafkaEventStore(
            KafkaEventClients.producer(settings),
            KafkaEventClients.consumers(settings),
            admin,
            KafkaFixture.PREFIX,
            2);
    KafkaFixture.createTopic(admin, CLOCK);
  }

  @AfterAll
  void disconnect() {
    store.close();
    clock.getProducerFactory().reset();
    admin.close();
  }

  @Override
  protected EventStore store() {
    return store;
  }

  @Override
  protected String eventLog() {
    String name = super.eventLog();
    KafkaFixture.createTopic(admin, KafkaFixture.PREFIX + name);
    return name;
  }

  @Override
  protected void advance(Duration duration) {
    long until = millis() + duration.toMillis();
    await().pollDelay(Duration.ZERO).pollInterval(duration).until(() -> millis() >= until);
  }

  private long millis() {
    return clock.send(CLOCK, "tick").join().getRecordMetadata().timestamp();
  }

  /** Does at once what the topic's retention would do later. */
  @Override
  protected void trim(String name, Instant appendedBefore) {
    TopicPartition topic = new TopicPartition(KafkaFixture.PREFIX + name, 0);
    long kept = offset(topic, OffsetSpec.forTimestamp(appendedBefore.toEpochMilli()));
    admin
        .deleteRecords(
            Map.of(
                topic,
                RecordsToDelete.beforeOffset(kept < 0 ? offset(topic, OffsetSpec.latest()) : kept)))
        .all()
        .toCompletionStage()
        .toCompletableFuture()
        .join();
  }

  private long offset(TopicPartition topic, OffsetSpec spec) {
    return admin
        .listOffsets(Map.of(topic, spec))
        .partitionResult(topic)
        .toCompletionStage()
        .toCompletableFuture()
        .join()
        .offset();
  }
}
