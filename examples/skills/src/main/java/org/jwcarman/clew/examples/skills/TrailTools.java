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

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.Hint;
import org.springframework.stereotype.Component;

/** The one tool the trip-planning skill sends the model to. */
@Component
public class TrailTools {

  private final TrailCatalog catalog;

  public TrailTools(TrailCatalog catalog) {
    this.catalog = catalog;
  }

  @ClewTool(
      description = "Finds trails by region, length or difficulty; every filter is optional",
      readOnly = Hint.TRUE)
  public List<Trail> findTrails(
      @Schema(description = "The filters; leave out any you do not need") TrailQuery query) {
    return catalog.search(query);
  }
}
