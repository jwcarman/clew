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
package org.jwcarman.clew.autoconfigure.events.configured;

import org.jwcarman.clew.api.event.ClewEvent;

/** An event whose texts and durations come from the environment. */
@ClewEvent(
    name = "configured",
    title = "${app.title}",
    description = "${app.description:Configured}",
    retention = "${app.retention}",
    pollInterval = "${app.poll:5s}")
public record Configured(String id) {}
