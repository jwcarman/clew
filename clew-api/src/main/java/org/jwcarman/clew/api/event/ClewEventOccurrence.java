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
package org.jwcarman.clew.api.event;

import java.time.Instant;
import java.util.Objects;
import org.jwcarman.clew.api.ClewBeta;

/**
 * One occurrence of an event: its payload, with the id and time the client sees. A {@link
 * ClewEventSource} returns them. An application that mirrors an event from another system publishes
 * one instead of the bare payload, to keep that system's id and time:
 *
 * <pre>{@code
 * publisher.publishEvent(ClewEventOccurrence.of("PD-7781", openedAt, incidentOpened));
 * }</pre>
 *
 * <p>Clients use the id to drop duplicates, so an occurrence published or returned again must carry
 * the same one.
 *
 * <p>When one is published, clew fills in a missing id or time. One a source returns must have
 * both.
 *
 * <p><strong>Beta.</strong> This type implements {@code
 * modelcontextprotocol/ext-events@537c03d0815f422ce2b347651185164d53abbd32} and may change between
 * minor releases; see {@link ClewBeta}.
 *
 * @param <E> the event's payload type
 * @param eventId the occurrence's id, not blank; null for clew to assign one when it is published
 * @param timestamp when it happened; null for the time it is published
 * @param data the payload; never null
 */
@ClewBeta
public record ClewEventOccurrence<E>(String eventId, Instant timestamp, E data) {

  /**
   * Checks that the payload is present and the id, if any, not blank: clients would take all
   * occurrences with a blank one for the same.
   *
   * @throws NullPointerException if {@code data} is null
   * @throws IllegalArgumentException if {@code eventId} is blank
   */
  public ClewEventOccurrence {
    Objects.requireNonNull(data, "data");
    if (eventId != null && eventId.isBlank()) {
      throw new IllegalArgumentException("an occurrence's id must not be blank");
    }
  }

  /**
   * Returns an occurrence to publish whose id and time clew assigns.
   *
   * @param data the payload; never null
   * @param <E> the event's payload type
   * @return an occurrence with no id and no time
   * @throws NullPointerException if {@code data} is null
   */
  public static <E> ClewEventOccurrence<E> of(E data) {
    return new ClewEventOccurrence<>(null, null, data);
  }

  /**
   * Returns an occurrence with its own id and time.
   *
   * @param eventId the occurrence's id, not blank
   * @param timestamp when it happened
   * @param data the payload; never null
   * @param <E> the event's payload type
   * @return the occurrence
   * @throws NullPointerException if {@code data} is null
   * @throws IllegalArgumentException if {@code eventId} is blank
   */
  public static <E> ClewEventOccurrence<E> of(String eventId, Instant timestamp, E data) {
    return new ClewEventOccurrence<>(eventId, timestamp, data);
  }
}
