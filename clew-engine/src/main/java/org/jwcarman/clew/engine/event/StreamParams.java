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

import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.model.event.StreamEventsParams;
import tools.jackson.databind.JsonNode;

/** Reads the params of {@code events/stream}, as {@link SubscriptionParams} does. */
final class StreamParams {

  private StreamParams() {}

  /**
   * Returns the params, without their {@code _meta}.
   *
   * @throws JsonRpcException.InvalidParams naming the first member that is wrong
   */
  static StreamEventsParams read(JsonNode sent) {
    SubscriptionParams params = new SubscriptionParams("events/stream", sent);
    return new StreamEventsParams(
        params.name(),
        params.arguments(),
        params.cursor(),
        params.maxAgeMs(),
        params.integer("heartbeatMs", 1),
        null);
  }
}
