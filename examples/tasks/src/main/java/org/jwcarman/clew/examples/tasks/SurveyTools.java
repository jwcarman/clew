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

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Positive;
import java.util.ArrayList;
import java.util.List;
import org.jwcarman.clew.api.ClewContext;
import org.jwcarman.clew.api.ClewTask;
import org.jwcarman.clew.api.ClewTool;
import org.jwcarman.clew.api.Hint;
import org.jwcarman.clew.api.Progress;
import org.springframework.stereotype.Component;

/** A trail survey that takes a while, and a status lookup that does not. */
@Component
public class SurveyTools {

  /** What a survey found: one note for each checkpoint. */
  public record SurveyReport(String trailId, int checkpoints, List<String> notes) {}

  /**
   * {@code @ClewTask} turns the call into a task: the client gets a task id at once and polls for
   * the report. Each {@code ctx.step} runs once and is journaled in the task store, so a survey
   * that is replayed, on another node or after a restart, skips the checkpoints already done.
   */
  @ClewTask
  @ClewTool(name = "survey_trail", description = "Surveys a trail checkpoint by checkpoint")
  public SurveyReport surveyTrail(
      @Schema(description = "A trail id, such as fernhollow-loop") String trailId,
      @Schema(description = "How many checkpoints to walk, 1 to 10") @Positive @Max(10)
          int checkpoints,
      ClewContext ctx) {
    List<String> notes = new ArrayList<>();
    for (int n = 1; n <= checkpoints; n++) {
      int checkpoint = n;
      notes.add(ctx.step("checkpoint-" + n, String.class, () -> walk(trailId, checkpoint)));
      ctx.progress(Progress.of(n).withTotal(checkpoints).withMessage("Checkpoint " + n));
    }
    return new SurveyReport(trailId, checkpoints, notes);
  }

  /** An ordinary tool next to the task tool: it answers in the same request. */
  @ClewTool(
      name = "trail_status",
      description = "Reports the condition of a trail",
      readOnly = Hint.TRUE)
  public String trailStatus(@Schema(description = "A trail id") String trailId) {
    return "%s is open".formatted(trailId);
  }

  private static String walk(String trailId, int checkpoint) {
    return "%s, checkpoint %d: trail clear".formatted(trailId, checkpoint);
  }
}
