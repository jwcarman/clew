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

package org.jwcarman.clew.engine.task.wire;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.jwcarman.clew.engine.task.TaskInput;
import org.jwcarman.clew.engine.task.TaskPhase;
import org.jwcarman.clew.engine.task.TaskRecord;
import org.jwcarman.clew.engine.task.TaskSettings;
import org.jwcarman.clew.engine.task.TaskState;
import org.jwcarman.clew.model.elicitation.ElicitRequest;
import org.jwcarman.clew.model.task.CreateTaskResult;
import org.jwcarman.clew.model.task.GetTaskResult;
import org.jwcarman.clew.model.task.TaskStatus;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Describes a task to its client: the {@code CreateTaskResult} that answers the call that started
 * it and the {@code GetTaskResult} of {@code tasks/get}.
 *
 * <p>Timestamps are ISO-8601 in UTC, {@code ttlMs} is the task's ttl and {@code pollIntervalMs}
 * this node's {@code clew.tasks.poll-interval}, both in whole milliseconds. The record's trees are
 * read, never changed: each result is a new tree.
 */
public final class TaskResults {

  private final ObjectMapper wire;

  /**
   * Creates the results.
   *
   * @param wire clew's own mapper, which writes the results
   */
  public TaskResults(ObjectMapper wire) {
    this.wire = Objects.requireNonNull(wire, "wire");
  }

  /**
   * The {@code CreateTaskResult} of a task.
   *
   * @param task the task
   * @param settings gives the poll interval
   * @return the result, written by the wire mapper
   */
  public JsonNode created(TaskRecord task, TaskSettings settings) {
    TaskPhase phase = task.phase();
    CreateTaskResult result =
        CreateTaskResult.of(
                task.taskId(),
                phase.state().wireName(),
                timestamp(task.request().createdAt()),
                timestamp(phase.lastUpdatedAt()),
                task.request().ttl().toMillis())
            .withStatusMessage(phase.statusMessage())
            .withPollIntervalMs(settings.pollInterval().toMillis());
    return wire.valueToTree(result);
  }

  /**
   * The {@code GetTaskResult} of a task: an {@code input_required} task carries its pending request
   * under its key, a completed one its {@code CallToolResult} and a failed one its JSON-RPC error.
   *
   * @param task the task
   * @param settings gives the poll interval
   * @return the result, written by the wire mapper
   */
  public JsonNode detailed(TaskRecord task, TaskSettings settings) {
    TaskPhase phase = task.phase();
    // A payload sets its own status, so the base is payload-free.
    String base = phase.state() == TaskState.CANCELLED ? TaskStatus.CANCELLED : TaskStatus.WORKING;
    GetTaskResult result =
        GetTaskResult.of(
                task.taskId(),
                base,
                timestamp(task.request().createdAt()),
                timestamp(phase.lastUpdatedAt()),
                task.request().ttl().toMillis())
            .withStatusMessage(phase.statusMessage())
            .withPollIntervalMs(settings.pollInterval().toMillis());
    GetTaskResult detailed =
        switch (phase.state()) {
          case INPUT_REQUIRED -> result.withInputRequests(inputRequests(task.input()));
          case COMPLETED -> result.withResult(members(phase.outcome()));
          case FAILED -> result.withError(members(phase.outcome()));
          case WORKING, CANCELLED -> result;
        };
    return wire.valueToTree(detailed);
  }

  private Map<String, ElicitRequest> inputRequests(TaskInput input) {
    return Map.of(
        input.pendingKey(), wire.treeToValue(input.pendingRequest(), ElicitRequest.class));
  }

  /** The members of an object tree, each value the record's own node, written as it is. */
  private static Map<String, Object> members(JsonNode object) {
    Map<String, Object> members = new LinkedHashMap<>();
    object.properties().forEach(member -> members.put(member.getKey(), member.getValue()));
    return members;
  }

  private static String timestamp(Instant instant) {
    return DateTimeFormatter.ISO_INSTANT.format(instant);
  }
}
