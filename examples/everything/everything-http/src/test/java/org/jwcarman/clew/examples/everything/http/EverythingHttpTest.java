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

package org.jwcarman.clew.examples.everything.http;

import static org.springframework.boot.test.context.SpringBootTest.WebEnvironment.RANDOM_PORT;

import java.net.URI;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.examples.support.TestKeys;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Runs {@link EverythingHttpScenarios} against the app on the JVM. Output validation is on, so a
 * structured result that strays from its output schema fails here.
 */
@SpringBootTest(
    webEnvironment = RANDOM_PORT,
    properties = {
      "spring.main.banner-mode=off",
      "logging.level.root=WARN",
      "clew.tools.validate-output=true"
    })
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EverythingHttpTest {

  @LocalServerPort private int port;

  private EverythingHttpScenarios scenarios;

  @DynamicPropertySource
  static void replayKey(DynamicPropertyRegistry registry) {
    registry.add(TestKeys.REPLAY_KEY_PROPERTY, () -> TestKeys.REPLAY_KEY);
  }

  @BeforeEach
  void connect() {
    scenarios = new EverythingHttpScenarios(URI.create("http://localhost:" + port));
  }

  @Nested
  class ToolsList {

    @Test
    void tools_list_names_all_six_tools_with_input_schemas() {
      scenarios.toolsListNamesAllSixToolsWithInputSchemas();
    }
  }

  @Nested
  class MeasureThread {

    @Test
    void measure_thread_measures_the_corridors() {
      scenarios.measureThreadMeasuresTheCorridors();
    }

    @Test
    void measure_thread_rejects_zero_with_a_tool_error_naming_the_limit() {
      scenarios.measureThreadRejectsZeroWithAToolErrorNamingTheLimit();
    }
  }

  @Nested
  class DescribeRoom {

    @Test
    void describe_room_returns_structured_content_matching_its_output_schema() {
      scenarios.describeRoomReturnsStructuredContentMatchingItsOutputSchema();
    }

    @Test
    void describe_room_with_an_unknown_room_is_a_tool_error() {
      scenarios.describeRoomWithAnUnknownRoomIsAToolError();
    }
  }

  @Nested
  class ShowMap {

    @Test
    void show_map_returns_text_and_an_image() {
      scenarios.showMapReturnsTextAndAnImage();
    }
  }

  @Nested
  class PullTheThread {

    @Test
    void pull_the_thread_returns_is_error_with_its_message() {
      scenarios.pullTheThreadReturnsIsErrorWithItsMessage();
    }
  }

  @Nested
  class WalkTheLabyrinth {

    @Test
    void walk_the_labyrinth_returns_a_task_that_completes_with_one_step_per_corridor() {
      scenarios.walkTheLabyrinthReturnsATaskThatCompletesWithOneStepPerCorridor();
    }

    @Test
    void walk_the_labyrinth_can_be_cancelled() {
      scenarios.walkTheLabyrinthCanBeCancelled();
    }

    @Test
    void an_unknown_task_id_gets_a_clean_error() {
      scenarios.anUnknownTaskIdGetsACleanError();
    }
  }

  @Nested
  class PlanExpedition {

    @Test
    void plan_expedition_asks_with_a_form_then_answers_on_retry() {
      scenarios.planExpeditionAsksWithAFormThenAnswersOnRetry();
    }

    @Test
    void plan_expedition_refuses_a_room_outside_its_choices() {
      scenarios.planExpeditionRefusesARoomOutsideItsChoices();
    }

    @Test
    void declining_the_plan_expedition_form_is_a_tool_error_the_model_sees() {
      scenarios.decliningThePlanExpeditionFormIsAToolErrorTheModelSees();
    }
  }

  @Nested
  class MapResource {

    @Test
    void the_map_resource_lists_every_room() {
      scenarios.theMapResourceListsEveryRoom();
    }
  }

  @Nested
  class RoomTemplate {

    @Test
    void the_room_template_reads_one_room() {
      scenarios.theRoomTemplateReadsOneRoom();
    }

    @Test
    void the_room_template_for_an_unknown_room_is_not_found() {
      scenarios.theRoomTemplateForAnUnknownRoomIsNotFound();
    }

    @Test
    void the_room_template_completes_room_names_by_prefix() {
      scenarios.theRoomTemplateCompletesRoomNamesByPrefix();
    }
  }

  @Nested
  class EscapePlan {

    @Test
    void escape_plan_completes_room_names_by_prefix() {
      scenarios.escapePlanCompletesRoomNamesByPrefix();
    }

    @Test
    void escape_plan_renders_with_and_without_its_optional_argument() {
      scenarios.escapePlanRendersWithAndWithoutItsOptionalArgument();
    }

    @Test
    void escape_plan_for_an_unknown_room_is_invalid_params() {
      scenarios.escapePlanForAnUnknownRoomIsInvalidParams();
    }
  }
}
