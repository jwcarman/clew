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

import io.nats.client.Connection;
import io.nats.client.JetStreamApiException;
import io.nats.client.Nats;
import io.nats.client.Options;
import io.nats.client.api.StreamConfiguration;
import java.io.IOException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/** The nats profile's connection, which clew keeps the events through. */
@Configuration(proxyBeanMethods = false)
@Profile("nats")
class NatsConfig {

  /**
   * Connects, and creates the stream of {@code incident_opened}: clew never creates one. Creating a
   * stream that is there already, with the same settings, changes nothing.
   */
  @Bean
  Connection natsConnection(@Value("${demo.nats.url}") String url)
      throws IOException, InterruptedException, JetStreamApiException {
    // By default the client gives up for good when NATS is away for about two minutes.
    Connection connection =
        Nats.connect(new Options.Builder().server(url).maxReconnects(-1).build());
    connection
        .jetStreamManagement()
        .addStream(
            StreamConfiguration.builder()
                .name("incident-opened")
                .subjects("clew.events.incident_opened")
                .allowDirect(true)
                .build());
    return connection;
  }
}
