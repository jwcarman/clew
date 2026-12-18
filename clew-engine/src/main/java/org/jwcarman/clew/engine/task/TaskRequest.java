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
package org.jwcarman.clew.engine.task;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import org.jwcarman.clew.api.TakeoverPolicy;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The facts about a task that are fixed when it is created. The ttl must be positive and at most
 * {@link #MAX_TTL}.
 */
public record TaskRequest(
    String toolName,
    JsonNode arguments,
    ObjectNode clientCapabilities,
    String principal,
    TakeoverPolicy onTakeover,
    Instant createdAt,
    Duration ttl) {

  /** The longest ttl a task may have. */
  public static final Duration MAX_TTL = Duration.ofDays(365);

  /** Creates a request; the tool name, takeover policy, creation time and ttl are required. */
  public TaskRequest {
    Objects.requireNonNull(toolName, "toolName");
    Objects.requireNonNull(onTakeover, "onTakeover");
    Objects.requireNonNull(createdAt, "createdAt");
    Objects.requireNonNull(ttl, "ttl");
    createdAt = createdAt.truncatedTo(ChronoUnit.MILLIS);
    ttl = Duration.ofMillis(ttl.toMillis());
    if (ttl.isZero() || ttl.isNegative() || ttl.compareTo(MAX_TTL) > 0) {
      throw new IllegalArgumentException("ttl must be positive and at most 365 days: " + ttl);
    }
  }
}
