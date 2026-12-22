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
 * Extension type {@code ListEventsResult}: the result of {@code events/list}, a page of the event
 * types a server offers.
 *
 * <p>Mirrors {@code modelcontextprotocol/ext-events@537c03d0815f422ce2b347651185164d53abbd32}.
 *
 * @param meta the {@code _meta} member
 * @param resultType {@code complete}
 * @param events the event types on this page
 * @param nextCursor where the next page starts; null on the last page
 */
@JsonInclude(Include.NON_NULL)
public record ListEventsResult(
    @JsonProperty("_meta") Map<String, Object> meta,
    String resultType,
    List<EventDescriptor> events,
    String nextCursor) {}
