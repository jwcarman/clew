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

import org.jwcarman.clew.api.event.ClewEvent;

/**
 * A published event: the application publishes this record with Spring's {@code
 * ApplicationEventPublisher}, and clew keeps it in its event store until clients poll it.
 */
@ClewEvent(
    name = "incident_opened",
    title = "Incident opened",
    description = "An incident was opened",
    input = IncidentSubscription.class)
public record IncidentOpened(String incidentId, String team, Severity severity, String summary) {}
