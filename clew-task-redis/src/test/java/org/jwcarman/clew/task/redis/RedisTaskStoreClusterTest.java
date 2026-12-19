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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.redis.testcontainers.RedisContainer;
import io.lettuce.core.cluster.SlotHash;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.TakeoverPolicy;
import org.jwcarman.clew.engine.task.Lease;
import org.jwcarman.clew.engine.task.TaskRecord;
import org.jwcarman.clew.engine.task.TaskRequest;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.node.JsonNodeFactory;

/**
 * The store on a one-node Redis Cluster, which refuses a script whose keys span slots, and checks
 * of the scripts' keys.
 */
@Testcontainers
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class RedisTaskStoreClusterTest {

  private static final Instant NOW = Instant.parse("2030-01-01T00:00:00Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

  /** A key argument of a call: the task's key, or a declared one. */
  private static final Pattern CALL = Pattern.compile("redis\\.call\\('(\\w+)', ([^,)]+)");

  private static final Pattern DECLARED = Pattern.compile("key|KEYS\\[(\\d+|i)]");

  @Container private static final RedisContainer REDIS = RedisFixture.clusterContainer();

  private static LettuceConnectionFactory factory;

  private final StringRedisTemplate redis = RedisFixture.emptyTemplate(factory);

  @BeforeAll
  static void connect() {
    RedisFixture.ownAllSlots(REDIS);
    factory = RedisFixture.connectionFactory(REDIS);
  }

  @AfterAll
  static void disconnect() {
    factory.destroy();
  }

  private static TaskRecord task(String taskId, String owner) {
    TaskRequest request =
        new TaskRequest(
            "slow",
            JsonNodeFactory.instance.objectNode(),
            JsonNodeFactory.instance.objectNode(),
            owner,
            JsonNodeFactory.instance.objectNode(),
            TakeoverPolicy.RESUME,
            NOW,
            Duration.ofHours(1));
    return TaskRecord.of(taskId, "exec-" + taskId, request, JsonNodeFactory.instance.arrayNode());
  }

  /**
   * The cluster refuses a script whose declared keys span slots, but not one that touches an
   * undeclared key, so {@link #every_script_declares_every_key_it_touches} checks that statically.
   */
  @Test
  void the_cluster_refuses_a_script_whose_keys_span_slots() {
    RedisScript<Long> spanning =
        new DefaultRedisScript<>("return redis.call('EXISTS', KEYS[1], KEYS[2])", Long.class);
    List<String> keys = List.of("{a}one", "{b}two");

    assertThatThrownBy(() -> redis.execute(spanning, keys)).hasStackTraceContaining("CROSSSLOT");
  }

  @Test
  void every_key_of_a_store_hashes_to_one_slot() {
    RedisTaskStore store = new RedisTaskStore(redis, "clew:tasks:", CLOCK);
    Lease lease = new Lease("node-a", NOW.plusSeconds(30));
    store.create(task("named", "alice").withLease(lease));
    store.create(task("anonymous", null));
    store.countActive("alice", NOW);

    Set<String> keys = redis.keys("*");
    // Lettuce's SlotHash is the CRC16 of a key's hash tag, mod 16384, as Redis computes it.
    Set<Integer> slots = keys.stream().map(SlotHash::getSlot).collect(Collectors.toSet());

    assertThat(keys)
        .hasSize(5)
        .allMatch(key -> key.startsWith("{clew:tasks:}"))
        .contains("{clew:tasks:}task:named", "{clew:tasks:}task:anonymous", "{clew:tasks:}active");
    assertThat(slots).containsExactly(SlotHash.getSlot("clew:tasks:"));
  }

  @Test
  void every_script_declares_every_key_it_touches() {
    for (DefaultRedisScript<?> script : RedisTaskStore.scripts()) {
      Matcher call = CALL.matcher(script.getScriptAsString());
      int calls = 0;
      while (call.find()) {
        calls++;
        assertThat(call.group(2).trim())
            .as("the key of %s in %n%s", call.group(1), script.getScriptAsString())
            .matches(DECLARED);
      }
      assertThat(calls).isPositive();
    }
  }
}
