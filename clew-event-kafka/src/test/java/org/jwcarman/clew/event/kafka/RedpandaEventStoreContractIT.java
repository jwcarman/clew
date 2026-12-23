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
package org.jwcarman.clew.event.kafka;

import java.util.Map;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.redpanda.RedpandaContainer;

/** The contract on Redpanda, which speaks the protocol of Kafka. */
@Testcontainers
class RedpandaEventStoreContractIT extends BrokerContract {

  @Container
  private static final RedpandaContainer BROKER =
      new RedpandaContainer("docker.redpanda.com/redpandadata/redpanda:v26.2.2");

  @Override
  Map<String, Object> settings() {
    return KafkaFixture.settings(BROKER.getBootstrapServers());
  }
}
