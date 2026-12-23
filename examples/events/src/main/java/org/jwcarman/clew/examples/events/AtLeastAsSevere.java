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

import org.jwcarman.clew.api.event.ClewEventContext;
import org.jwcarman.clew.api.event.ClewEventPredicate;
import org.springframework.stereotype.Component;

/**
 * Which incidents a subscriber gets: their team's, of the severity they asked for or worse. A
 * predicate replaces clew's own comparison, by equality, so it compares the team too: without that
 * line a subscriber would get every team's incidents.
 */
@Component
public class AtLeastAsSevere implements ClewEventPredicate<IncidentOpened, IncidentSubscription> {

  @Override
  public boolean accepts(
      IncidentOpened event, IncidentSubscription subscription, ClewEventContext ctx) {
    return event.team().equals(subscription.team())
        && subscription
            .severity()
            .map(minimum -> event.severity().compareTo(minimum) >= 0)
            .orElse(true);
  }
}
