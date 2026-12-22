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
import java.util.stream.Collectors;
import org.jwcarman.clew.api.resource.ClewResource;
import org.jwcarman.clew.api.resource.ClewResourceTemplate;
import org.jwcarman.clew.examples.everything.Labyrinth.Room;
import org.springframework.stereotype.Component;

/** The labyrinth as resources: the whole map, and one room at a time. */
@Component
public class LabyrinthResources {

  private final Labyrinth labyrinth;

  public LabyrinthResources(Labyrinth labyrinth) {
    this.labyrinth = labyrinth;
  }

  /** A static resource: one fixed URI. */
  @ClewResource(
      uri = "labyrinth://map",
      name = "map",
      description = "Every room of the labyrinth, with its id and exits",
      mimeType = "text/markdown")
  public String map() {
    return labyrinth.rooms().stream()
        .map(room ->
            "- %s (`%s`): exits to %s"
                .formatted(room.name(), room.id(), String.join(", ", room.exits())))
        .collect(Collectors.joining("\n", "# The labyrinth\n\n", "\n"));
  }

  /** A resource template: {@code {room}} is passed in; an unknown room is "Resource not found". */
  @ClewResourceTemplate(
      uriTemplate = "labyrinth://rooms/{room}",
      description = "One room of the labyrinth and its exits",
      mimeType = "text/markdown")
  public String room(@Schema(description = "A room id, as listed in labyrinth://map") String room) {
    return labyrinth.find(room).map(LabyrinthResources::describe).orElse(null);
  }

  private static String describe(Room room) {
    return """
    # %s

    Exits: %s
    """
        .formatted(room.name(), String.join(", ", room.exits()));
  }
}
