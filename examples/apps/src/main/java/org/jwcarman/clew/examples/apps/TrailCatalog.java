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

package org.jwcarman.clew.examples.apps;

import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * The four trails of examples/http's Trailhead, in memory, each with a hand-written elevation
 * profile: one elevation per mile, from the trailhead.
 */
@Component
public class TrailCatalog {

  private final List<Trail> trails =
      List.of(
          new Trail(
              "fernhollow-loop",
              "Fernhollow Loop",
              "Cedar Hills",
              3,
              Difficulty.EASY,
              List.of(820, 1010, 1140, 820)),
          new Trail(
              "cinder-ridge",
              "Cinder Ridge",
              "Ashfall Range",
              11,
              Difficulty.HARD,
              List.of(4200, 4650, 5180, 5720, 6100, 6480, 6910, 7240, 6880, 6420, 5900, 5310)),
          new Trail(
              "heron-marsh",
              "Heron Marsh",
              "Tidewater",
              4,
              Difficulty.EASY,
              List.of(12, 18, 9, 22, 15)),
          new Trail(
              "lantern-gap",
              "Lantern Gap",
              "Ashfall Range",
              7,
              Difficulty.MODERATE,
              List.of(2350, 2780, 3240, 3610, 3890, 3520, 3180, 2900)));

  public List<Trail> all() {
    return trails;
  }

  public Optional<Trail> find(String id) {
    return trails.stream().filter(trail -> trail.id().equals(id)).findFirst();
  }
}
