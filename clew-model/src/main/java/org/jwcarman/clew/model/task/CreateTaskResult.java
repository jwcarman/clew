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
package org.jwcarman.clew.model.task;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Map;
import java.util.Objects;
import org.jwcarman.clew.model.ResultType;

/**
 * Spec type {@code CreateTaskResult}: the result that tells the client a request continues as a
 * task.
 *
 * <p>Build one with {@link #of}, which sets {@code resultType} to {@link ResultType#TASK}, and add
 * the optional members with the {@code with} methods, each of which returns a copy. {@code ttlMs}
 * is required but nullable, so it is written as {@code null} when unlimited. The canonical
 * constructor rejects a {@code resultType} other than {@code task} and a {@code status} outside
 * {@link TaskStatus}.
 */
@JsonInclude(Include.NON_NULL)
public record CreateTaskResult(
    @JsonProperty("_meta") Map<String, Object> meta,
    String resultType,
    String taskId,
    String status,
    String statusMessage,
    String createdAt,
    String lastUpdatedAt,
    @JsonInclude(Include.ALWAYS) Long ttlMs,
    Long pollIntervalMs) {

  /** Rejects a {@code resultType} other than {@code task} and an unknown {@code status}. */
  public CreateTaskResult {
    if (!ResultType.TASK.equals(resultType)) {
      throw new IllegalArgumentException("resultType must be 'task' but was: " + resultType);
    }
    if (!TaskStatus.isKnown(status)) {
      throw new IllegalArgumentException("Unknown task status: " + status);
    }
  }

  /** Returns a task result with the required members; {@code ttlMs} may be null for unlimited. */
  public static CreateTaskResult of(
      String taskId, String status, String createdAt, String lastUpdatedAt, Long ttlMs) {
    Objects.requireNonNull(taskId, "taskId");
    Objects.requireNonNull(createdAt, "createdAt");
    Objects.requireNonNull(lastUpdatedAt, "lastUpdatedAt");
    return new CreateTaskResult(
        null, ResultType.TASK, taskId, status, null, createdAt, lastUpdatedAt, ttlMs, null);
  }

  /** Returns a copy with the given {@code statusMessage}. */
  public CreateTaskResult withStatusMessage(String statusMessage) {
    return new CreateTaskResult(
        meta,
        resultType,
        taskId,
        status,
        statusMessage,
        createdAt,
        lastUpdatedAt,
        ttlMs,
        pollIntervalMs);
  }

  /** Returns a copy with the given {@code pollIntervalMs}. */
  public CreateTaskResult withPollIntervalMs(Long pollIntervalMs) {
    return new CreateTaskResult(
        meta,
        resultType,
        taskId,
        status,
        statusMessage,
        createdAt,
        lastUpdatedAt,
        ttlMs,
        pollIntervalMs);
  }

  /** Returns a copy with the given {@code _meta}. */
  public CreateTaskResult withMeta(Map<String, Object> meta) {
    return new CreateTaskResult(
        meta,
        resultType,
        taskId,
        status,
        statusMessage,
        createdAt,
        lastUpdatedAt,
        ttlMs,
        pollIntervalMs);
  }
}
