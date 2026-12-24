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

import com.redis.testcontainers.RedisContainer;
import io.lettuce.core.ClientOptions;
import io.lettuce.core.SocketOptions;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.containers.output.WaitingConsumer;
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
    return container("8");
  }

  /** Returns a container for a given version of Redis. */
  static RedisContainer container(String version) {
    return new RedisContainer(DockerImageName.parse("redis:" + version + "-alpine"));
  }

  /**
   * Returns a container for a one-node Redis Cluster; once it is started, {@link #ownAllSlots}
   * makes the cluster usable. It enforces the slot rules of any cluster: a script whose keys hash
   * to different slots is refused.
   */
  static RedisContainer clusterContainer() {
    // The cluster bus port is never mapped out of the container, so no peer can reach it.
    return container()
        .withCommand(
            "redis-server", "--cluster-enabled", "yes", "--cluster-bus-port-protected-mode", "no");
  }

  /** Gives the started one-node cluster every slot and waits until it serves them. */
  static void ownAllSlots(RedisContainer container) {
    try {
      ExecResult result =
          container.execInContainer("redis-cli", "cluster", "addslotsrange", "0", "16383");
      if (result.getExitCode() != 0 || !result.getStdout().contains("OK")) {
        throw new IllegalStateException("Could not assign the slots: " + result);
      }
      WaitingConsumer output = new WaitingConsumer();
      container.followOutput(output);
      output.waitUntil(
          frame -> frame.getUtf8String().contains("Cluster state changed: ok"),
          30,
          TimeUnit.SECONDS);
    } catch (IOException | TimeoutException e) {
      throw new IllegalStateException("The cluster did not come up", e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while the cluster came up", e);
    }
  }

  /**
   * Returns a started connection factory for the container's Redis. Its connect and command
   * timeouts are short, so a Redis that never answers fails a test in seconds.
   */
  static LettuceConnectionFactory connectionFactory(RedisContainer container) {
    LettuceClientConfiguration client =
        LettuceClientConfiguration.builder()
            .commandTimeout(Duration.ofSeconds(10))
            .clientOptions(
                ClientOptions.builder()
                    .socketOptions(
                        SocketOptions.builder().connectTimeout(Duration.ofSeconds(5)).build())
                    .build())
            .build();
    LettuceConnectionFactory factory =
        new LettuceConnectionFactory(
            new RedisStandaloneConfiguration(HOST, container.getMappedPort(PORT)), client);
    factory.afterPropertiesSet();
    return factory;
  }

  /** Returns what tells stores of new events, running; the test stops it before the factory. */
  static RedisMessageListenerContainer channels(LettuceConnectionFactory factory) {
    RedisMessageListenerContainer channels = new RedisMessageListenerContainer();
    channels.setConnectionFactory(factory);
    channels.setTaskExecutor(Runnable::run);
    channels.afterPropertiesSet();
    channels.start();
    return channels;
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
