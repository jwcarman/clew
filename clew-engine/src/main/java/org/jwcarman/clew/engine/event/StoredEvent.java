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

import java.time.Instant;
import java.util.Objects;
import org.jwcarman.clew.api.ClewBeta;

/**
 * An event as an {@link EventStore} holds it.
 *
 * @param position where it is in its log; only the store that made it can compare it
 * @param eventId the ID it was appended with
 * @param occurredAt when it happened, as it was appended, to the millisecond at least
 * @param appendedAt when the store took it, which never decreases from one event of a log to the
 *     next
 * @param json the payload, character for character as it was appended
 */
@ClewBeta
public record StoredEvent(
    String position, String eventId, Instant occurredAt, Instant appendedAt, String json) {

  /** Checks that every value is there. */
  public StoredEvent {
    Objects.requireNonNull(position, "position");
    Objects.requireNonNull(eventId, "eventId");
    Objects.requireNonNull(occurredAt, "occurredAt");
    Objects.requireNonNull(appendedAt, "appendedAt");
    Objects.requireNonNull(json, "json");
  }
}
