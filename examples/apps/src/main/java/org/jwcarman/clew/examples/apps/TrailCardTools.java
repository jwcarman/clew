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
import java.util.Locale;
import java.util.stream.Collectors;
import org.jwcarman.clew.api.app.AppVisibility;
import org.jwcarman.clew.api.app.ClewApp;
import org.jwcarman.clew.api.error.ClewToolException;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.Hint;
import org.jwcarman.clew.api.tool.ToolResult;
import org.springframework.stereotype.Component;

/**
 * The tools of the trail view, an MCP App. The class-level {@code @ClewApp} links every tool here
 * to {@code ui://trail}, which clew serves from {@code ui/trail.html} on the classpath. Each result
 * goes to every client alike: its text is for the model and for clients that show no views, its
 * structured content for the view.
 */
@Component
@ClewApp("ui://trail")
public class TrailCardTools {

  private static final String TRAIL_ID =
      "A trail id: fernhollow-loop, cinder-ridge, heron-marsh or lantern-gap";

  private final TrailCatalog catalog;

  public TrailCardTools(TrailCatalog catalog) {
    this.catalog = catalog;
  }

  /** The model calls it; a host that shows views draws the card from the structured content. */
  @ClewTool(
      description = "Shows a trail's card: distance, climb, difficulty and elevation profile",
      readOnly = Hint.TRUE)
  public ToolResult<TrailCard> showTrail(@Schema(description = TRAIL_ID) String name) {
    TrailCard card = card(name);
    String text =
        String.format(
            Locale.ROOT,
            "%s: %d miles, %,d ft of climb, %s.",
            card.name(),
            card.miles(),
            card.climbFeet(),
            card.difficulty().name().toLowerCase(Locale.ROOT));
    return ToolResult.of(card).withText(text);
  }

  /**
   * An app-only tool: the view calls it to overlay a second trail's profile, and hosts keep it from
   * the model, which compares trails from show_trail's text. Its text still says what it did.
   */
  @ClewTool(description = "Two trails' cards, for the view to overlay", readOnly = Hint.TRUE)
  @ClewApp(value = "ui://trail", visibility = AppVisibility.APP)
  public ToolResult<TrailComparison> compareTrails(
      @Schema(description = TRAIL_ID) String a, @Schema(description = TRAIL_ID) String b) {
    TrailComparison comparison = new TrailComparison(card(a), card(b));
    return ToolResult.of(comparison)
        .withText(
            "Compared %s with %s."
                .formatted(comparison.first().name(), comparison.second().name()));
  }

  private TrailCard card(String id) {
    return catalog
        .find(id)
        .map(TrailCard::of)
        .orElseThrow(() ->
            new ClewToolException(
                "No trail %s. The trail ids are %s."
                    .formatted(
                        id,
                        catalog.all().stream().map(Trail::id).collect(Collectors.joining(", ")))));
  }
}
