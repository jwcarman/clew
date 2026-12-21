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
import org.jwcarman.clew.api.AppVisibility;
import org.jwcarman.clew.api.ClewApp;
import org.jwcarman.clew.api.ClewTool;
import org.jwcarman.clew.api.ClewToolException;
import org.jwcarman.clew.api.Hint;
import org.jwcarman.clew.api.ToolResult;
import org.jwcarman.clew.examples.everything.Labyrinth.MapView;
import org.jwcarman.clew.examples.everything.Labyrinth.Room;
import org.jwcarman.clew.model.content.ImageContent;
import org.jwcarman.clew.model.content.TextContent;
import org.jwcarman.clew.model.tool.CallToolResult;
import org.springframework.stereotype.Component;

/**
 * The tools that draw the labyrinth's map view, an MCP App. The class-level {@code @ClewApp} links
 * every tool here to {@code ui://labyrinth/map}, which clew serves from {@code
 * ui/labyrinth/map.html} on the classpath. Each result goes to every client alike: its text is for
 * the model, its structured content for the view, and a client that shows no views reads the text.
 */
@Component
@ClewApp("ui://labyrinth/map")
public class LabyrinthMapTools {

  private static final String ROOM_ID = "A room id, as listed in labyrinth://map";

  private final Labyrinth labyrinth;

  public LabyrinthMapTools(Labyrinth labyrinth) {
    this.labyrinth = labyrinth;
  }

  /** A typed result for a view: the model reads one sentence, the view draws the room. */
  @ClewTool(description = "Describes a room and its exits", readOnly = Hint.TRUE)
  public ToolResult<MapView> describeRoom(@Schema(description = ROOM_ID) String room) {
    return highlighted(room);
  }

  /**
   * A built result, passed through as it is: text and an image for the model, which a client
   * without views shows, and the rooms as structured content for the view. It has no output schema.
   */
  @ClewTool(description = "Shows the map of the labyrinth", readOnly = Hint.TRUE)
  public CallToolResult showMap() {
    return CallToolResult.of(
            TextContent.of("The labyrinth has %d rooms.".formatted(labyrinth.rooms().size())),
            ImageContent.of(labyrinth.mapImage(), "image/png"))
        .withStructuredContent(labyrinth.view());
  }

  /** An app-only tool: the view calls it when a room is clicked, and the model never sees it. */
  @ClewTool(description = "Enters a room on the map, highlighting it", readOnly = Hint.TRUE)
  @ClewApp(value = "ui://labyrinth/map", visibility = AppVisibility.APP)
  public ToolResult<MapView> enterRoom(@Schema(description = ROOM_ID) String room) {
    return highlighted(room);
  }

  private ToolResult<MapView> highlighted(String id) {
    Room room =
        labyrinth
            .find(id)
            .orElseThrow(
                () -> new ClewToolException("No such room. Read labyrinth://map for the ids."));
    return ToolResult.of(labyrinth.view(room)).withText(labyrinth.describe(room));
  }
}
