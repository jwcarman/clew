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

import org.jwcarman.clew.engine.event.EventStore;
import org.jwcarman.clew.event.redis.RedisEventStore;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.VirtualThreadTaskExecutor;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/**
 * Keeps clew's published events in Redis when events are on, {@code clew-event-redis} is on the
 * classpath and {@code clew.events.store} is {@code redis} or unset. It runs after Spring Boot's
 * Redis auto-configuration, which provides the connection, and before the JDBC store's and the
 * events', so with both store modules present and the property unset, Redis is the store. Without a
 * {@link RedisConnectionFactory} startup fails, naming the missing bean.
 */
@AutoConfiguration(
    afterName = "org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration",
    before = {ClewJdbcEventStoreAutoConfiguration.class, ClewEventsAutoConfiguration.class})
@ConditionalOnBooleanProperty(ClewEventsAutoConfiguration.ENABLED)
@ConditionalOnClass(name = ClewEventStores.REDIS_STORE_CLASS)
@ConditionalOnProperty(name = "clew.events.store", havingValue = "redis", matchIfMissing = true)
public class ClewRedisEventStoreAutoConfiguration {

  private static final String CHANNELS = "clewEventChannels";

  /** Only the nested configuration holds beans; Spring instantiates this class reflectively. */
  private ClewRedisEventStoreAutoConfiguration() {}

  /** Nested, so that nothing here names a Redis class unless the conditions above have passed. */
  @Configuration(proxyBeanMethods = false)
  @ConditionalOnMissingBean(EventStore.class)
  @EnableConfigurationProperties(ClewRedisEventStoreProperties.class)
  static class Store {

    /**
     * Tells the store of new events. No injection point of the application's gets it. It opens no
     * connection before there is a subscription.
     *
     * <p>It is a bean so that Spring stops it before the Redis client. A connection that is being
     * made when its client stops may never come about or fail, and to stop would then wait for
     * ever.
     */
    @Bean(name = CHANNELS, defaultCandidate = false)
    RedisMessageListenerContainer clewEventChannels(RedisConnectionFactory connectionFactory) {
      RedisMessageListenerContainer channels = new RedisMessageListenerContainer();
      channels.setConnectionFactory(connectionFactory);
      // What the store has it run returns at once, so the client's own thread may run it.
      channels.setTaskExecutor(Runnable::run);
      // Jedis has a thread wait for messages; Lettuce does not use this.
      channels.setSubscriptionExecutor(new VirtualThreadTaskExecutor("clew-event-redis-"));
      return channels;
    }

    /** The Redis-backed event store. */
    @Bean
    RedisEventStore clewEventStore(
        RedisConnectionFactory connectionFactory,
        @Qualifier(CHANNELS) RedisMessageListenerContainer channels,
        ClewRedisEventStoreProperties properties) {
      // Not the application's template, which may take part in transactions.
      return new RedisEventStore(
          new StringRedisTemplate(connectionFactory), channels, properties.keyPrefix());
    }
  }
}
