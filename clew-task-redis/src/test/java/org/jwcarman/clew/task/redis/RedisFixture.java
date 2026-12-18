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
package org.jwcarman.clew.task.redis;

import com.redis.testcontainers.RedisContainer;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.utility.DockerImageName;

/** A Redis in a container, and a template that talks to it. */
final class RedisFixture {

  static final String HOST = "127.0.0.1";
  static final int PORT = 6379;

  private RedisFixture() {}

  /**
   * Returns a container for Redis; the test class declares it {@code static} with
   * {@code @Container}.
   */
  static RedisContainer container() {
    return new RedisContainer(DockerImageName.parse("redis:8-alpine"));
  }

  /** Returns a started connection factory for the container's Redis. */
  static LettuceConnectionFactory connectionFactory(RedisContainer container) {
    LettuceConnectionFactory factory =
        new LettuceConnectionFactory(
            new RedisStandaloneConfiguration(HOST, container.getMappedPort(PORT)));
    factory.afterPropertiesSet();
    return factory;
  }

  /** Returns an empty Redis, as seen through a template over the given factory. */
  static StringRedisTemplate emptyTemplate(LettuceConnectionFactory factory) {
    StringRedisTemplate template = new StringRedisTemplate(factory);
    template.execute(
        connection -> {
          connection.serverCommands().flushAll();
          return null;
        },
        true);
    return template;
  }
}
