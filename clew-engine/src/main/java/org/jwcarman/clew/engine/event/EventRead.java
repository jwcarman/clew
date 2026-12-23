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
package org.jwcarman.clew.engine.event;

import java.util.List;
import java.util.Objects;
import org.jwcarman.clew.api.ClewBeta;

/**
 * What one {@link EventStore#read} found.
 *
 * @param events the events, in position order
 * @param next the position to continue from: every event after the requested start and up to {@code
 *     next} was returned, or is covered by {@code truncated}. It is the last event's position when
 *     there are events; the requested start, or a later position with no event between, when there
 *     are none and nothing was missed; and otherwise past everything that was missed, so that a
 *     read from it is not truncated again
 * @param truncated whether the reader missed events: at least one after the requested start was
 *     dropped from the log or skipped as too old, or the start is not a position of this log
 * @param endOfLog whether the log held nothing after {@code next} when it was read
 */
@ClewBeta
public record EventRead(
    List<StoredEvent> events, String next, boolean truncated, boolean endOfLog) {

  /** Copies the list, and checks that the position is there. */
  public EventRead {
    events = List.copyOf(events);
    Objects.requireNonNull(next, "next");
  }
}
