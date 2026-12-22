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
package org.jwcarman.clew.examples.observability;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Positive;
import java.util.ArrayList;
import java.util.List;
import org.jwcarman.clew.api.error.ClewProtocolException;
import org.jwcarman.clew.api.error.ProtocolError;
import org.jwcarman.clew.api.tool.ClewTask;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.ClewToolContext;
import org.jwcarman.clew.examples.observability.Trails.Trail;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** A survey that runs as an MCP task: its rounds and steps are spans and meters of their own. */
@Component
public class SurveyTools {

  private static final Logger LOG = LoggerFactory.getLogger(SurveyTools.class);

  /** What a survey found: one note for each checkpoint. */
  public record SurveyReport(String trailId, List<String> notes) {}

  /**
   * Each round of the task is a root span, {@code clew.task.round survey_trail}, and each
   * checkpoint a {@code clew.step checkpoint-n} span under it. A survey of an unknown trail fails
   * at its first checkpoint with a JSON-RPC error, which fails the task: the round ends {@code
   * clew.task.outcome=failed}. (A {@code ClewToolException} would complete it with an {@code
   * isError} result instead.)
   */
  @ClewTask
  @ClewTool(description = "Surveys a trail checkpoint by checkpoint")
  public SurveyReport surveyTrail(
      @Schema(description = "A trail id, such as heron-marsh") String trailId,
      @Schema(description = "How many checkpoints to walk, 1 to 10") @Positive @Max(10)
          int checkpoints,
      ClewToolContext ctx) {
    List<String> notes = new ArrayList<>();
    for (int n = 1; n <= checkpoints; n++) {
      int checkpoint = n;
      notes.add(ctx.step("checkpoint-" + n, String.class, () -> walk(trailId, checkpoint)));
    }
    return new SurveyReport(trailId, notes);
  }

  private static String walk(String trailId, int checkpoint) {
    Trail trail =
        Trails.find(trailId)
            .orElseThrow(
                () -> new ClewProtocolException(ProtocolError.invalidParams("Unknown trail")));
    LOG.info("Checkpoint {} of {} walked", checkpoint, trail.id());
    return "%s, checkpoint %d: trail clear".formatted(trail.name(), checkpoint);
  }
}
