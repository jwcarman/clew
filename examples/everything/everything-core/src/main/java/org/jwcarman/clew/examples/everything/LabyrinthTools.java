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
import jakarta.validation.constraints.Positive;
import org.jwcarman.clew.api.ClewTool;
import org.jwcarman.clew.api.ClewToolException;
import org.jwcarman.clew.api.Hint;
import org.jwcarman.clew.api.ToolError;
import org.jwcarman.clew.examples.everything.Labyrinth.Room;
import org.jwcarman.clew.model.content.ImageContent;
import org.jwcarman.clew.model.content.TextContent;
import org.jwcarman.clew.model.tool.CallToolResult;
import org.springframework.stereotype.Component;

/** The labyrinth's quick tools: each answers at once. */
@Component
public class LabyrinthTools {

  /** Where the thread snagged, sent with the error for the model to act on. */
  public record Snag(String room, String freeWith) {}

  private static final int METRES_PER_CORRIDOR = 30;

  private final Labyrinth labyrinth;

  public LabyrinthTools(Labyrinth labyrinth) {
    this.labyrinth = labyrinth;
  }

  /** Typed arguments: the input schema, its bounds included, is generated from the signature. */
  @ClewTool(description = "Measures how much thread a walk of some corridors takes")
  public String measureThread(
      @Schema(description = "How many corridors to walk, 1 to 100") @Positive @Max(100)
          int corridors) {
    return "%d corridors take %d metres of thread."
        .formatted(corridors, corridors * METRES_PER_CORRIDOR);
  }

  /** Structured output: a record result is sent as structuredContent, with an output schema. */
  @ClewTool(description = "Describes a room and its exits", readOnly = Hint.TRUE)
  public Room describeRoom(
      @Schema(description = "A room id, as listed in labyrinth://map") String room) {
    return labyrinth
        .find(room)
        .orElseThrow(
            () -> new ClewToolException("No such room. Read labyrinth://map for the ids."));
  }

  /** Mixed content: one result carries a text block and an image. */
  @ClewTool(description = "Shows the map of the labyrinth", readOnly = Hint.TRUE)
  public CallToolResult showMap() {
    return CallToolResult.of(
        TextContent.of("The labyrinth, with Ariadne's thread in red."),
        ImageContent.of(labyrinth.mapImage(), "image/png"));
  }

  /** A tool error the model can act on: a message, a code and details it can read. */
  @ClewTool(description = "Pulls Ariadne's thread to find the way out")
  public void pullTheThread() {
    throw new ClewToolException(
        ToolError.of("The thread snagged in the Hall of Echoes. Free it with walk_the_labyrinth.")
            .withCode("THREAD_SNAGGED")
            .withDetails(new Snag("hall-of-echoes", "walk_the_labyrinth")));
  }
}
