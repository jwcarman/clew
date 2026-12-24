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

import java.math.BigInteger;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.model.event.PollEventsParams;
import org.jwcarman.clew.model.event.StreamEventsParams;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Reads the params of a request that names a subscription, member by member. A mapper would convert
 * a member of the wrong JSON type (1.5 to 1, {@code ""} to null), and the client would get events
 * it did not ask for, so such a member is refused by name. An explicit null reads as absent.
 */
final class SubscriptionParams {

  private static final BigInteger LONGEST = BigInteger.valueOf(Long.MAX_VALUE);

  private final String method;
  private final JsonNode params;

  /**
   * Returns the params of an {@code events/poll}, without their {@code _meta}.
   *
   * @throws JsonRpcException.InvalidParams naming the first member that is wrong
   */
  static PollEventsParams poll(JsonNode sent) {
    SubscriptionParams params = new SubscriptionParams("events/poll", sent);
    return new PollEventsParams(
        params.name(),
        params.arguments(),
        params.cursor(),
        params.maxAgeMs(),
        params.integer("maxEvents", 1),
        null);
  }

  /**
   * Returns the params of an {@code events/stream}, without their {@code _meta}.
   *
   * @throws JsonRpcException.InvalidParams naming the first member that is wrong
   */
  static StreamEventsParams stream(JsonNode sent) {
    SubscriptionParams params = new SubscriptionParams("events/stream", sent);
    return new StreamEventsParams(
        params.name(),
        params.arguments(),
        params.cursor(),
        params.maxAgeMs(),
        params.integer("heartbeatMs", 1),
        null);
  }

  private SubscriptionParams(String method, JsonNode params) {
    if (params == null || !params.isObject()) {
      throw new JsonRpcException.InvalidParams(method + " params must be an object");
    }
    this.method = method;
    this.params = params;
  }

  private String name() {
    JsonNode name = params.get("name");
    if (name == null || !name.isString() || name.stringValue().isEmpty()) {
      throw wrong("name", "a non-empty string");
    }
    return name.stringValue();
  }

  private ObjectNode arguments() {
    JsonNode arguments = params.get("arguments");
    if (absent(arguments)) {
      return null;
    }
    if (arguments instanceof ObjectNode object) {
      return object;
    }
    throw wrong("arguments", "an object or null");
  }

  private String cursor() {
    JsonNode cursor = params.get("cursor");
    if (absent(cursor)) {
      return null;
    }
    if (!cursor.isString()) {
      throw wrong("cursor", "a string or null");
    }
    return cursor.stringValue();
  }

  private Long maxAgeMs() {
    return integer("maxAgeMs", 0);
  }

  /**
   * Returns an integer member. One past a {@code long} becomes the largest one: every member is a
   * limit or a wish, and that is past every value that makes a difference.
   */
  private Long integer(String member, long least) {
    JsonNode value = params.get(member);
    if (absent(value)) {
      return null;
    }
    if (!value.isIntegralNumber()
        || value.bigIntegerValue().compareTo(BigInteger.valueOf(least)) < 0) {
      throw wrong(member, "an integer of at least " + least);
    }
    return value.bigIntegerValue().min(LONGEST).longValue();
  }

  private static boolean absent(JsonNode member) {
    return member == null || member.isNull();
  }

  private JsonRpcException wrong(String member, String expected) {
    return new JsonRpcException.InvalidParams(
        "%s %s must be %s".formatted(method, member, expected));
  }
}
