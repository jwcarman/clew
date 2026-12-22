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
import static org.assertj.core.api.Assertions.assertThatCode;

import java.util.Map;
import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.ProducerFactory;

/** What becomes of an application's settings. No client here gets as far as a broker. */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class KafkaEventClientsTest {

  private static final Map<String, Object> NOBODY =
      Map.of(CommonClientConfigs.BOOTSTRAP_SERVERS_CONFIG, "127.0.0.1:1");

  @Nested
  class Producer_limits {

    private static Map<String, Object> made(Map<String, Object> settings) {
      return KafkaEventClients.producer(settings).getProducerFactory().getConfigurationProperties();
    }

    @Test
    void are_shorter_than_kafkas_own() {
      assertThat(made(NOBODY))
          .containsEntry(ProducerConfig.MAX_BLOCK_MS_CONFIG, 10_000)
          .containsEntry(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 10_000)
          .containsEntry(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 30_000);
    }

    /** With only one of the pair, or a long linger, Kafka may refuse to make the producer. */
    @ParameterizedTest
    @CsvSource({"request.timeout.ms, 30000", "linger.ms, 25000", "delivery.timeout.ms, 60000"})
    void leave_kafkas_own_beside_one_that_the_application_sets(String key, String value) {
      Map<String, Object> settings = KafkaFixture.with(NOBODY, key, value);

      assertThat(made(settings))
          .containsEntry(key, value)
          .containsEntry(ProducerConfig.MAX_BLOCK_MS_CONFIG, 10_000);
      assertThat(made(settings).keySet())
          .containsOnlyOnce(key)
          .filteredOn(set ->
              set.equals(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG)
                  || set.equals(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG))
          .allMatch(key::equals);
      ProducerFactory<String, String> factory =
          KafkaEventClients.producer(settings).getProducerFactory();
      assertThatCode(() -> factory.createProducer().close()).doesNotThrowAnyException();
      factory.reset();
    }

    @Test
    void give_way_to_the_applications_wait_for_metadata_alone() {
      assertThat(made(KafkaFixture.with(NOBODY, ProducerConfig.MAX_BLOCK_MS_CONFIG, "500")))
          .containsEntry(ProducerConfig.MAX_BLOCK_MS_CONFIG, "500")
          .containsEntry(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 10_000)
          .containsEntry(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 30_000);
    }
  }

  @Test
  void a_group_and_offset_reset_do_not_reach_the_consumers() {
    Map<String, Object> app =
        Map.of(
            ConsumerConfig.GROUP_ID_CONFIG, "app",
            ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "latest",
            ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed",
            ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, true);

    ConsumerFactory<String, String> made = KafkaEventClients.consumers(app);

    assertThat(made.getConfigurationProperties())
        .doesNotContainKey(ConsumerConfig.GROUP_ID_CONFIG)
        .containsEntry(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "none")
        .containsEntry(ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_uncommitted")
        .containsEntry(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false)
        .containsEntry(ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG, false);
  }

  @Test
  void consumers_fetch_less_than_kafkas_own_unless_the_application_says_how_much() {
    String fetch = ConsumerConfig.MAX_PARTITION_FETCH_BYTES_CONFIG;

    assertThat(KafkaEventClients.consumers(NOBODY).getConfigurationProperties())
        .hasEntrySatisfying(
            fetch,
            bytes ->
                assertThat((Integer) bytes)
                    .isLessThan(ConsumerConfig.DEFAULT_MAX_PARTITION_FETCH_BYTES));
    assertThat(
            KafkaEventClients.consumers(KafkaFixture.with(NOBODY, fetch, "2097152"))
                .getConfigurationProperties())
        .containsEntry(fetch, "2097152");
  }
}
