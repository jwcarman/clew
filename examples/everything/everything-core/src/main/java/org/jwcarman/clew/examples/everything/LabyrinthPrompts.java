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
import java.util.Optional;
import org.jwcarman.clew.api.error.ClewProtocolException;
import org.jwcarman.clew.api.error.ProtocolError;
import org.jwcarman.clew.api.prompt.ClewPrompt;
import org.jwcarman.clew.examples.everything.Labyrinth.Room;
import org.springframework.stereotype.Component;

/** The labyrinth's prompt. */
@Component
public class LabyrinthPrompts {

  private final Labyrinth labyrinth;

  public LabyrinthPrompts(Labyrinth labyrinth) {
    this.labyrinth = labyrinth;
  }

  /** Prompt arguments: {@code room} is required and completed, {@code companion} is optional. */
  @ClewPrompt(description = "Asks for a plan to escape the labyrinth from one room")
  public String escapePlan(
      @Schema(description = "The room you are lost in, as listed in labyrinth://map") String room,
      @Schema(description = "Who is with you; defaults to Theseus") Optional<String> companion) {
    Room lost =
        labyrinth
            .find(room)
            .orElseThrow(
                () -> new ClewProtocolException(ProtocolError.invalidParams("Unknown room")));
    return ("I am lost in the %s with %s. "
            + "Plan our escape: follow Ariadne's thread back to the entrance.")
        .formatted(lost.name(), companion.orElse("Theseus"));
  }
}
