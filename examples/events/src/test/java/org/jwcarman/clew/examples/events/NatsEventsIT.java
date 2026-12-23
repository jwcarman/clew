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
package org.jwcarman.clew.examples.events;

import org.junit.jupiter.api.AfterAll;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;

/** The nats profile: events in a JetStream stream, in a Testcontainers container. */
@ActiveProfiles("nats")
class NatsEventsIT extends RunningAppScenarios {

  private static final GenericContainer<?> NATS =
      new GenericContainer<>("nats:2.15.4").withCommand("-js").withExposedPorts(4222);

  /** Starts the server before the app, which creates the stream itself. */
  @DynamicPropertySource
  static void nats(DynamicPropertyRegistry registry) {
    NATS.start();
    registry.add(
        "demo.nats.url", () -> "nats://" + NATS.getHost() + ":" + NATS.getMappedPort(4222));
  }

  @AfterAll
  static void stopNats() {
    NATS.stop();
  }
}
