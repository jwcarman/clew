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
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.jwcarman.clew.model.ResultType;
import org.jwcarman.clew.model.elicitation.ElicitRequest;

/**
 * Spec type {@code DetailedTask} as returned by {@code tasks/get}: a task with its status-specific
 * payload inlined.
 *
 * <p>{@code result} and {@code error} are plain maps, like {@code _meta}, so the model needs no
 * JSON tree type.
 *
 * <p>{@link #of} builds a task with no payload, which is valid only for the {@code working} and
 * {@code cancelled} statuses. {@link #withInputRequests}, {@link #withResult} and {@link
 * #withError} each return a copy that carries that payload and the status it belongs to ({@code
 * input_required}, {@code completed} and {@code failed}), with the other payloads cleared. {@code
 * ttlMs} is required but nullable, so it is written as {@code null} when unlimited. In short,
 * {@code of} makes payload-free tasks and the {@code with} payload methods set the matching status.
 * The canonical constructor rejects a {@code resultType} other than {@code complete}, an unknown
 * {@code status}, {@code inputRequests} unless the status is {@code input_required} (where they are
 * required and non-empty), {@code result} unless {@code completed} (where it is required) and
 * {@code error} unless {@code failed} (where it is required).
 */
@JsonInclude(Include.NON_NULL)
public record GetTaskResult(
    @JsonProperty("_meta") Map<String, Object> meta,
    String resultType,
    String taskId,
    String status,
    String statusMessage,
    String createdAt,
    String lastUpdatedAt,
    @JsonInclude(Include.ALWAYS) Long ttlMs,
    Long pollIntervalMs,
    Map<String, ElicitRequest> inputRequests,
    Map<String, Object> result,
    Map<String, Object> error) {

  /** Rejects a payload that does not match the status, and a missing one that the status needs. */
  public GetTaskResult {
    if (!ResultType.COMPLETE.equals(resultType)) {
      throw new IllegalArgumentException("resultType must be 'complete' but was: " + resultType);
    }
    if (!TaskStatus.isKnown(status)) {
      throw new IllegalArgumentException("Unknown task status: " + status);
    }
    boolean inputRequired = TaskStatus.INPUT_REQUIRED.equals(status);
    if (inputRequired && (inputRequests == null || inputRequests.isEmpty())) {
      throw new IllegalArgumentException("An input_required task needs inputRequests");
    }
    if (!inputRequired && inputRequests != null) {
      throw new IllegalArgumentException("inputRequests is only allowed when input_required");
    }
    requirePayload(TaskStatus.COMPLETED, "result", status, result);
    requirePayload(TaskStatus.FAILED, "error", status, error);
  }

  private static void requirePayload(
      String owner, String name, String status, Map<String, Object> payload) {
    if (owner.equals(status) && payload == null) {
      throw new IllegalArgumentException("A " + owner + " task needs " + name);
    }
    if (!owner.equals(status) && payload != null) {
      throw new IllegalArgumentException(name + " is only allowed when " + owner);
    }
  }

  /**
   * Returns a task with the required members and no payload; the status must be {@code working} or
   * {@code cancelled}. {@code ttlMs} may be null for unlimited.
   */
  public static GetTaskResult of(
      String taskId, String status, String createdAt, String lastUpdatedAt, Long ttlMs) {
    Objects.requireNonNull(taskId, "taskId");
    Objects.requireNonNull(createdAt, "createdAt");
    Objects.requireNonNull(lastUpdatedAt, "lastUpdatedAt");
    return new GetTaskResult(
        null,
        ResultType.COMPLETE,
        taskId,
        status,
        null,
        createdAt,
        lastUpdatedAt,
        ttlMs,
        null,
        null,
        null,
        null);
  }

  /** Returns a copy with the given {@code statusMessage}. */
  public GetTaskResult withStatusMessage(String statusMessage) {
    return new GetTaskResult(
        meta,
        resultType,
        taskId,
        status,
        statusMessage,
        createdAt,
        lastUpdatedAt,
        ttlMs,
        pollIntervalMs,
        inputRequests,
        result,
        error);
  }

  /** Returns a copy with the given {@code pollIntervalMs}. */
  public GetTaskResult withPollIntervalMs(Long pollIntervalMs) {
    return new GetTaskResult(
        meta,
        resultType,
        taskId,
        status,
        statusMessage,
        createdAt,
        lastUpdatedAt,
        ttlMs,
        pollIntervalMs,
        inputRequests,
        result,
        error);
  }

  /** Returns a copy with the given {@code _meta}. */
  public GetTaskResult withMeta(Map<String, Object> meta) {
    return new GetTaskResult(
        meta,
        resultType,
        taskId,
        status,
        statusMessage,
        createdAt,
        lastUpdatedAt,
        ttlMs,
        pollIntervalMs,
        inputRequests,
        result,
        error);
  }

  /** Returns an {@code input_required} copy with the given requests, kept in order. */
  public GetTaskResult withInputRequests(Map<String, ElicitRequest> inputRequests) {
    Objects.requireNonNull(inputRequests, "inputRequests");
    return withPayload(
        TaskStatus.INPUT_REQUIRED,
        Collections.unmodifiableMap(new LinkedHashMap<>(inputRequests)),
        null,
        null);
  }

  /** Returns a {@code completed} copy carrying the given result. */
  public GetTaskResult withResult(Map<String, Object> result) {
    Objects.requireNonNull(result, "result");
    return withPayload(TaskStatus.COMPLETED, null, copy(result), null);
  }

  /** Returns a {@code failed} copy carrying the given JSON-RPC error. */
  public GetTaskResult withError(Map<String, Object> error) {
    Objects.requireNonNull(error, "error");
    return withPayload(TaskStatus.FAILED, null, null, copy(error));
  }

  private static Map<String, Object> copy(Map<String, Object> payload) {
    return Collections.unmodifiableMap(new LinkedHashMap<>(payload));
  }

  private GetTaskResult withPayload(
      String newStatus,
      Map<String, ElicitRequest> requests,
      Map<String, Object> newResult,
      Map<String, Object> newError) {
    return new GetTaskResult(
        meta,
        resultType,
        taskId,
        newStatus,
        statusMessage,
        createdAt,
        lastUpdatedAt,
        ttlMs,
        pollIntervalMs,
        requests,
        newResult,
        newError);
  }
}
