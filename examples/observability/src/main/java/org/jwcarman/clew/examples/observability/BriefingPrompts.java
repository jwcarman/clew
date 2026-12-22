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
import java.util.List;
import org.jwcarman.clew.api.completion.ClewCompletion;
import org.jwcarman.clew.api.error.ClewProtocolException;
import org.jwcarman.clew.api.error.ProtocolError;
import org.jwcarman.clew.api.prompt.ClewPrompt;
import org.jwcarman.clew.examples.observability.Trails.Trail;
import org.springframework.stereotype.Component;

/** A prompt, and the completer of its argument. */
@Component
public class BriefingPrompts {

  /** Its span is {@code prompts/get trip_briefing}. An unknown trail is -32602, not an error. */
  @ClewPrompt(description = "A briefing request for a trip on one trail")
  public String tripBriefing(
      @Schema(description = "A trail id, as listed in trailhead://notices") String trailId) {
    Trail trail =
        Trails.find(trailId)
            .orElseThrow(
                () -> new ClewProtocolException(ProtocolError.invalidParams("Unknown trail")));
    return "Brief me for a %d-mile trip on %s.".formatted(trail.miles(), trail.name());
  }

  /** Its span is {@code completion/complete trip_briefing}: a prompt reference names the span. */
  @ClewCompletion(prompt = "trip_briefing", argument = "trailId")
  public List<String> completeTrailId(String trailId) {
    return Trails.all().stream().map(Trail::id).filter(id -> id.startsWith(trailId)).toList();
  }
}
