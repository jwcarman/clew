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
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/** The contract on Valkey, which the guide says works too. */
@Testcontainers
class ValkeyEventStoreContractIT extends RedisEventStoreContract {

  @Container
  private static final RedisContainer VALKEY =
      new RedisContainer(
          DockerImageName.parse("valkey/valkey:8-alpine").asCompatibleSubstituteFor("redis"));

  @Override
  LettuceConnectionFactory connection() {
    return RedisFixture.connectionFactory(VALKEY);
  }
}
