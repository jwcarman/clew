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
package org.jwcarman.clew.examples.observability;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.stream.Collectors;
import org.jwcarman.clew.api.resource.ClewResource;
import org.jwcarman.clew.api.resource.ClewResourceTemplate;
import org.springframework.stereotype.Component;

/**
 * A resource and a template. Their spans are both {@code resources/read}: the URI is on the span as
 * {@code mcp.resource.uri}, never in its name or on the metric.
 */
@Component
public class NoticeResources {

  @ClewResource(
      uri = "trailhead://notices",
      name = "notices",
      description = "The station's notices, with every trail id",
      mimeType = "text/markdown")
  public String notices() {
    return Trails.all().stream()
        .map(trail -> "- %s (`%s`): open".formatted(trail.name(), trail.id()))
        .collect(Collectors.joining("\n", "# Notices\n\n", "\n"));
  }

  /** An unknown id returns null, which clew sends as "Resource not found". */
  @ClewResourceTemplate(
      uriTemplate = "trailhead://trails/{id}",
      description = "One trail and its length",
      mimeType = "text/markdown")
  public String trail(
      @Schema(description = "A trail id, as listed in trailhead://notices") String id) {
    return Trails.find(id)
        .map(trail -> "# " + trail.name() + "\n\n" + trail.miles() + " miles\n")
        .orElse(null);
  }
}
