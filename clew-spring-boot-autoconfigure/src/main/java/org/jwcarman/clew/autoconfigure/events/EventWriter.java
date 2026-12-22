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
package org.jwcarman.clew.autoconfigure.events;

import java.util.List;
import org.jwcarman.clew.engine.event.EventAppender;
import org.jwcarman.clew.engine.event.NewEvent;

/** Decides when a published event is written to the store. */
@FunctionalInterface
interface EventWriter {

  /** Writes each event at once, for an application without {@code spring-tx}. */
  EventWriter AT_ONCE = (appender, event) -> appender.append(List.of(event));

  /** Writes the event, now or when the caller's transaction commits. */
  void write(EventAppender appender, NewEvent event);
}
