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
package org.jwcarman.clew.event.nats;

import static org.awaitility.Awaitility.await;

import io.nats.client.Connection;
import io.nats.client.JetStreamOptions;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.jwcarman.clew.engine.event.EventStore;
import org.jwcarman.clew.event.tck.EventStoreContract;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** The contract on one NATS server, in a container on this machine, whose clock it shares. */
@Testcontainers
class NatsEventStoreContractIT extends EventStoreContract {

  @Container private static final GenericContainer<?> NATS = NatsFixture.container("2.15.4");

  private static Connection connection;
  private static NatsEventStore store;

  /** On a connection of its own, as on another node. */
  private static Connection otherConnection;

  private static NatsEventStore otherNode;

  @BeforeAll
  static void connect() throws IOException, InterruptedException {
    connection = NatsFixture.connect(NATS);
    store = new NatsEventStore(connection, JetStreamOptions.defaultOptions(), NatsFixture.PREFIX);
    otherConnection = NatsFixture.connect(NATS);
    otherNode =
        new NatsEventStore(otherConnection, JetStreamOptions.defaultOptions(), NatsFixture.PREFIX);
  }

  @AfterAll
  static void disconnect() throws InterruptedException {
    connection.close();
    otherConnection.close();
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
  protected String eventLog() {
    String name = super.eventLog();
    NatsFixture.create(connection, NatsFixture.stream(name).build());
    return name;
  }

  @Override
  protected void advance(Duration duration) {
    Instant until = Instant.now().plus(duration);
    await()
        .pollDelay(Duration.ZERO)
        .pollInterval(duration)
        .until(() -> Instant.now().isAfter(until));
  }
}
