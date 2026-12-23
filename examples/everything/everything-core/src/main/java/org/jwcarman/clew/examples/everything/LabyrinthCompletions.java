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

import java.util.List;
import org.jwcarman.clew.api.completion.ClewCompletion;
import org.springframework.stereotype.Component;

/** Completion of room ids, for the room template and the escape plan prompt. */
@Component
public class LabyrinthCompletions {

  private final Labyrinth labyrinth;

  public LabyrinthCompletions(Labyrinth labyrinth) {
    this.labyrinth = labyrinth;
  }

  /** Completion of a resource template variable: the room ids that start with what was typed. */
  @ClewCompletion(resourceTemplate = "labyrinth://rooms/{room}", argument = "room")
  public List<String> templateRooms(String room) {
    return labyrinth.idsStartingWith(room);
  }

  /** Completion of a prompt argument: the room ids that start with what was typed. */
  @ClewCompletion(prompt = "escape_plan", argument = "room")
  public List<String> promptRooms(String room) {
    return labyrinth.idsStartingWith(room);
  }
}
