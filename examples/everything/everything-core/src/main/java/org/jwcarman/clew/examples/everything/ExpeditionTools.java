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

package org.jwcarman.clew.examples.everything;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.LockSupport;
import org.jwcarman.clew.api.Progress;
import org.jwcarman.clew.api.tool.ClewTask;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.ClewToolContext;
import org.jwcarman.clew.examples.everything.Labyrinth.Room;
import org.springframework.stereotype.Component;

/** The labyrinth's longer tools: a walk that runs as a task, and an expedition that asks. */
@Component
public class ExpeditionTools {

  /** A finished walk: one note for each corridor. */
  public record Walk(List<String> notes) {}

  /** The form {@code plan_expedition} asks the user to fill in. */
  public record Expedition(
      @Schema(title = "Starting room", description = "Where to tie the thread") String startRoom,
      @Schema(title = "Torches", description = "How many torches to carry, 1 to 6") @Min(1) @Max(6)
          int torches) {}

  /** How long one corridor takes to walk. */
  private static final Duration CORRIDOR = Duration.ofMillis(250);

  private final Labyrinth labyrinth;

  public ExpeditionTools(Labyrinth labyrinth) {
    this.labyrinth = labyrinth;
  }

  /** A task: one journaled step and one progress report per corridor, until it is cancelled. */
  @ClewTask
  @ClewTool(description = "Walks the labyrinth corridor by corridor, as a task")
  public Walk walkTheLabyrinth(
      @Schema(description = "How many corridors to walk, 1 to 20") @Positive @Max(20) int corridors,
      ClewToolContext ctx) {
    List<String> notes = new ArrayList<>();
    // After tasks/cancel, isCancelled() is true: the loop exits and the task ends cancelled.
    for (int n = 1; n <= corridors && !ctx.isCancelled(); n++) {
      int corridor = n;
      notes.add(ctx.step("corridor-" + n, String.class, () -> walk(corridor)));
      ctx.progress(Progress.of(n).withTotal(corridors).withMessage("Corridor " + n));
    }
    return new Walk(notes);
  }

  /** Elicitation: a form from a record, with its room choices and a default set at run time. */
  @ClewTool(description = "Plans an expedition into the labyrinth, asking the user how")
  public String planExpedition(ClewToolContext ctx) {
    Expedition expedition =
        ctx.elicit(
                "expedition",
                "How will you enter the labyrinth?",
                Expedition.class,
                form ->
                    form.choose("startRoom", labyrinth.rooms(), Room::id, Room::name)
                        .defaultValue("torches", 2))
            .orElseThrow();
    // clew rejects an answer outside the offered rooms, so the room is always found.
    String room = labyrinth.find(expedition.startRoom()).orElseThrow().name();
    return "The thread is tied at the %s, and you carry %d torches."
        .formatted(room, expedition.torches());
  }

  private static String walk(int corridor) {
    // Stands in for the time a corridor takes.
    LockSupport.parkNanos(CORRIDOR.toNanos());
    return "Corridor %d: the thread runs on".formatted(corridor);
  }
}
