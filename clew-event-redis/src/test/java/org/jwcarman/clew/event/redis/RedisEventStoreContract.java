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
package org.jwcarman.clew.event.redis;

import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.TestInstance;
import org.jwcarman.clew.engine.event.EventStore;
import org.jwcarman.clew.event.tck.EventStoreContract;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/** The contract on one Redis server, whose own clock gives the append times. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class RedisEventStoreContract extends EventStoreContract {

  private LettuceConnectionFactory factory;
  private StringRedisTemplate redis;
  private RedisMessageListenerContainer channels;
  private RedisMessageListenerContainer otherChannels;
  private RedisEventStore store;
  private RedisEventStore otherNode;

  /** Returns a connection to the class's container, which has started. */
  abstract LettuceConnectionFactory connection();

  @BeforeAll
  void connect() {
    factory = connection();
    redis = new StringRedisTemplate(factory);
    channels = RedisFixture.channels(factory);
    otherChannels = RedisFixture.channels(factory);
    store = new RedisEventStore(redis, channels, "clew:events:");
    otherNode = new RedisEventStore(redis, otherChannels, "clew:events:");
  }

  @AfterAll
  void disconnect() {
    channels.stop();
    otherChannels.stop();
    factory.destroy();
  }

  @Override
  protected EventStore store() {
    return store;
  }

  @Override
  protected Optional<EventStore> otherNode() {
    return Optional.of(otherNode);
  }

  @Override
  protected void advance(Duration duration) {
    long until = millis() + duration.toMillis();
    await().pollDelay(Duration.ZERO).pollInterval(duration).until(() -> millis() >= until);
  }

  private long millis() {
    return Objects.requireNonNull(
        redis.<Long>execute(
            connection -> connection.serverCommands().time(TimeUnit.MILLISECONDS), true));
  }
}
