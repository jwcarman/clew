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
 * <p>Construction: a store builds this record through {@link #builder()}, the stable construction
 * path, which checks what the constructor checks. The canonical constructor is not part of the
 * store contract: it may gain components after 1.0. A component added then has a default in the
 * builder (null), so a store that never sets it keeps compiling and building.
 */
public record Lease(String owner, Instant expiresAt) {

  /** Creates a lease. */
  public Lease {
    Objects.requireNonNull(owner, "owner");
    Objects.requireNonNull(expiresAt, "expiresAt");
    expiresAt = expiresAt.truncatedTo(ChronoUnit.MILLIS);
  }

  /** Returns true once {@code now} has reached the deadline. */
  public boolean expired(Instant now) {
    return !now.isBefore(expiresAt);
  }

  /**
   * Returns a builder of a {@code Lease}, the stable way for a store to construct one.
   *
   * @return a new builder
   */
  public static Builder builder() {
    return new Builder();
  }

  /**
   * Builds a {@link Lease}. {@link #build()} checks what the constructor checks. A component left
   * unset is null, or zero for a number.
   */
  public static final class Builder {

    private String owner;
    private Instant expiresAt;

    private Builder() {}

    /**
     * Sets the node that holds the lease; required.
     *
     * @param owner the value
     * @return this builder
     */
    public Builder owner(String owner) {
      this.owner = owner;
      return this;
    }

    /**
     * Sets when the lease ends; required.
     *
     * @param expiresAt the value
     * @return this builder
     */
    public Builder expiresAt(Instant expiresAt) {
      this.expiresAt = expiresAt;
      return this;
    }

    /**
     * Builds the {@code Lease}, checking what its constructor checks.
     *
     * @return the {@code Lease}
     */
    public Lease build() {
      return new Lease(owner, expiresAt);
    }
  }
}
