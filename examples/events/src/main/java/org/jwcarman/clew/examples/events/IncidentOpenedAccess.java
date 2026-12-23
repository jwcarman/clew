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

import org.jwcarman.clew.api.event.ClewEventAccess;
import org.jwcarman.clew.api.event.ClewEventContext;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Component;

/**
 * Who may poll {@code incident_opened}: on-call engineers, and only for their own team. Spring
 * Security's proxy applies the annotation on every poll, so the method body has nothing left to do.
 */
@Component
public class IncidentOpenedAccess implements ClewEventAccess<IncidentOpened, IncidentSubscription> {

  @Override
  @PreAuthorize("hasRole('ONCALL') and @teams.isMember(authentication, #subscription.team())")
  public boolean allows(IncidentSubscription subscription, ClewEventContext ctx) {
    return true;
  }
}
