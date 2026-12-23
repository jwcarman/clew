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
import tools.jackson.databind.JsonNode;

/**
 * Extension type {@code EventsErrorNotificationParams}: the params of {@code
 * notifications/events/error}, a failure the stream recovers from, and of {@code
 * notifications/events/terminated}, which ends it.
 *
 * <p>Mirrors {@code modelcontextprotocol/ext-events@537c03d0815f422ce2b347651185164d53abbd32}.
 *
 * @param error what went wrong
 * @param meta the {@code _meta} member, with the request's id
 */
@JsonInclude(Include.NON_NULL)
public record EventStreamError(ErrorObject error, @JsonProperty("_meta") Map<String, Object> meta) {

  /**
   * A JSON-RPC error, as it is in an error response.
   *
   * @param code the error code
   * @param message a short description
   * @param data more about the error; null for none
   */
  @JsonInclude(Include.NON_NULL)
  public record ErrorObject(int code, String message, JsonNode data) {}
}
