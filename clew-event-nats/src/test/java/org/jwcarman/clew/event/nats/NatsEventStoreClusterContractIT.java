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
import io.nats.client.JetStreamApiException;
import io.nats.client.JetStreamOptions;
import io.nats.client.Nats;
import io.nats.client.Options;
import io.nats.client.api.StreamConfiguration;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.jwcarman.clew.engine.event.EventStore;
import org.jwcarman.clew.event.tck.EventStoreContract;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * The contract on three servers that each hold every stream, so any of them may answer a read
 * before it has the newest events.
 */
@Testcontainers
class NatsEventStoreClusterContractIT extends EventStoreContract {

  private static final Network NETWORK = Network.newNetwork();

  @Container private static final GenericContainer<?> FIRST = server("n1");
  @Container private static final GenericContainer<?> SECOND = server("n2");
  @Container private static final GenericContainer<?> THIRD = server("n3");

  private static Connection connection;
  private static NatsEventStore store;

  /** On a connection of its own, as on another node. */
  private static Connection otherConnection;

  private static NatsEventStore otherNode;

  private static GenericContainer<?> server(String name) {
    return NatsFixture.container("2.15.4")
        .withNetwork(NETWORK)
        .withNetworkAliases(name)
        .withCommand(
            "-js",
            "--name",
            name,
            "--cluster_name",
            "clew",
            "--cluster",
            "nats://0.0.0.0:6222",
            "--routes",
            "nats://n1:6222,nats://n2:6222,nats://n3:6222");
  }

  private static Connection connect(GenericContainer<?>... servers)
      throws IOException, InterruptedException {
    return Nats.connect(
        new Options.Builder()
            .servers(Stream.of(servers).map(NatsFixture::url).toArray(String[]::new))
            .noRandomize()
            .ignoreDiscoveredServers()
            .build());
  }

  @BeforeAll
  static void connect() throws IOException, InterruptedException {
    connection = connect(FIRST, SECOND, THIRD);
    store = new NatsEventStore(connection, JetStreamOptions.defaultOptions(), NatsFixture.PREFIX);
    otherConnection = connect(THIRD);
    otherNode =
        new NatsEventStore(otherConnection, JetStreamOptions.defaultOptions(), NatsFixture.PREFIX);
    // JetStream is there once the servers have found each other and chosen a leader.
    create(NatsFixture.stream("first").replicas(3).build());
  }

  @AfterAll
  static void disconnect() throws InterruptedException {
    connection.close();
    otherConnection.close();
    NETWORK.close();
  }

  private static void create(StreamConfiguration stream) {
    await()
        .atMost(Duration.ofSeconds(60))
        .ignoreExceptionsMatching(
            e -> e instanceof IOException || e instanceof JetStreamApiException)
        .until(() ->
            connection
                .jetStreamManagement()
                .addStream(stream)
                .getConfiguration()
                .getSubjects()
                .equals(List.copyOf(stream.getSubjects())));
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
    create(NatsFixture.stream(name).replicas(3).build());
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
