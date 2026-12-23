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
 * Extension type {@code StreamEventsRequestParams}: the params of {@code events/stream}.
 *
 * <p>Mirrors {@code modelcontextprotocol/ext-events@537c03d0815f422ce2b347651185164d53abbd32}.
 *
 * @param name the event type's name
 * @param arguments the subscription arguments; null when absent or sent as {@code null}. The tree
 *     is held as given, not copied, so it must not be changed afterwards
 * @param cursor where to start; null, whether absent or sent as {@code null}, means from now
 * @param maxAgeMs how old, in milliseconds, a replayed event may be; null for no limit; ignored
 *     when {@code cursor} is null
 * @param heartbeatMs the heartbeat interval the client suggests, in milliseconds, at least 1; null
 *     when it suggests none
 * @param meta the {@code _meta} member
 */
@JsonInclude(Include.NON_NULL)
public record StreamEventsParams(
    String name,
    ObjectNode arguments,
    String cursor,
    Long maxAgeMs,
    Long heartbeatMs,
    @JsonProperty("_meta") Map<String, Object> meta) {}
