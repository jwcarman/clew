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
import java.util.List;
import java.util.stream.Collectors;
import org.jwcarman.clew.api.app.AppVisibility;
import org.jwcarman.clew.api.app.ClewApp;
import org.jwcarman.clew.api.error.ClewToolException;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.Hint;
import org.jwcarman.clew.api.tool.ToolResult;
import org.jwcarman.clew.examples.everything.Labyrinth.MapView;
import org.jwcarman.clew.examples.everything.Labyrinth.Room;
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

  private static final String ROOM_DESCRIPTION = "A room id, as listed in labyrinth://map";

  /** The rooms Ariadne's thread passes through, in order, from the entrance to a room. */
  public record ThreadPath(
      @Schema(description = "Room ids from the entrance to the room, both included")
          List<String> rooms) {}

  private final Labyrinth labyrinth;

  public LabyrinthMapTools(Labyrinth labyrinth) {
    this.labyrinth = labyrinth;
  }

  /**
   * A typed result for a view, linked with the default visibility, so the model calls it and the
   * view reuses it when a room is clicked: the model reads one sentence, the view draws the room.
   */
  @ClewTool(description = "Describes a room and its exits", readOnly = Hint.TRUE)
  public ToolResult<MapView> describeRoom(@Schema(description = ROOM_DESCRIPTION) String room) {
    Room found = room(room);
    return ToolResult.of(labyrinth.view(found)).withText(labyrinth.describe(found));
  }

  /**
   * A typed result: its text, a map of every room and its exits, is for the model and for hosts
   * that show no views; its structured content, the rooms with the entrance highlighted, is for the
   * view.
   */
  @ClewTool(description = "Shows the map of the labyrinth", readOnly = Hint.TRUE)
  public ToolResult<MapView> showMap() {
    Room entrance = labyrinth.entrance();
    return ToolResult.of(labyrinth.view(entrance)).withText(labyrinth.textMap(entrance));
  }

  /**
   * An app-only tool: the view calls it to animate the thread, and hosts keep it from the model,
   * which has no use for drawing data (describe_room's text already gives it the exits). Its text
   * still says where the thread runs, as every tool result should.
   */
  @ClewTool(
      description =
          "Unwinds Ariadne's thread from the Entrance to a room, as the corridors to draw",
      readOnly = Hint.TRUE)
  @ClewApp(value = "ui://labyrinth/map", visibility = AppVisibility.APP)
  public ToolResult<ThreadPath> unwindThread(@Schema(description = ROOM_DESCRIPTION) String room) {
    List<Room> path = labyrinth.path(room(room));
    String text =
        path.size() == 1
            ? "The thread is tied at the %s.".formatted(path.getFirst().name())
            : "The thread runs %s."
                .formatted(path.stream().map(Room::name).collect(Collectors.joining(" → ")));
    return ToolResult.of(new ThreadPath(path.stream().map(Room::id).toList())).withText(text);
  }

  private Room room(String id) {
    return labyrinth
        .find(id)
        .orElseThrow(
            () -> new ClewToolException("No such room. Read labyrinth://map for the ids."));
  }
}
