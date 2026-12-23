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
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.jwcarman.clew.api.error.ClewProtocolException;
import org.jwcarman.clew.api.error.ProtocolError;
import org.jwcarman.clew.api.prompt.ClewPrompt;
import org.jwcarman.clew.api.prompt.ClewPromptTemplate;
import org.jwcarman.clew.api.prompt.ClewPromptTemplates;
import org.springframework.stereotype.Component;

/** The prompt: a briefing rendered from a template file. */
@Component
public class TrailPrompts {

  private final TrailCatalog catalog;
  private final ClewPromptTemplate briefing;

  public TrailPrompts(TrailCatalog catalog, ClewPromptTemplates templates) {
    this.catalog = catalog;
    this.briefing = templates.load("prompts/briefing.txt");
  }

  /** A prompt returns the message text. An {@code Optional} parameter is an optional argument. */
  @ClewPrompt(description = "A briefing request for one trail")
  public String hikeBriefing(
      @Schema(description = "A trail id, as listed in trails://index") String trailId,
      @Schema(description = "relaxed, steady or brisk; steady when left out")
          Optional<String> pace) {
    Trail trail =
        catalog
            .find(trailId)
            .orElseThrow(
                () -> new ClewProtocolException(ProtocolError.invalidParams("Unknown trail")));
    Map<String, Object> values = new HashMap<>();
    values.put("trail", trail.name());
    values.put("miles", trail.miles());
    values.put("difficulty", trail.difficulty());
    // Left out when absent, so the template's ${pace:steady} default applies.
    pace.ifPresent(value -> values.put("pace", value));
    return briefing.render(values);
  }
}
