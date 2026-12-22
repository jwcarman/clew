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

import static org.springframework.boot.test.context.SpringBootTest.WebEnvironment.RANDOM_PORT;

import java.net.URI;
import org.jwcarman.clew.examples.support.TestKeys;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** The jdbc profile: events and the outbox in PostgreSQL, in a Testcontainers container. */
@SpringBootTest(
    webEnvironment = RANDOM_PORT,
    properties = {"spring.main.banner-mode=off", "logging.level.root=WARN"})
@ActiveProfiles("jdbc")
class JdbcEventsIT extends EventsScenarios {

  @TestConfiguration(proxyBeanMethods = false)
  static class Postgres {

    @Bean
    @ServiceConnection
    PostgreSQLContainer postgres() {
      return new PostgreSQLContainer("postgres:17-alpine");
    }
  }

  @LocalServerPort private int port;

  @DynamicPropertySource
  static void replayKey(DynamicPropertyRegistry registry) {
    registry.add(TestKeys.ENCRYPTION_KEY_PROPERTY, () -> TestKeys.ENCRYPTION_KEY);
  }

  @Override
  protected URI mcpUri() {
    return URI.create("http://localhost:" + port + "/mcp");
  }
}
