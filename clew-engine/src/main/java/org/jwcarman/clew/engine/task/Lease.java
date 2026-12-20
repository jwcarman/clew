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

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

/**
 * The right of one node to run a task until a deadline.
 *
 * <p>Leases compare by content: owner, deadline and token. A claim mints a new token ({@link
 * TaskIds#newId()}), and a renewal or a release keeps the token of the lease it replaces, so two
 * claims made by one node in the same millisecond still hold different leases.
 *
 * @param owner the node that holds the lease
 * @param expiresAt when the lease ends, to the millisecond
 * @param token what tells this claim's leases from every other claim's
 */
public record Lease(String owner, Instant expiresAt, String token) {

  /** Creates a lease; every component is required. */
  public Lease {
    Objects.requireNonNull(owner, "owner");
    Objects.requireNonNull(expiresAt, "expiresAt");
    Objects.requireNonNull(token, "token");
    expiresAt = expiresAt.truncatedTo(ChronoUnit.MILLIS);
  }

  /** Returns true once {@code now} has reached the deadline. */
  public boolean expired(Instant now) {
    return !now.isBefore(expiresAt);
  }
}
