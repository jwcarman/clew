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
import java.util.Optional;

/**
 * A subscriber's arguments for {@link IncidentOpened}. With no predicate bean, clew filters by
 * equality with the event's component of the same name: always by team, and by severity when the
 * client sends one.
 */
public record IncidentSubscription(
    @Schema(description = "Only this team's incidents") String team,
    @Schema(description = "Only incidents of this severity") Optional<Severity> severity) {}
