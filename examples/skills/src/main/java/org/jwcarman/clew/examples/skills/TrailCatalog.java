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

package org.jwcarman.clew.examples.skills;

import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** The trails Trailhead knows about: four, in memory. */
@Component
public class TrailCatalog {

  private final List<Trail> trails =
      List.of(
          new Trail("fernhollow-loop", "Fernhollow Loop", "Cedar Hills", 3, Difficulty.EASY),
          new Trail("cinder-ridge", "Cinder Ridge", "Ashfall Range", 11, Difficulty.HARD),
          new Trail("heron-marsh", "Heron Marsh", "Tidewater", 4, Difficulty.EASY),
          new Trail("lantern-gap", "Lantern Gap", "Ashfall Range", 7, Difficulty.MODERATE));

  public List<Trail> all() {
    return trails;
  }

  public Optional<Trail> find(String id) {
    return trails.stream().filter(trail -> trail.id().equals(id)).findFirst();
  }

  /** The trails that match every filter the query sets. */
  public List<Trail> search(TrailQuery query) {
    return trails.stream()
        .filter(t -> query.region() == null || t.region().equalsIgnoreCase(query.region()))
        .filter(t -> query.maxMiles() == null || t.miles() <= query.maxMiles())
        .filter(t -> query.difficulty() == null || t.difficulty() == query.difficulty())
        .toList();
  }
}
