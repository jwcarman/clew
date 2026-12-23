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

package org.jwcarman.clew.examples.stdio;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.ClewToolContext;
import org.jwcarman.clew.api.tool.Hint;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The tools are the same as they would be over HTTP. Only the starter changes, and the logging: a
 * log line is standard error, so the client's protocol stream stays clean.
 */
@Component
public class TrailTools {

  private static final Logger LOG = LoggerFactory.getLogger(TrailTools.class);

  /** One hiking trail. */
  public record Trail(String id, String name, int miles) {}

  /** The form {@code request_permit} shows. */
  public record PermitRequest(
      @Schema(title = "Trailhead", description = "A trail id from find_trails") String trailhead,
      @Schema(title = "Party size", description = "How many people are hiking") int partySize) {}

  private static final List<Trail> TRAILS =
      List.of(
          new Trail("fernhollow-loop", "Fernhollow Loop", 3),
          new Trail("cinder-ridge", "Cinder Ridge", 11),
          new Trail("heron-marsh", "Heron Marsh", 4));

  @ClewTool(description = "Finds the trails no longer than a number of miles", readOnly = Hint.TRUE)
  public List<Trail> findTrails(
      @Schema(description = "The longest trail to list, in miles") int maxMiles) {
    LOG.info("find_trails: up to {} miles", maxMiles);
    return TRAILS.stream().filter(trail -> trail.miles() <= maxMiles).toList();
  }

  /**
   * The form goes to the client as an elicitation; the answer comes back on a retry. If the hiker
   * declines, {@code orElseThrow} ends the call with a tool error that says so.
   */
  @ClewTool(description = "Asks the hiker for the details of a permit")
  public String requestPermit(ClewToolContext ctx) {
    LOG.info("request_permit: asking the hiker");
    PermitRequest request =
        ctx.elicit("permit", "Where would you like to hike?", PermitRequest.class).orElseThrow();
    return "Permit requested for %d at %s.".formatted(request.partySize(), request.trailhead());
  }
}
