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

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.UnknownTopicOrPartitionException;
import org.testcontainers.kafka.KafkaContainer;

/** A Kafka broker in a container, and what the tests need to use it. */
final class KafkaFixture {

  static final String PREFIX = "clew.events.";

  /** The one topic setting the store requires. */
  static final Map<String, String> LOG_APPEND_TIME =
      Map.of("message.timestamp.type", "LogAppendTime");

  private KafkaFixture() {}

  /**
   * Returns a container for Kafka; the test class declares it {@code static} with
   * {@code @Container}.
   */
  static KafkaContainer container() {
    return new KafkaContainer("apache/kafka:4.4.0");
  }

  /** Returns how to connect to the container's broker. */
  static Map<String, Object> settings(KafkaContainer kafka) {
    return settings(kafka.getBootstrapServers());
  }

  /** Returns how to connect to a broker. */
  static Map<String, Object> settings(String bootstrapServers) {
    return Map.of(CommonClientConfigs.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
  }

  /** Returns {@code settings} with one more. */
  static Map<String, Object> with(Map<String, Object> settings, String key, Object value) {
    Map<String, Object> more = new HashMap<>(settings);
    more.put(key, value);
    return more;
  }

  /** Creates a topic of one partition, as an application should. */
  static void createTopic(Admin admin, String topic) {
    createTopic(admin, topic, 1, LOG_APPEND_TIME);
  }

  /**
   * Creates a topic and waits until the broker serves it, which may be a moment after it has said
   * that the topic is created.
   */
  static void createTopic(Admin admin, String topic, int partitions, Map<String, String> config) {
    NewTopic created = new NewTopic(topic, Optional.of(partitions), Optional.empty());
    admin
        .createTopics(List.of(created.configs(config)))
        .all()
        .toCompletionStage()
        .toCompletableFuture()
        .join();
    Map<TopicPartition, OffsetSpec> ends =
        IntStream.range(0, partitions)
            .boxed()
            .collect(
                Collectors.toMap(
                    partition -> new TopicPartition(topic, partition), _ -> OffsetSpec.latest()));
    await()
        .ignoreExceptionsMatching(e ->
            e instanceof ExecutionException
                && e.getCause() instanceof UnknownTopicOrPartitionException)
        .until(() -> admin.listOffsets(ends).all().get().size() == partitions);
  }
}
