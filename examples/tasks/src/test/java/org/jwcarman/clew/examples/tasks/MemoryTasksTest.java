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
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.examples.support.McpTestClient;
import org.jwcarman.clew.examples.support.TestKeys;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** The default profile: tasks live in memory, so nothing outside the JVM is needed. */
@SpringBootTest(
    webEnvironment = RANDOM_PORT,
    properties = {"spring.main.banner-mode=off", "logging.level.root=WARN"})
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class MemoryTasksTest {

  @LocalServerPort private int port;

  @Autowired private Environment environment;

  @Autowired private ApplicationContext context;

  @DynamicPropertySource
  static void replayKey(DynamicPropertyRegistry registry) {
    registry.add(TestKeys.ENCRYPTION_KEY_PROPERTY, () -> TestKeys.ENCRYPTION_KEY);
  }

  @Test
  void default_profile_runs_on_the_memory_store() {
    // Both store modules are on the classpath: memory is chosen by name, and neither a database
    // nor a Redis client is set up.
    assertThat(environment.getProperty("clew.tasks.store")).isEqualTo("memory");
    assertThat(context.getBeanNamesForType(DataSource.class)).isEmpty();
    assertThat(context.getBeanNamesForType(RedisConnectionFactory.class)).isEmpty();
  }

  @Nested
  class Scenarios {

    private McpTestClient client;

    @BeforeEach
    void connect() {
      client = new McpTestClient(URI.create("http://localhost:" + port + "/mcp"));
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
