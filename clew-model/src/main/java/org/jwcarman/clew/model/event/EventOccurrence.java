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
import java.util.Map;
import tools.jackson.databind.node.ObjectNode;

/**
 * Extension type {@code EventOccurrence}: one occurrence of an event, in a poll's result or as the
 * params of {@code notifications/events/event}.
 *
 * <p>Mirrors {@code modelcontextprotocol/ext-events@537c03d0815f422ce2b347651185164d53abbd32}.
 *
 * @param eventId the occurrence's stable id, which clients use to drop duplicates
 * @param name the event type's name
 * @param timestamp when the event occurred, as an ISO-8601 UTC string
 * @param data the payload, which conforms to the event type's {@code payloadSchema}. The tree is
 *     held as given, not copied, so it must not be changed afterwards
 * @param cursor the subscription's position after this event; null, and so left out, in a poll's
 *     result, which has one cursor for all its events
 * @param meta the {@code _meta} member
 */
@JsonInclude(Include.NON_NULL)
public record EventOccurrence(
    String eventId,
    String name,
    String timestamp,
    ObjectNode data,
    String cursor,
    @JsonProperty("_meta") Map<String, Object> meta) {}
