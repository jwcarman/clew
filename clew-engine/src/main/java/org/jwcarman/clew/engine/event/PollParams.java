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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Reads the params of {@code events/poll}, member by member. A mapper would convert a member of the
 * wrong JSON type (1.5 to 1, {@code ""} to null), and the client would get events it did not ask
 * for, so such a member is refused by name. An explicit null reads as absent.
 */
final class PollParams {

  private static final BigInteger LONGEST = BigInteger.valueOf(Long.MAX_VALUE);

  private PollParams() {}

  /**
   * Returns the params, without their {@code _meta}. An integer past a {@code long} becomes the
   * largest one: both are limits, and either is past every value that makes a difference.
   *
   * @throws JsonRpcException.InvalidParams naming the first member that is wrong
   */
  static PollEventsParams read(JsonNode params) {
    if (params == null || !params.isObject()) {
      throw new JsonRpcException.InvalidParams("events/poll params must be an object");
    }
    return new PollEventsParams(
        name(params.get("name")),
        arguments(params.get("arguments")),
        cursor(params.get("cursor")),
        integer(params, "maxAgeMs", 0),
        integer(params, "maxEvents", 1),
        null);
  }

  private static String name(JsonNode name) {
    if (name == null || !name.isString() || name.stringValue().isEmpty()) {
      throw wrong("name", "a non-empty string");
    }
    return name.stringValue();
  }

  private static ObjectNode arguments(JsonNode arguments) {
    if (absent(arguments)) {
      return null;
    }
    if (arguments instanceof ObjectNode object) {
      return object;
    }
    throw wrong("arguments", "an object or null");
  }

  private static String cursor(JsonNode cursor) {
    if (absent(cursor)) {
      return null;
    }
    if (!cursor.isString()) {
      throw wrong("cursor", "a string or null");
    }
    return cursor.stringValue();
  }

  private static Long integer(JsonNode params, String member, long least) {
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

  private static JsonRpcException wrong(String member, String expected) {
    return new JsonRpcException.InvalidParams(
        "events/poll %s must be %s".formatted(member, expected));
  }
}
