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
import java.util.Locale;
import org.jwcarman.clew.autoconfigure.ClewEngineAutoConfiguration;
import org.jwcarman.clew.autoconfigure.ClewProperties;
import org.jwcarman.clew.autoconfigure.observation.ClewMetricsAutoConfiguration;
import org.jwcarman.clew.engine.access.HandlerAccess;
import org.jwcarman.clew.engine.encryption.EncryptionKeys;
import org.jwcarman.clew.engine.encryption.Sealer;
import org.jwcarman.clew.engine.event.EventAppender;
import org.jwcarman.clew.engine.event.EventCatalog;
import org.jwcarman.clew.engine.event.EventCursors;
import org.jwcarman.clew.engine.event.EventHandlers;
import org.jwcarman.clew.engine.event.EventSettings;
import org.jwcarman.clew.engine.event.EventStore;
import org.jwcarman.clew.engine.event.EventStreams;
import org.jwcarman.clew.engine.event.EventWatch;
import org.jwcarman.clew.engine.event.HostedPoll;
import org.jwcarman.clew.engine.event.InMemoryEventStore;
import org.jwcarman.clew.engine.event.SourcedPoll;
import org.jwcarman.clew.engine.event.StreamLimits;
import org.jwcarman.clew.engine.event.StreamListener;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.engine.observe.ClewObservations;
import org.jwcarman.clew.engine.tool.ToolSchemaGenerator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingClass;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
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

  private static final String PUSH_ENABLED = "clew.events.push.enabled";

  private static final Logger LOG = LoggerFactory.getLogger(ClewEventsAutoConfiguration.class);

  private static final String STORE = "clew.events.store";

  private static final String TRANSACTIONS =
      "org.springframework.transaction.support.TransactionSynchronizationManager";

  /**
   * Where published events are kept: in memory, unless a store module or the application supplies
   * an {@link EventStore}. The store modules' auto-configurations run first, so when {@code
   * clew.events.store} names a durable store, or is blank and so matches none, and this bean is
   * still wanted, startup fails rather than hide the mistake behind memory.
   */
  @Bean
  @ConditionalOnMissingBean
  EventStore clewEventStore(
      ClewProperties properties, Environment environment, ObjectProvider<Clock> applicationClock) {
    String named = environment.getProperty(STORE);
    if (named != null && named.isBlank()) {
      throw new IllegalStateException(
          "clew.events.store is blank; set it to memory, redis, jdbc, kafka or nats, or remove it");
    }
    ClewProperties.EventStoreType store = properties.events().store();
    if (store != null && store != ClewProperties.EventStoreType.MEMORY) {
      String name = store.name().toLowerCase(Locale.ROOT);
      throw new IllegalStateException(
          ("clew.events.store is %s, but no clew-event-%s store is configured; add the"
                  + " org.jwcarman.clew:clew-event-%s dependency (its auto-configuration not"
                  + " excluded), or set clew.events.store=memory")
              .formatted(name, name, name));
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
      ObjectProvider<Clock> applicationClock,
      ClewObservations observations) {
    return new EventAppender(
        catalog, store, binding(applicationMapper), clock(applicationClock), observations);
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
  ClewEventBridge clewTransactionalEventBridge(ObjectProvider<EventAppender> appender) {
    return new ClewEventBridge(appender, new TransactionalEventWriter());
  }

  @Bean
  EventTrimmer clewEventTrimmer(
      ObjectProvider<EventCatalog> catalog,
      EventStore store,
      ClewProperties properties,
      ObjectProvider<Clock> applicationClock,
      ClewObservations observations) {
    return new EventTrimmer(
        catalog, store, clock(applicationClock), properties.events().trimInterval(), observations);
  }

  /** The {@code events/*} methods; asked for only with an event. */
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
      ObjectProvider<Clock> applicationClock,
      ObjectProvider<EventStreams> streams) {
    if (keys.isEphemeral() && !(store instanceof InMemoryEventStore)) {
      LOG.warn(
          "Event cursors are sealed with a per-process key: a restart turns every cursor into a"
              + " gap. Configure an encryption key, usually with clew.encryption.active-key.");
    }
    ClewProperties.Events events = properties.events();
    EventSettings settings =
        new EventSettings(events.defaultMaxEvents(), events.maxEvents(), events.scanLimit());
    JsonMapper binding = binding(applicationMapper);
    Clock clock = clock(applicationClock);
    EventHandlers polling =
        new EventHandlers(
            catalog,
            new HostedPoll(store, cursors, settings, binding, clock, failures, observations),
            new SourcedPoll(cursors, settings, binding, clock, failures, observations),
            JsonRpcCodec.wireMapper(),
            binding,
            failures,
            observations);
    EventStreams pushing = streams.getIfAvailable();
    return pushing == null ? polling : polling.withStreams(pushing);
  }

  /** Push delivery, on unless {@code clew.events.push.enabled} is false. */
  @Configuration(proxyBeanMethods = false)
  @ConditionalOnBooleanProperty(name = PUSH_ENABLED, matchIfMissing = true)
  static class Push {

    /** The node's one watch of the store, which all its streams share. */
    @Bean
    @Lazy
    EventWatch clewEventWatch(EventStore store, ClewProperties properties) {
      ClewProperties.Events.Push push = properties.events().push();
      return new EventWatch(store, push.interval(), push.bufferSize().toBytes());
    }

    /** The streams tell clew's own meters, by name: the listener's type is not for applications. */
    @Bean
    @Lazy
    EventStreams clewEventStreams(
        EventWatch watch,
        EventCursors cursors,
        ClewProperties properties,
        HandlerFailures failures,
        ObjectProvider<JsonMapper> applicationMapper,
        ObjectProvider<Clock> applicationClock,
        @Qualifier(ClewMetricsAutoConfiguration.STREAM_METERS)
            ObjectProvider<StreamListener> meters) {
      ClewProperties.Events.Push push = properties.events().push();
      return new EventStreams(
          watch,
          cursors,
          new StreamLimits(
              push.maxDuration(),
              push.maxStreams(),
              push.maxStreamsPerCaller(),
              push.maxCatchUps()),
          binding(applicationMapper),
          clock(applicationClock),
          failures,
          meters.getIfAvailable(() -> StreamListener.NONE));
    }

    @Bean
    EventStreamsLifecycle clewEventStreamsLifecycle(ObjectProvider<EventStreams> streams) {
      return new EventStreamsLifecycle(streams);
    }
  }

  /** The application's mapper and clock, chosen as the engine's auto-configuration does. */
  private static JsonMapper binding(ObjectProvider<JsonMapper> applicationMapper) {
    return applicationMapper.getIfAvailable(() -> JsonMapper.builder().build());
  }

  private static Clock clock(ObjectProvider<Clock> applicationClock) {
    return applicationClock.getIfAvailable(Clock::systemUTC);
  }
}
