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

package org.jwcarman.clew.examples.http;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import org.jwcarman.clew.api.Progress;
import org.jwcarman.clew.api.error.ClewToolException;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.ClewToolContext;
import org.jwcarman.clew.api.tool.Hint;
import org.springframework.stereotype.Component;

/** The tools: a lookup, a two-step plan, and a form. */
@Component
public class TrailTools {

  private final TrailCatalog catalog;

  public TrailTools(TrailCatalog catalog) {
    this.catalog = catalog;
  }

  /**
   * A tool is a public method on a bean. Each parameter is an argument named after it, so the
   * record nests under {@code query}: {@code {"query": {"difficulty": "EASY"}}}. The tool is named
   * after the method, in snake_case: {@code find_trails}.
   */
  @ClewTool(
      description = "Finds trails by region, length or difficulty; every filter is optional",
      readOnly = Hint.TRUE)
  public List<Trail> findTrails(
      @Schema(description = "The filters; leave out any you do not need") TrailQuery query) {
    return catalog.search(query);
  }

  /**
   * Each {@code ctx.step} runs once and is journaled, so if the request is replayed the finished
   * steps are not repeated. {@code ctx.progress} tells the client how far along the work is, when
   * it asked with a progress token.
   */
  @ClewTool(description = "Plans a day hike: the forecast and the route")
  public String planHike(
      @Schema(description = "A trail id, as listed in trails://index") String trailId,
      ClewToolContext ctx) {
    Trail trail = trail(trailId);
    String forecast = ctx.step("forecast", String.class, () -> forecast(trail));
    ctx.progress(Progress.of(1).withTotal(2).withMessage("Forecast ready"));
    String route = ctx.step("route", String.class, () -> route(trail));
    ctx.progress(Progress.of(2).withTotal(2).withMessage("Route ready"));
    return """
    %s
    Forecast: %s
    Route: %s\
    """
        .formatted(trail.name(), forecast, route);
  }

  /**
   * {@code ctx.elicit} asks the user to fill in a form built from {@code PermitRequest}. The form
   * customizer fills the trailhead menu from the catalog and sets a default party size. If the
   * hiker declines or cancels, {@code orElseThrow} ends the call with a tool error that says so.
   */
  @ClewTool(description = "Asks the hiker for the details of a permit")
  public String requestPermit(ClewToolContext ctx) {
    PermitRequest request =
        ctx.elicit(
                "permit",
                "Where and when would you like to hike?",
                PermitRequest.class,
                form ->
                    form.choose("trailhead", catalog.all(), Trail::id, Trail::name)
                        .defaultValue("partySize", 2))
            .orElseThrow();
    return confirmation(request);
  }

  private String confirmation(PermitRequest request) {
    return "Permit requested for %d at %s on %s."
        .formatted(request.partySize(), trail(request.trailhead()).name(), request.date());
  }

  private Trail trail(String id) {
    return catalog
        .find(id)
        .orElseThrow(
            () -> new ClewToolException("Unknown trail. Read trails://index for the ids."));
  }

  private static String forecast(Trail trail) {
    return "clear, 18 C, light wind on %s".formatted(trail.region());
  }

  private static String route(Trail trail) {
    return "%d miles, %s".formatted(trail.miles(), trail.difficulty().name().toLowerCase());
  }
}
