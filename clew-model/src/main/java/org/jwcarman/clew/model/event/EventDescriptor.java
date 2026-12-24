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
import tools.jackson.databind.node.ObjectNode;

/**
 * Extension type {@code EventType}: one event type a server offers.
 *
 * <p>{@code inputSchema} and {@code payloadSchema} are held as given, not copied, so they must not
 * be changed afterwards.
 *
 * <p>Mirrors {@code modelcontextprotocol/ext-events@537c03d0815f422ce2b347651185164d53abbd32}.
 *
 * @param name the event type's name
 * @param title the name to display; null when there is none
 * @param description what the event is and when it fires
 * @param delivery the delivery modes the event type supports, never empty; clew sends {@code
 *     ["poll", "push"]}, or {@code ["poll"]} for an event it does not push
 * @param inputSchema the JSON Schema of the subscription arguments
 * @param payloadSchema the JSON Schema of an occurrence's {@code data}
 * @param meta the {@code _meta} member
 */
@JsonInclude(Include.NON_NULL)
public record EventDescriptor(
    String name,
    String title,
    String description,
    List<String> delivery,
    ObjectNode inputSchema,
    ObjectNode payloadSchema,
    @JsonProperty("_meta") Map<String, Object> meta) {}
