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
package org.jwcarman.clew.autoconfigure.task.redis;

import java.time.Clock;
import org.jwcarman.clew.autoconfigure.ClewEngineAutoConfiguration;
import org.jwcarman.clew.autoconfigure.task.ClewTaskStores;
import org.jwcarman.clew.autoconfigure.task.ConditionalOnClewTaskStore;
import org.jwcarman.clew.engine.task.TaskStore;
import org.jwcarman.clew.task.redis.RedisTaskStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Keeps clew's tasks in Redis when {@code clew-task-redis} is on the classpath. It runs after
 * Spring Boot's Redis auto-configuration, which provides the connection, and before the engine's,
 * whose in-memory store must see this one first. Without a {@link RedisConnectionFactory} it stays
 * out, and the engine refuses to fall back to memory unless {@code clew.tasks.store=memory} asks
 * for it.
 */
@AutoConfiguration(
    afterName = "org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration",
    before = ClewEngineAutoConfiguration.class)
@ConditionalOnClass(name = ClewTaskStores.REDIS_STORE_CLASS)
public class ClewRedisTaskStoreAutoConfiguration {

  /** Only the nested configuration holds beans; Spring instantiates this class reflectively. */
  private ClewRedisTaskStoreAutoConfiguration() {}

  /** Nested, so that nothing here names a Redis class unless the condition above has passed. */
  @Configuration(proxyBeanMethods = false)
  @ConditionalOnBean(RedisConnectionFactory.class)
  @ConditionalOnClewTaskStore(ClewTaskStores.REDIS)
  @EnableConfigurationProperties(ClewRedisTaskStoreProperties.class)
  static class Store {

    /** The Redis-backed task store, unless the application defines its own. */
    @Bean
    @ConditionalOnMissingBean(TaskStore.class)
    RedisTaskStore clewTaskStore(
        RedisConnectionFactory connectionFactory,
        ClewRedisTaskStoreProperties properties,
        ObjectProvider<Clock> applicationClock) {
      return new RedisTaskStore(
          new StringRedisTemplate(connectionFactory),
          properties.keyPrefix(),
          ClewEngineAutoConfiguration.clock(applicationClock));
    }
  }
}
