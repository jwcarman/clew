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

package org.jwcarman.clew.examples.events;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jwcarman.clew.api.tool.ClewTool;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * Stands in for whatever opens incidents in a real application. Any signed-in user may call it, for
 * any team: a real tool needs a rule of its own.
 */
@Component
public class IncidentTools {

  private final ApplicationEventPublisher publisher;

  IncidentTools(ApplicationEventPublisher publisher) {
    this.publisher = publisher;
  }

  @ClewTool(description = "Opens an incident")
  public String openIncident(
      @Schema(description = "The incident's id, such as INC-42") String incidentId,
      @Schema(description = "The team it belongs to") String team,
      @Schema(description = "How bad it is") Severity severity,
      @Schema(description = "What happened") String summary) {
    publisher.publishEvent(new IncidentOpened(incidentId, team, severity, summary));
    return "Opened " + incidentId;
  }
}
