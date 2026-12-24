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

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.redis.testcontainers.RedisContainer;
import io.lettuce.core.RedisURI;
import io.lettuce.core.resource.ClientResources;
import io.lettuce.core.resource.SocketAddressResolver;
import java.net.SocketAddress;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.event.NewEvent;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** The store as a bean, whose context stops and starts it together with the Redis client. */
@Testcontainers
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class RedisEventStoreLifecycleIT {

  private static final String NAME = "shipped";

  @Container private static final RedisContainer REDIS = RedisFixture.container();

  private final SlowToConnect resolver = new SlowToConnect();
  private final ClientResources resources =
      ClientResources.builder().socketAddressResolver(resolver).build();
  private final GenericApplicationContext context = new GenericApplicationContext();
  private final AtomicInteger told = new AtomicInteger();
  private RedisEventStore store;

  /**
   * Once told to, holds each connection back just before it is made, until the Redis client has
   * stopped or a second has passed.
   */
  private static final class SlowToConnect extends SocketAddressResolver {

    private final AtomicBoolean holding = new AtomicBoolean();
    private final CountDownLatch connecting = new CountDownLatch(1);
    private final CountDownLatch clientStopped = new CountDownLatch(1);

    @Override
    public SocketAddress resolve(RedisURI uri) {
      if (!holding.get()) {
        return super.resolve(uri);
      }
      connecting.countDown();
      try {
        clientStopped.await(1, TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(e);
      }
      return super.resolve(uri);
    }
  }

  /** Stops right after the Redis client, whose phase is 0. */
  private record AfterTheClient(CountDownLatch stopped) implements SmartLifecycle {

    @Override
    public void start() {
      // Only its stop matters.
    }

    @Override
    public void stop() {
      stopped.countDown();
    }

    @Override
    public boolean isRunning() {
      return stopped.getCount() > 0;
    }

    @Override
    public int getPhase() {
      return -1;
    }
  }

  @BeforeEach
  void start() {
    context.registerBean(
        LettuceConnectionFactory.class,
        () ->
            new LettuceConnectionFactory(
                new RedisStandaloneConfiguration(
                    RedisFixture.HOST, REDIS.getMappedPort(RedisFixture.PORT)),
                LettuceClientConfiguration.builder().clientResources(resources).build()));
    context.registerBean(
        RedisEventStore.class,
        () ->
            new RedisEventStore(
                new StringRedisTemplate(context.getBean(LettuceConnectionFactory.class)),
                "clew:events:"));
    context.registerBean(AfterTheClient.class, () -> new AfterTheClient(resolver.clientStopped));
    context.refresh();
    store = context.getBean(RedisEventStore.class);
  }

  @AfterEach
  void stop() {
    // Not shutdown(), which returns a type of Netty's.
    context.close();
  }

  @Test
  void a_context_closes_while_the_store_connects_to_be_told_of_events()
      throws InterruptedException {
    // The connection that all commands share is there; the one that is told of events is not.
    store.head(NAME);
    resolver.holding.set(true);
    Thread.ofVirtual().start(() -> store.subscribe(NAME, told::incrementAndGet));
    assertThat(resolver.connecting.await(10, TimeUnit.SECONDS)).isTrue();

    CompletableFuture<Void> closed =
        CompletableFuture.runAsync(context::close, task -> Thread.ofVirtual().start(task));

    assertThat(closed).succeedsWithin(Duration.ofSeconds(15));
  }

  @Test
  void a_subscription_made_while_the_context_is_stopped_begins_when_it_starts_again() {
    context.stop();
    assertThat(store.isRunning()).isFalse();
    try (var _ = store.subscribe(NAME, told::incrementAndGet)) {
      context.start();
      store.append(List.of(new NewEvent(NAME, "id", Instant.EPOCH, "{}")));

      await().untilAsserted(() -> assertThat(told).hasValue(1));
    } finally {
      context.close();
    }
  }
}
