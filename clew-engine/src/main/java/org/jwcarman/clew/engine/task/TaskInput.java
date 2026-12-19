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

import java.util.Objects;
import tools.jackson.databind.JsonNode;

/**
 * The input a task is waiting for, or has just been given. The responses are null while the input
 * is still pending.
 *
 * <p>Construction: a store builds this record through {@link #builder()}, the stable construction
 * path, which checks what the constructor checks. The canonical constructor is not part of the
 * store contract: it may gain components after 1.0. A component added then has a default in the
 * builder (null), so a store that never sets it keeps compiling and building.
 */
public record TaskInput(String pendingKey, JsonNode pendingRequest, JsonNode inputResponses) {

  /** Creates the input state; the pending key and request are required. */
  public TaskInput {
    Objects.requireNonNull(pendingKey, "pendingKey");
    Objects.requireNonNull(pendingRequest, "pendingRequest");
  }

  /**
   * Returns a builder of a {@code TaskInput}, the stable way for a store to construct one.
   *
   * @return a new builder
   */
  public static Builder builder() {
    return new Builder();
  }

  /**
   * Builds a {@link TaskInput}. {@link #build()} checks what the constructor checks. A component
   * left unset is null, or zero for a number.
   */
  public static final class Builder {

    private String pendingKey;
    private JsonNode pendingRequest;
    private JsonNode inputResponses;

    private Builder() {}

    /**
     * Sets the key of the input the task waits on; required.
     *
     * @param pendingKey the value
     * @return this builder
     */
    public Builder pendingKey(String pendingKey) {
      this.pendingKey = pendingKey;
      return this;
    }

    /**
     * Sets the input request; required.
     *
     * @param pendingRequest the value
     * @return this builder
     */
    public Builder pendingRequest(JsonNode pendingRequest) {
      this.pendingRequest = pendingRequest;
      return this;
    }

    /**
     * Sets the responses the client gave; null, the default, while pending.
     *
     * @param inputResponses the value
     * @return this builder
     */
    public Builder inputResponses(JsonNode inputResponses) {
      this.inputResponses = inputResponses;
      return this;
    }

    /**
     * Builds the {@code TaskInput}, checking what its constructor checks.
     *
     * @return the {@code TaskInput}
     */
    public TaskInput build() {
      return new TaskInput(pendingKey, pendingRequest, inputResponses);
    }
  }
}
