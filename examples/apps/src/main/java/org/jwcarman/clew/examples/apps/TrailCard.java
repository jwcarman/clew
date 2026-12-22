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

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.stream.IntStream;

/** What the trail view draws: a trail, its total climb and its elevation profile. */
public record TrailCard(
    String id,
    String name,
    String region,
    int miles,
    Difficulty difficulty,
    @Schema(description = "Feet climbed over the whole trail: the sum of every rise") int climbFeet,
    @Schema(description = "Elevation at each mile, from the trailhead")
        List<ProfilePoint> profile) {

  /** The card of a trail: one profile point per mile, and the climb summed from the rises. */
  public static TrailCard of(Trail trail) {
    List<Integer> feet = trail.feet();
    List<ProfilePoint> profile =
        IntStream.range(0, feet.size()).mapToObj(i -> new ProfilePoint(i, feet.get(i))).toList();
    int climb =
        IntStream.range(1, feet.size()).map(i -> Math.max(0, feet.get(i) - feet.get(i - 1))).sum();
    return new TrailCard(
        trail.id(),
        trail.name(),
        trail.region(),
        trail.miles(),
        trail.difficulty(),
        climb,
        profile);
  }
}
