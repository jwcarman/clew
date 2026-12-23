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

import io.nats.client.Connection;
import io.nats.client.JetStreamOptions;
import org.jwcarman.clew.engine.event.EventCatalog;
import org.jwcarman.clew.engine.event.EventStore;
import org.jwcarman.clew.engine.event.EventType;
import org.jwcarman.clew.event.nats.NatsEventStore;
import org.jwcarman.clew.event.nats.NatsStreamCheck;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Keeps clew's published events in NATS when events are on, {@code clew-event-nats} is on the
 * classpath and {@code clew.events.store} is {@code nats} or unset. It runs before the events'
 * auto-configuration and after the other stores', so with one of their modules present and the
 * property unset, NATS is not the store.
 *
 * <p>Spring Boot does not configure NATS, so the application declares the {@link Connection}, and,
 * if JetStream is behind a domain or prefix, a {@link JetStreamOptions}. The streams must exist:
 * clew never creates one, and startup fails naming each that is missing or does not fit.
 */
@AutoConfiguration(
    after = ClewKafkaEventStoreAutoConfiguration.class,
    before = ClewEventsAutoConfiguration.class)
@ConditionalOnBooleanProperty(ClewEventsAutoConfiguration.ENABLED)
@ConditionalOnClass(name = ClewEventStores.NATS_STORE_CLASS)
@ConditionalOnProperty(name = "clew.events.store", havingValue = "nats", matchIfMissing = true)
public class ClewNatsEventStoreAutoConfiguration {

  /** Only the nested configuration holds beans; Spring instantiates this class reflectively. */
  private ClewNatsEventStoreAutoConfiguration() {}

  /** Nested, so that nothing here names a NATS class unless the conditions above have passed. */
  @Configuration(proxyBeanMethods = false)
  @ConditionalOnMissingBean(EventStore.class)
  @EnableConfigurationProperties(ClewNatsEventStoreProperties.class)
  static class Store {

    /** The NATS-backed event store. */
    @Bean
    NatsEventStore clewEventStore(
        Connection connection,
        ObjectProvider<JetStreamOptions> options,
        ClewNatsEventStoreProperties properties) {
      return new NatsEventStore(connection, orDefault(options), properties.subjectPrefix());
    }

    @Bean
    NatsStreamCheck clewNatsStreamCheck(
        Connection connection,
        ObjectProvider<JetStreamOptions> options,
        ClewNatsEventStoreProperties properties,
        ObjectProvider<EventCatalog> catalog) {
      return new NatsStreamCheck(
          connection,
          orDefault(options),
          properties.subjectPrefix(),
          () ->
              catalog.getObject().all().stream()
                  .filter(EventType::hosted)
                  .map(EventType::declaration)
                  .toList());
    }

    private static JetStreamOptions orDefault(ObjectProvider<JetStreamOptions> options) {
      return options.getIfAvailable(JetStreamOptions::defaultOptions);
    }
  }
}
