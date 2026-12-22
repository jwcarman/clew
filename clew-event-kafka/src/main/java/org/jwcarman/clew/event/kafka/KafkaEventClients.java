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

import java.util.HashMap;
import java.util.Map;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;

/**
 * Makes the clients of a {@link KafkaEventStore} from an application's Kafka settings. What the
 * store relies on replaces the application's choice: the serializers, how records are acknowledged
 * and kept in order, no transactions, no consumer group, and where a consumer starts.
 */
public final class KafkaEventClients {

  private KafkaEventClients() {}

  /**
   * Returns the producer of a store, which closes it.
   *
   * @param settings a Kafka producer's configuration: how to connect, and any tuning
   */
  public static KafkaTemplate<String, String> producer(Map<String, Object> settings) {
    Map<String, Object> config = new HashMap<>(settings);
    config.put(ProducerConfig.ACKS_CONFIG, "all");
    // Keeps the records in order when one is sent again. Kafka refuses it beside some values of the
    // two settings removed.
    config.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);
    config.remove(ProducerConfig.RETRIES_CONFIG);
    config.remove(ProducerConfig.MAX_IN_FLIGHT_REQUESTS_PER_CONNECTION);
    config.remove(ProducerConfig.TRANSACTIONAL_ID_CONFIG);
    KafkaTemplate<String, String> producer =
        new KafkaTemplate<>(
            new DefaultKafkaProducerFactory<>(
                config, new StringSerializer(), new StringSerializer()));
    // The default listener logs the payload of a record that fails.
    producer.setProducerListener(null);
    return producer;
  }

  /**
   * Returns what makes the consumers of a store, which closes them.
   *
   * @param settings a Kafka consumer's configuration: how to connect, and any tuning
   */
  public static ConsumerFactory<String, String> consumers(Map<String, Object> settings) {
    Map<String, Object> config = new HashMap<>(settings);
    config.remove(ConsumerConfig.GROUP_ID_CONFIG);
    config.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
    config.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "none");
    config.put(ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG, false);
    // The end of the log that the store reads up to is that of this level.
    config.put(ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_uncommitted");
    // The store only fetches what is there. A fetch that waited at the end of one log would hold up
    // the consumer's next read, of another.
    config.put(ConsumerConfig.FETCH_MAX_WAIT_MS_CONFIG, 0);
    return new DefaultKafkaConsumerFactory<>(
        config, new StringDeserializer(), new StringDeserializer());
  }
}
