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

import io.nats.client.Connection;
import io.nats.client.JetStreamApiException;
import io.nats.client.Nats;
import io.nats.client.api.StreamConfiguration;
import java.io.IOException;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

/** A NATS server in a container, and what the tests need to use it. */
final class NatsFixture {

  static final String PREFIX = "clew.events.";

  private static final int PORT = 4222;

  private NatsFixture() {}

  /** A NATS server with JetStream; the test class declares it {@code static @Container}. */
  static GenericContainer<?> container(String version) {
    return new GenericContainer<>("nats:" + version)
        .withCommand("-js")
        .withExposedPorts(PORT)
        .waitingFor(Wait.forLogMessage(".*Server is ready.*", 1));
  }

  static String url(GenericContainer<?> nats) {
    return "nats://" + nats.getHost() + ":" + nats.getMappedPort(PORT);
  }

  static Connection connect(GenericContainer<?> nats) throws IOException, InterruptedException {
    return Nats.connect(url(nats));
  }

  /** A stream as an application should configure it. */
  static StreamConfiguration.Builder stream(String event) {
    return StreamConfiguration.builder()
        .name(streamName(event))
        .subjects(PREFIX + event)
        .allowDirect(true);
  }

  static String streamName(String event) {
    return "stream-of-" + event.replace('.', '-');
  }

  static void create(Connection connection, StreamConfiguration stream) {
    try {
      connection.jetStreamManagement().addStream(stream);
    } catch (IOException | JetStreamApiException e) {
      throw new IllegalStateException(e);
    }
  }
}
