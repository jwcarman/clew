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
import org.jwcarman.clew.api.tool.TakeoverPolicy;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The facts about a task that are fixed when it is created. The ttl must be positive and at most
 * {@link #MAX_TTL}.
 *
 * <p>Construction: a store builds this record through {@link #builder()}, the stable construction
 * path, which checks what the constructor checks. The canonical constructor is not part of the
 * store contract: it may gain components after 1.0. A component added then has a default in the
 * builder (null or zero), so a store that never sets it keeps compiling and building; data a store
 * need not know about can travel in the attributes instead, which every store keeps untouched.
 *
 * @param toolName the tool the task runs
 * @param arguments the tool's arguments, or null for none
 * @param clientCapabilities the capabilities of the client that created the task, or null for none
 * @param owner who the task belongs to, or null for anonymous: an opaque key that a store compares
 *     exactly, character for character, and never interprets
 * @param attributes free-form JSON about the task that the engine stores and returns untouched;
 *     never null, and empty when unused
 * @param onTakeover what happens when the task's node is lost while it runs
 * @param createdAt when the task was created, to the millisecond
 * @param ttl how long the task is kept after it is created, to the millisecond
 */
public record TaskRequest(
    String toolName,
    JsonNode arguments,
    ObjectNode clientCapabilities,
    String owner,
    ObjectNode attributes,
    TakeoverPolicy onTakeover,
    Instant createdAt,
    Duration ttl) {

  /** The longest ttl a task may have. */
  public static final Duration MAX_TTL = Duration.ofDays(365);

  /**
   * Creates a request; the tool name, attributes, takeover policy, creation time and ttl are
   * required.
   */
  public TaskRequest {
    Objects.requireNonNull(toolName, "toolName");
    Objects.requireNonNull(attributes, "attributes");
    Objects.requireNonNull(onTakeover, "onTakeover");
    Objects.requireNonNull(createdAt, "createdAt");
    Objects.requireNonNull(ttl, "ttl");
    createdAt = createdAt.truncatedTo(ChronoUnit.MILLIS);
    ttl = Duration.ofMillis(ttl.toMillis());
    if (ttl.isZero() || ttl.isNegative() || ttl.compareTo(MAX_TTL) > 0) {
      throw new IllegalArgumentException("ttl must be positive and at most 365 days: " + ttl);
    }
  }

  /**
   * Returns a builder of a {@code TaskRequest}, the stable way for a store to construct one.
   *
   * @return a new builder
   */
  public static Builder builder() {
    return new Builder();
  }

  /**
   * Returns a builder that starts from this record's components.
   *
   * @return a new builder holding this record's components
   */
  public Builder toBuilder() {
    return new Builder()
        .toolName(toolName)
        .arguments(arguments)
        .clientCapabilities(clientCapabilities)
        .owner(owner)
        .attributes(attributes)
        .onTakeover(onTakeover)
        .createdAt(createdAt)
        .ttl(ttl);
  }

  /**
   * Builds a {@link TaskRequest}. {@link #build()} checks what the constructor checks. A component
   * left unset is null, or zero for a number.
   */
  public static final class Builder {

    private String toolName;
    private JsonNode arguments;
    private ObjectNode clientCapabilities;
    private String owner;
    private ObjectNode attributes;
    private TakeoverPolicy onTakeover;
    private Instant createdAt;
    private Duration ttl;

    private Builder() {}

    /**
     * Sets the tool the task runs; required.
     *
     * @param toolName the value
     * @return this builder
     */
    public Builder toolName(String toolName) {
      this.toolName = toolName;
      return this;
    }

    /**
     * Sets the tool's arguments; null, the default, for none.
     *
     * @param arguments the value
     * @return this builder
     */
    public Builder arguments(JsonNode arguments) {
      this.arguments = arguments;
      return this;
    }

    /**
     * Sets the capabilities of the client that created the task; null, the default, for none.
     *
     * @param clientCapabilities the value
     * @return this builder
     */
    public Builder clientCapabilities(ObjectNode clientCapabilities) {
      this.clientCapabilities = clientCapabilities;
      return this;
    }

    /**
     * Sets who the task belongs to; null, the default, for anonymous.
     *
     * @param owner the value
     * @return this builder
     */
    public Builder owner(String owner) {
      this.owner = owner;
      return this;
    }

    /**
     * Sets free-form JSON about the task; required, empty when unused.
     *
     * @param attributes the value
     * @return this builder
     */
    public Builder attributes(ObjectNode attributes) {
      this.attributes = attributes;
      return this;
    }

    /**
     * Sets what happens when the task's node is lost while it runs; required.
     *
     * @param onTakeover the value
     * @return this builder
     */
    public Builder onTakeover(TakeoverPolicy onTakeover) {
      this.onTakeover = onTakeover;
      return this;
    }

    /**
     * Sets when the task was created; required.
     *
     * @param createdAt the value
     * @return this builder
     */
    public Builder createdAt(Instant createdAt) {
      this.createdAt = createdAt;
      return this;
    }

    /**
     * Sets how long the task is kept after it is created; required.
     *
     * @param ttl the value
     * @return this builder
     */
    public Builder ttl(Duration ttl) {
      this.ttl = ttl;
      return this;
    }

    /**
     * Builds the {@code TaskRequest}, checking what its constructor checks.
     *
     * @return the {@code TaskRequest}
     */
    public TaskRequest build() {
      return new TaskRequest(
          toolName, arguments, clientCapabilities, owner, attributes, onTakeover, createdAt, ttl);
    }
  }
}
