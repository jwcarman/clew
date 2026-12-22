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
package org.jwcarman.clew.autoconfigure.events;

import java.util.HashMap;
import java.util.Map;
import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.clients.admin.Admin;
import org.jwcarman.clew.engine.event.EventCatalog;
import org.jwcarman.clew.engine.event.EventStore;
import org.jwcarman.clew.engine.event.EventType;
import org.jwcarman.clew.event.kafka.KafkaEventClients;
import org.jwcarman.clew.event.kafka.KafkaEventStore;
import org.jwcarman.clew.event.kafka.KafkaTopicCheck;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.kafka.autoconfigure.KafkaConfigBuilder;
import org.springframework.boot.kafka.autoconfigure.KafkaConfigBuilder.ConfigBuilder;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Keeps clew's published events in Kafka when events are on, {@code clew-event-kafka} is on the
 * classpath and {@code clew.events.store} is {@code kafka} or unset. It runs after Spring Boot's
 * Kafka auto-configuration, which says how to connect, and before the events'. It also runs after
 * the other stores', so with one of their modules present and the property unset, Kafka is not the
 * store.
 *
 * <p>The store's clients are its own: they are made from {@code spring.kafka.*}, but the
 * application's Kafka beans are neither used nor replaced. The topics must exist: clew never
 * creates one, and startup fails naming the first that is missing or does not fit.
 */
@AutoConfiguration(
    after = ClewJdbcEventStoreAutoConfiguration.class,
    afterName = "org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration",
    before = ClewEventsAutoConfiguration.class)
@ConditionalOnBooleanProperty(ClewEventsAutoConfiguration.ENABLED)
@ConditionalOnClass(name = ClewEventStores.KAFKA_STORE_CLASS)
@ConditionalOnProperty(name = "clew.events.store", havingValue = "kafka", matchIfMissing = true)
public class ClewKafkaEventStoreAutoConfiguration {

  private static final String ADMIN = "clewEventAdmin";

  /** How many polls may read events at once; one that finds no new event does not count. */
  private static final int CONSUMERS = 4;

  /** Only the nested configuration holds beans; Spring instantiates this class reflectively. */
  private ClewKafkaEventStoreAutoConfiguration() {}

  /** Nested, so that nothing here names a Kafka class unless the conditions above have passed. */
  @Configuration(proxyBeanMethods = false)
  @ConditionalOnMissingBean(EventStore.class)
  @EnableConfigurationProperties(ClewKafkaEventStoreProperties.class)
  static class Store {

    /** Closed after the store and the check. No injection point of the application's gets it. */
    @Bean(name = ADMIN, defaultCandidate = false)
    Admin clewEventAdmin(KafkaProperties kafka, KafkaConnectionDetails connection) {
      return Admin.create(settings(KafkaConfigBuilder.of(kafka).admin(), connection));
    }

    /** The Kafka-backed event store. */
    @Bean
    KafkaEventStore clewEventStore(
        KafkaProperties kafka,
        KafkaConnectionDetails connection,
        @Qualifier(ADMIN) Admin admin,
        ClewKafkaEventStoreProperties properties) {
      KafkaConfigBuilder builder = KafkaConfigBuilder.of(kafka);
      return new KafkaEventStore(
          KafkaEventClients.producer(settings(builder.producer(), connection)),
          KafkaEventClients.consumers(settings(builder.consumer(), connection)),
          admin,
          properties.topicPrefix(),
          CONSUMERS);
    }

    @Bean
    KafkaTopicCheck clewKafkaTopicCheck(
        @Qualifier(ADMIN) Admin admin,
        ClewKafkaEventStoreProperties properties,
        ObjectProvider<EventCatalog> catalog) {
      return new KafkaTopicCheck(
          admin,
          properties.topicPrefix(),
          () ->
              catalog.getObject().all().stream()
                  .filter(EventType::hosted)
                  .map(EventType::declaration)
                  .toList());
    }

    /** The settings of one kind of client, whose ID, if any, is not that of the application's. */
    private static Map<String, Object> settings(
        ConfigBuilder client, KafkaConnectionDetails connection) {
      Map<String, Object> settings =
          new HashMap<>(client.withConnectionDetails(connection).build());
      settings.computeIfPresent(
          CommonClientConfigs.CLIENT_ID_CONFIG, (_, id) -> id + "-clew-events");
      return settings;
    }
  }
}
