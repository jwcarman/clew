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

  private static final List<Room> ROOMS =
      List.of(
          new Room("entrance", "Entrance", List.of("hall-of-echoes")),
          new Room(
              "hall-of-echoes",
              "Hall of Echoes",
              List.of("entrance", "gallery-of-masks", "sunken-stair")),
          new Room(
              "gallery-of-masks", "Gallery of Masks", List.of("hall-of-echoes", "bronze-door")),
          new Room("sunken-stair", "Sunken Stair", List.of("hall-of-echoes", "well-of-stars")),
          new Room("well-of-stars", "Well of Stars", List.of("sunken-stair", "bronze-door")),
          new Room(
              "bronze-door",
              "Bronze Door",
              List.of("gallery-of-masks", "well-of-stars", "bull-court")),
          new Room("bull-court", "Bull Court", List.of("bronze-door", "minotaurs-den")),
          new Room("minotaurs-den", "Minotaur's Den", List.of("bull-court")));

  private final String mapImage = readMapImage();

  public List<Room> rooms() {
    return ROOMS;
  }

  public Optional<Room> find(String id) {
    return ROOMS.stream().filter(room -> room.id().equals(id)).findFirst();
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
