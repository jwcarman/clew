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
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/** The labyrinth itself: eight rooms, fixed in code, and a map of them as a PNG. */
@Component
public class Labyrinth {

  /** One room: its id, its name and the ids of the rooms its exits lead to. */
  public record Room(
      @Schema(description = "The room's id, such as hall-of-echoes") String id,
      @Schema(description = "The room's name") String name,
      @Schema(description = "The ids of the rooms its exits lead to") List<String> exits) {}

  /** What the map view draws: every room, and the one to highlight, if any. */
  public record MapView(
      @Schema(description = "Every room of the labyrinth") List<Room> rooms,
      @Schema(description = "The id of the room to highlight, or null for none") String current) {}

  private static final String ENTRANCE = "entrance";
  private static final String HALL_OF_ECHOES = "hall-of-echoes";
  private static final String GALLERY_OF_MASKS = "gallery-of-masks";
  private static final String SUNKEN_STAIR = "sunken-stair";
  private static final String WELL_OF_STARS = "well-of-stars";
  private static final String BRONZE_DOOR = "bronze-door";
  private static final String BULL_COURT = "bull-court";
  private static final String MINOTAURS_DEN = "minotaurs-den";

  private static final List<Room> ROOMS =
      List.of(
          new Room(ENTRANCE, "Entrance", List.of(HALL_OF_ECHOES)),
          new Room(
              HALL_OF_ECHOES, "Hall of Echoes", List.of(ENTRANCE, GALLERY_OF_MASKS, SUNKEN_STAIR)),
          new Room(GALLERY_OF_MASKS, "Gallery of Masks", List.of(HALL_OF_ECHOES, BRONZE_DOOR)),
          new Room(SUNKEN_STAIR, "Sunken Stair", List.of(HALL_OF_ECHOES, WELL_OF_STARS)),
          new Room(WELL_OF_STARS, "Well of Stars", List.of(SUNKEN_STAIR, BRONZE_DOOR)),
          new Room(
              BRONZE_DOOR, "Bronze Door", List.of(GALLERY_OF_MASKS, WELL_OF_STARS, BULL_COURT)),
          new Room(BULL_COURT, "Bull Court", List.of(BRONZE_DOOR, MINOTAURS_DEN)),
          new Room(MINOTAURS_DEN, "Minotaur's Den", List.of(BULL_COURT)));

  private final String mapImage = readMapImage();

  public List<Room> rooms() {
    return ROOMS;
  }

  public Optional<Room> find(String id) {
    return ROOMS.stream().filter(room -> room.id().equals(id)).findFirst();
  }

  /** The whole labyrinth for the map view, with no room highlighted. */
  public MapView view() {
    return new MapView(ROOMS, null);
  }

  /** The whole labyrinth for the map view, with {@code room} highlighted. */
  public MapView view(Room room) {
    return new MapView(ROOMS, room.id());
  }

  /**
   * One sentence about {@code room} and its exits, such as {@code The Sunken Stair has exits to
   * hall-of-echoes and well-of-stars.}
   */
  public String describe(Room room) {
    List<String> exits = room.exits();
    String listed =
        exits.size() == 1
            ? "an exit to " + exits.getFirst()
            : "exits to "
                + String.join(", ", exits.subList(0, exits.size() - 1))
                + " and "
                + exits.getLast();
    return "The %s has %s.".formatted(room.name(), listed);
  }

  /** The ids of the rooms whose id starts with {@code prefix}, for completion. */
  public List<String> idsStartingWith(String prefix) {
    return ROOMS.stream().map(Room::id).filter(id -> id.startsWith(prefix)).toList();
  }

  /** The map of the labyrinth, a PNG in base64. */
  public String mapImage() {
    return mapImage;
  }

  private static String readMapImage() {
    try {
      byte[] png = new ClassPathResource("labyrinth/map.png").getContentAsByteArray();
      return Base64.getEncoder().encodeToString(png);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
