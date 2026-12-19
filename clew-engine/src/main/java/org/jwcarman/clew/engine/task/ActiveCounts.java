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

/**
 * How many tasks are active: neither terminal nor expired. See {@link TaskStore#countActive}.
 *
 * <p>Construction: a store builds this record through {@link #builder()}, the stable construction
 * path, which checks what the constructor checks. The canonical constructor is not part of the
 * store contract: it may gain components after 1.0. A component added then has a default in the
 * builder (zero), so a store that never sets it keeps compiling and building.
 *
 * @param owner the active tasks of one owner
 * @param total the active tasks of every owner, that owner's included
 */
public record ActiveCounts(long owner, long total) {

  /**
   * Checks the counts.
   *
   * @throws IllegalArgumentException if a count is negative, or the owner's exceeds the total
   */
  public ActiveCounts {
    if (owner < 0 || total < owner) {
      throw new IllegalArgumentException(
          "Active counts must satisfy 0 <= owner <= total, but were " + owner + " and " + total);
    }
  }

  /**
   * Returns a builder of an {@code ActiveCounts}, the stable way for a store to construct one.
   *
   * @return a new builder
   */
  public static Builder builder() {
    return new Builder();
  }

  /**
   * Builds an {@link ActiveCounts}. {@link #build()} checks what the constructor checks. A
   * component left unset is null, or zero for a number.
   */
  public static final class Builder {

    private long owner;
    private long total;

    private Builder() {}

    /**
     * Sets the active tasks of one owner; 0 by default.
     *
     * @param owner the value
     * @return this builder
     */
    public Builder owner(long owner) {
      this.owner = owner;
      return this;
    }

    /**
     * Sets the active tasks of every owner; 0 by default.
     *
     * @param total the value
     * @return this builder
     */
    public Builder total(long total) {
      this.total = total;
      return this;
    }

    /**
     * Builds the {@code ActiveCounts}, checking what its constructor checks.
     *
     * @return the {@code ActiveCounts}
     */
    public ActiveCounts build() {
      return new ActiveCounts(owner, total);
    }
  }
}
