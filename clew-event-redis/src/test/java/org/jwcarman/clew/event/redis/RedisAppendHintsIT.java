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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.redis.testcontainers.RedisContainer;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.event.EventStore.EventSubscription;
import org.jwcarman.clew.engine.event.NewEvent;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** What becomes of the hints when rights are missing, a connection is cut, or the channels stop. */
@Testcontainers
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class RedisAppendHintsIT {

  private static final String PREFIX = "clew:events:";

  /** May use every key and command, but no channel, as a user has it by default since Redis 7. */
  private static final String USER = "no-channels";

  private static final String PASSWORD = "test";

  @Container private static final RedisContainer REDIS = RedisFixture.container();

  private final String name = "event-" + UUID.randomUUID();
  private final AtomicInteger told = new AtomicInteger();
  private LettuceConnectionFactory factory;
  private LettuceConnectionFactory restrictedFactory;
  private RedisMessageListenerContainer channels;
  private RedisMessageListenerContainer restrictedChannels;
  private RedisEventStore store;
  private RedisEventStore restricted;

  @BeforeEach
  void connect() {
    cli("acl", "setuser", USER, "reset", "on", ">" + PASSWORD, "~*", "+@all");
    factory = RedisFixture.connectionFactory(REDIS);
    channels = RedisFixture.channels(factory);
    store = new RedisEventStore(new StringRedisTemplate(factory), channels, PREFIX);
    RedisStandaloneConfiguration user =
        new RedisStandaloneConfiguration(RedisFixture.HOST, REDIS.getMappedPort(RedisFixture.PORT));
    user.setUsername(USER);
    user.setPassword(PASSWORD);
    restrictedFactory = new LettuceConnectionFactory(user);
    restrictedFactory.afterPropertiesSet();
    restrictedChannels = RedisFixture.channels(restrictedFactory);
    restricted =
        new RedisEventStore(new StringRedisTemplate(restrictedFactory), restrictedChannels, PREFIX);
  }

  @AfterEach
  void disconnect() {
    channels.stop();
    restrictedChannels.stop();
    factory.destroy();
    restrictedFactory.destroy();
  }

  private static String cli(String... command) {
    String[] line = new String[command.length + 1];
    line[0] = "redis-cli";
    System.arraycopy(command, 0, line, 1, command.length);
    try {
      return REDIS.execInContainer(line).getStdout();
    } catch (IOException e) {
      throw new IllegalStateException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private void append(RedisEventStore by) {
    by.append(List.of(new NewEvent(name, "id", Instant.EPOCH, "{}")));
  }

  private static String subscribers() {
    return cli("client", "list", "type", "pubsub").strip();
  }

  @Test
  void an_append_of_many_events_is_one_hint() {
    NewEvent event = new NewEvent(name, "id", Instant.EPOCH, "{}");
    try (var _ = store.subscribe(name, told::incrementAndGet)) {
      store.append(List.of(event, event, event));
      append(store);

      await().until(() -> told.get() >= 2);
      assertThat(told).hasValue(2);
    }
  }

  @Test
  void a_user_without_rights_on_channels_appends_but_tells_nobody() {
    try (var _ = store.subscribe(name, told::incrementAndGet)) {
      append(restricted);
      assertThat(store.read(name, "redis:0-0", null, 10).events()).hasSize(1);

      append(store);

      await().until(() -> told.get() > 0);
      assertThat(told).as("told of the second event only").hasValue(1);
    }
  }

  @Test
  void a_subscription_that_has_failed_leaves_nothing_and_can_be_tried_again() {
    assertThatThrownBy(() -> restricted.subscribe(name, told::incrementAndGet))
        .hasStackTraceContaining("NOPERM");
    cli("acl", "setuser", USER, "allchannels");

    try (var _ = restricted.subscribe(name, told::incrementAndGet)) {
      append(store);

      await().until(() -> told.get() > 0);
      assertThat(told).as("by the second subscription alone").hasValue(1);
    }
    assertThat(subscribers()).isEmpty();
  }

  @Test
  void one_that_fails_beside_another_does_not_harm_it() {
    String allowed = "allowed-" + UUID.randomUUID();
    cli("acl", "setuser", USER, "resetchannels", "&" + PREFIX + allowed);
    try (var _ = restricted.subscribe(allowed, told::incrementAndGet)) {
      assertThatThrownBy(() -> restricted.subscribe(name, () -> {}))
          .hasStackTraceContaining("NOPERM");

      store.append(List.of(new NewEvent(allowed, "id", Instant.EPOCH, "{}")));

      await().untilAsserted(() -> assertThat(told).hasValue(1));
    }
  }

  @Test
  void hints_come_back_by_themselves_after_the_connection_was_cut() {
    try (var _ = store.subscribe(name, told::incrementAndGet)) {
      assertThat(subscribers()).isNotEmpty();

      cli("client", "kill", "type", "pubsub");

      await()
          .atMost(Duration.ofSeconds(30))
          .until(() -> {
            append(store);
            return told.get() > 0;
          });
    }
  }

  @Test
  void a_redis_that_is_away_fails_the_subscription() {
    LettuceConnectionFactory nowhere =
        new LettuceConnectionFactory(new RedisStandaloneConfiguration(RedisFixture.HOST, 1));
    nowhere.afterPropertiesSet();
    RedisMessageListenerContainer lostChannels = RedisFixture.channels(nowhere);
    RedisEventStore lost =
        new RedisEventStore(new StringRedisTemplate(nowhere), lostChannels, PREFIX);

    assertThatThrownBy(() -> lost.subscribe(name, told::incrementAndGet))
        .hasStackTraceContaining("Connection refused");

    lostChannels.stop();
    nowhere.destroy();
  }

  @Test
  void the_connection_ends_with_the_last_subscription_and_when_the_channels_stop() {
    EventSubscription first = store.subscribe(name, told::incrementAndGet);
    EventSubscription second = store.subscribe(name + "-2", told::incrementAndGet);
    assertThat(subscribers().lines()).hasSize(1);
    first.close();
    assertThat(subscribers().lines()).hasSize(1);
    second.close();
    await().until(() -> subscribers().isEmpty());

    EventSubscription last = store.subscribe(name, told::incrementAndGet);
    assertThat(subscribers().lines()).hasSize(1);
    channels.stop();
    await().until(() -> subscribers().isEmpty());

    last.close();
    store.subscribe(name, told::incrementAndGet).close();
    assertThat(subscribers()).as("after the end").isEmpty();
  }
}
