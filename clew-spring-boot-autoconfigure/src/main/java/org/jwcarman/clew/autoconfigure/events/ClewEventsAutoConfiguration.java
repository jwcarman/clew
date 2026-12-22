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

import java.time.Clock;
import org.jwcarman.clew.autoconfigure.ClewEngineAutoConfiguration;
import org.jwcarman.clew.autoconfigure.ClewProperties;
import org.jwcarman.clew.engine.access.HandlerAccess;
import org.jwcarman.clew.engine.encryption.EncryptionKeys;
import org.jwcarman.clew.engine.encryption.Sealer;
import org.jwcarman.clew.engine.event.EventAppender;
import org.jwcarman.clew.engine.event.EventCatalog;
import org.jwcarman.clew.engine.event.EventCursors;
import org.jwcarman.clew.engine.event.EventHandlers;
import org.jwcarman.clew.engine.event.EventSettings;
import org.jwcarman.clew.engine.event.EventStore;
import org.jwcarman.clew.engine.event.HostedPoll;
import org.jwcarman.clew.engine.event.InMemoryEventStore;
import org.jwcarman.clew.engine.event.SourcedPoll;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.engine.observe.ClewObservations;
import org.jwcarman.clew.engine.tool.ToolSchemaGenerator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingClass;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.env.Environment;
import tools.jackson.databind.json.JsonMapper;

/**
 * Serves the application's {@code @ClewEvent} records when {@code clew.events.enabled} is true.
 * Otherwise it defines no bean, and nothing looks for the records; {@link
 * ClewEventsOffAutoConfiguration} then warns of each one published.
 *
 * <p>The handler scanner asks for the catalog once all singletons exist, and registers the handlers
 * if it has an event. The catalog and what is built from it are lazy, so that nothing gets the
 * application's access, predicate and source beans before then.
 *
 * <p>An application's own {@link EventStore} bean replaces clew's; every other bean is internal.
 */
@AutoConfiguration(after = ClewEngineAutoConfiguration.class)
@ConditionalOnBooleanProperty(ClewEventsAutoConfiguration.ENABLED)
public class ClewEventsAutoConfiguration {

  /** The property that turns events on. */
  public static final String ENABLED = "clew.events.enabled";

  private static final Logger LOG = LoggerFactory.getLogger(ClewEventsAutoConfiguration.class);

  private static final String MEMORY = "memory";

  private static final String TRANSACTIONS =
      "org.springframework.transaction.support.TransactionSynchronizationManager";

  /** Where published events are kept: in memory, unless the application has its own store. */
  @Bean
  @ConditionalOnMissingBean
  EventStore clewEventStore(ClewProperties properties, ObjectProvider<Clock> applicationClock) {
    String store = properties.events().store();
    if (store != null && !store.equalsIgnoreCase(MEMORY)) {
      throw new IllegalStateException(
          "clew.events.store is '%s', but clew has no such store; set it to memory, or remove it"
              .formatted(store));
    }
    return new InMemoryEventStore(clock(applicationClock), properties.events().memory().capacity());
  }

  /** The events, found and checked with their beans. */
  @Bean
  @Lazy
  EventCatalog clewEventCatalog(
      ConfigurableListableBeanFactory beanFactory,
      Environment environment,
      ClewProperties properties,
      ToolSchemaGenerator schemas,
      ObjectProvider<HandlerAccess> access) {
    return EventCatalog.of(
        new EventDeclarations(environment, properties.events())
            .of(EventRecordScanner.scan(beanFactory), beanFactory),
        schemas,
        access.getIfAvailable(() -> HandlerAccess.OPEN));
  }

  @Bean
  EventCursors clewEventCursors(EncryptionKeys keys) {
    return new EventCursors(new Sealer(keys), JsonRpcCodec.wireMapper());
  }

  @Bean
  @Lazy
  EventAppender clewEventAppender(
      EventCatalog catalog,
      EventStore store,
      ObjectProvider<JsonMapper> applicationMapper,
      ObjectProvider<Clock> applicationClock) {
    return new EventAppender(catalog, store, binding(applicationMapper), clock(applicationClock));
  }

  /**
   * Stores what the application publishes, at once: there is no {@code spring-tx}. The class is
   * named, not looked for at run time, so that a native image decides it at build time.
   */
  @Bean
  @ConditionalOnMissingClass(TRANSACTIONS)
  ClewEventBridge clewEventBridge(ObjectProvider<EventAppender> appender) {
    return new ClewEventBridge(appender, EventWriter.AT_ONCE);
  }

  /** Stores what the application publishes when the publisher's transaction, if any, commits. */
  @Bean
  @ConditionalOnClass(name = TRANSACTIONS)
  ClewEventBridge clewTransactionalEventBridge(
      ObjectProvider<EventAppender> appender, ObjectProvider<EventStore> store) {
    return new ClewEventBridge(appender, new TransactionalEventWriter(store));
  }

  @Bean
  EventTrimmer clewEventTrimmer(
      ObjectProvider<EventCatalog> catalog,
      EventStore store,
      ClewProperties properties,
      ObjectProvider<Clock> applicationClock) {
    return new EventTrimmer(
        catalog, store, clock(applicationClock), properties.events().trimInterval());
  }

  /** The {@code events/list} and {@code events/poll} methods; asked for only with an event. */
  @Bean
  @Lazy
  EventHandlers clewEventHandlers(
      EventCatalog catalog,
      EventStore store,
      EventCursors cursors,
      EncryptionKeys keys,
      ClewProperties properties,
      HandlerFailures failures,
      ClewObservations observations,
      ObjectProvider<JsonMapper> applicationMapper,
      ObjectProvider<Clock> applicationClock) {
    if (keys.isEphemeral() && !(store instanceof InMemoryEventStore)) {
      LOG.warn(
          "Event cursors are sealed with a per-process key: a restart turns every cursor into a"
              + " gap. Set clew.encryption.active-key.");
    }
    ClewProperties.Events events = properties.events();
    EventSettings settings =
        new EventSettings(events.defaultMaxEvents(), events.maxEvents(), events.scanLimit());
    JsonMapper binding = binding(applicationMapper);
    Clock clock = clock(applicationClock);
    return new EventHandlers(
        catalog,
        new HostedPoll(store, cursors, settings, binding, clock, failures, observations),
        new SourcedPoll(cursors, settings, binding, clock, failures, observations),
        JsonRpcCodec.wireMapper(),
        binding,
        failures,
        observations);
  }

  /** The application's mapper and clock, chosen as the engine's auto-configuration does. */
  private static JsonMapper binding(ObjectProvider<JsonMapper> applicationMapper) {
    return applicationMapper.getIfAvailable(() -> JsonMapper.builder().build());
  }

  private static Clock clock(ObjectProvider<Clock> applicationClock) {
    return applicationClock.getIfAvailable(Clock::systemUTC);
  }
}
