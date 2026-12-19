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

import java.util.stream.Collectors;
import org.jwcarman.clew.api.ClewProtocolException;
import org.jwcarman.clew.api.ClewResource;
import org.jwcarman.clew.api.ClewResourceTemplate;
import org.jwcarman.clew.api.ProtocolError;
import org.springframework.stereotype.Component;

/** The resources: one fixed URI, and a template that fills in a trail id. */
@Component
public class TrailResources {

  private final TrailCatalog catalog;

  public TrailResources(TrailCatalog catalog) {
    this.catalog = catalog;
  }

  @ClewResource(
      uri = "trails://index",
      name = "trail-index",
      description = "Every trail, with its id",
      mimeType = "text/markdown")
  public String index() {
    return catalog.all().stream()
        .map(trail -> "- %s (`%s`)".formatted(trail.name(), trail.id()))
        .collect(Collectors.joining("\n", "# Trails\n\n", "\n"));
  }

  /** The template's {@code {id}} is passed to the parameter of the same name. */
  @ClewResourceTemplate(
      uriTemplate = "trails://{id}",
      name = "trail",
      description = "One trail: its region, length and difficulty",
      mimeType = "text/markdown")
  public String trail(String id) {
    Trail trail =
        catalog
            .find(id)
            .orElseThrow(
                () -> new ClewProtocolException(ProtocolError.resourceNotFound("trails://" + id)));
    return """
    # %s

    - Region: %s
    - Length: %d miles
    - Difficulty: %s
    """
        .formatted(trail.name(), trail.region(), trail.miles(), trail.difficulty());
  }
}
