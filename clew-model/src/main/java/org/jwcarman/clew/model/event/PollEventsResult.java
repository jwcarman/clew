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
package org.jwcarman.clew.model.event;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.Map;

/**
 * Extension type {@code PollEventsResult}: the result of {@code events/poll}. {@code cursor} is
 * required but nullable, so it is written as {@code null} when there is no position to resume from.
 *
 * <p>Mirrors {@code modelcontextprotocol/ext-events@537c03d0815f422ce2b347651185164d53abbd32}.
 *
 * @param meta the {@code _meta} member
 * @param resultType {@code complete}
 * @param events the occurrences, empty when there are none
 * @param cursor the position after the returned events, which the client sends on its next poll
 * @param truncated whether delivery started later than the supplied cursor, so events were skipped
 * @param hasMore whether more events are available now, so the client should poll again at once
 * @param nextPollMs how long to wait before the next poll, in milliseconds, when {@code hasMore} is
 *     false
 */
@JsonInclude(Include.NON_NULL)
public record PollEventsResult(
    @JsonProperty("_meta") Map<String, Object> meta,
    String resultType,
    List<EventOccurrence> events,
    @JsonInclude(Include.ALWAYS) String cursor,
    boolean truncated,
    boolean hasMore,
    long nextPollMs) {}
