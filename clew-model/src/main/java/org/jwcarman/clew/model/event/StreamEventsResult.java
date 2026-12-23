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

/**
 * Extension type {@code StreamEventsResult}: the last message of {@code events/stream}, when the
 * server ends the stream. It says nothing but which stream it was.
 *
 * <p>Mirrors {@code modelcontextprotocol/ext-events@537c03d0815f422ce2b347651185164d53abbd32}.
 *
 * @param meta the {@code _meta} member, with the request's id as its {@code
 *     io.modelcontextprotocol/subscriptionId}
 * @param resultType {@code complete}
 */
@JsonInclude(Include.NON_NULL)
public record StreamEventsResult(
    @JsonProperty("_meta") Map<String, Object> meta, String resultType) {}
