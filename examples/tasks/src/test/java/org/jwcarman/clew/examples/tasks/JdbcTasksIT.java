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

package org.jwcarman.clew.examples.tasks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.boot.test.context.SpringBootTest.WebEnvironment.RANDOM_PORT;

import java.net.URI;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.examples.support.McpResponse;
import org.jwcarman.clew.examples.support.McpTestClient;
import org.jwcarman.clew.examples.support.TestKeys;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** The jdbc profile against a real PostgreSQL in a container. */
@ActiveProfiles("jdbc")
@SpringBootTest(
    webEnvironment = RANDOM_PORT,
    properties = {"spring.main.banner-mode=off", "logging.level.root=WARN"})
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class JdbcTasksIT {

  /** The Spring context owns the container: it stops it after it closes the connections. */
  @TestConfiguration(proxyBeanMethods = false)
  static class Containers {

    @Bean
    @ServiceConnection
    PostgreSQLContainer postgres() {
      return new PostgreSQLContainer("postgres:17");
    }
  }

  @LocalServerPort private int port;

  @Autowired private JdbcTemplate jdbc;

  @Autowired private PostgreSQLContainer container;

  @DynamicPropertySource
  static void replayKey(DynamicPropertyRegistry registry) {
    registry.add(TestKeys.ENCRYPTION_KEY_PROPERTY, () -> TestKeys.ENCRYPTION_KEY);
  }

  @Test
  void the_store_is_jdbc() {
    String taskId = taskId(TaskScenarios.survey(client(port)));

    assertThat(
            jdbc.queryForObject(
                "select count(*) from clew_task where task_id = ?", Integer.class, taskId))
        .isEqualTo(1);
  }

  @Test
  void a_second_app_on_the_same_store_reads_a_finished_task() {
    String taskId = taskId(TaskScenarios.survey(client(port)));
    assertThat(client(port).awaitTask(taskId).path("status").asString()).isEqualTo("completed");

    try (ConfigurableApplicationContext second =
        new SpringApplicationBuilder(TrailheadTasksApp.class)
            .profiles("jdbc")
            .properties(
                "server.port=0",
                "spring.main.banner-mode=off",
                "logging.level.root=WARN",
                TestKeys.ENCRYPTION_KEY_PROPERTY + "=" + TestKeys.ENCRYPTION_KEY,
                "spring.datasource.url=" + container.getJdbcUrl(),
                "spring.datasource.username=" + container.getUsername(),
                "spring.datasource.password=" + container.getPassword())
            .run()) {
      int secondPort =
          second.getEnvironment().getRequiredProperty("local.server.port", Integer.class);

      assertThat(client(secondPort).awaitTask(taskId).path("status").asString())
          .isEqualTo("completed");
    }
  }

  private static String taskId(McpResponse reply) {
    return reply.result().path("taskId").asString();
  }

  private static McpTestClient client(int port) {
    return new McpTestClient(URI.create("http://localhost:" + port + "/mcp"));
  }

  @Nested
  class Scenarios {

    private McpTestClient client;

    @BeforeEach
    void connect() {
      client = client(port);
    }

    @Test
    void survey_is_accepted_as_a_task() {
      TaskScenarios.assertSurveyIsAcceptedAsATask(client);
    }

    @Test
    void survey_completes_with_a_report() {
      TaskScenarios.assertSurveyCompletesWithAReport(client);
    }

    @Test
    void survey_over_the_limit_is_a_tool_error() {
      TaskScenarios.assertSurveyOverTheLimitIsAToolError(client);
    }

    @Test
    void trail_status_answers_synchronously() {
      TaskScenarios.assertTrailStatusAnswersSynchronously(client);
    }
  }
}
