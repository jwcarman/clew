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
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.jwcarman.clew.engine.task.TaskStore;
import org.jwcarman.clew.task.tck.TaskStoreContract;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * The contract on a one-node Redis Cluster, which refuses any script whose keys span slots: every
 * operation must keep to the one slot of the store's hash tag.
 */
@Testcontainers
class RedisTaskStoreClusterContractIT extends TaskStoreContract {

  @Container private static final RedisContainer REDIS = RedisFixture.clusterContainer();

  private static LettuceConnectionFactory factory;

  private final TaskStore store =
      new RedisTaskStore(RedisFixture.emptyTemplate(factory), "clew:tasks:");

  @BeforeAll
  static void connect() {
    RedisFixture.ownAllSlots(REDIS);
    factory = RedisFixture.connectionFactory(REDIS);
  }

  @AfterAll
  static void disconnect() {
    factory.destroy();
  }

  @Override
  protected TaskStore store() {
    return store;
  }

  /** Redis deletes each task's key itself, by Redis's clock, when its ttl is up. */
  @Override
  protected boolean expiresKeysItself() {
    return true;
  }

  /** Redis deletes each task's key itself when its ttl is up; there is no sweep to run. */
  @Override
  protected void sweep() {
    // Nothing to trigger: PEXPIREAT does the sweeping.
  }
}
