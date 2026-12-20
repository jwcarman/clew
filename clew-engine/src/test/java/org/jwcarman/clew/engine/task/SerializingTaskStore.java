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

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * A store that behaves like a durable one: every tree goes in and every record comes out through
 * {@link TaskJson} text, so no caller sees the tree it wrote.
 */
final class SerializingTaskStore extends ForwardingTaskStore {

  SerializingTaskStore(Clock clock) {
    super(new InMemoryTaskStore(clock));
  }

  @Override
  public TaskRecord create(TaskRecord initial) {
    return roundTrip(super.create(roundTrip(initial)));
  }

  @Override
  public Optional<TaskRecord> get(String taskId) {
    return super.get(taskId).map(SerializingTaskStore::roundTrip);
  }

  @Override
  public Optional<TaskRecord> claim(String taskId, Lease lease, Instant now) {
    return super.claim(taskId, lease, now).map(SerializingTaskStore::roundTrip);
  }

  @Override
  public boolean recordJournal(String taskId, Lease held, ArrayNode journal) {
    return super.recordJournal(taskId, held, (ArrayNode) through(journal));
  }

  @Override
  public boolean settle(String taskId, Lease held, TaskState state, JsonNode outcome, Instant now) {
    return super.settle(taskId, held, state, through(outcome), now);
  }

  @Override
  public boolean awaitInput(
      String taskId,
      Lease held,
      String key,
      JsonNode pendingRequest,
      ArrayNode journal,
      Instant now) {
    return super.awaitInput(
        taskId, held, key, through(pendingRequest), (ArrayNode) through(journal), now);
  }

  @Override
  public Optional<TaskRecord> resume(
      String taskId, String owner, JsonNode inputResponses, Lease lease, Instant now) {
    return super.resume(taskId, owner, through(inputResponses), lease, now)
        .map(SerializingTaskStore::roundTrip);
  }

  private static TaskRecord roundTrip(TaskRecord task) {
    TaskRequest request = task.request();
    TaskRequest sentRequest =
        new TaskRequest(
            request.toolName(),
            through(request.arguments()),
            (ObjectNode) through(request.clientCapabilities()),
            request.owner(),
            (ObjectNode) through(request.attributes()),
            request.onTakeover(),
            request.createdAt(),
            request.ttl());
    TaskPhase phase = task.phase();
    TaskPhase sentPhase =
        new TaskPhase(
            phase.state(), phase.statusMessage(), phase.lastUpdatedAt(), through(phase.outcome()));
    TaskInput input = task.input();
    TaskInput sentInput =
        input == null
            ? null
            : new TaskInput(
                input.pendingKey(),
                through(input.pendingRequest()),
                through(input.inputResponses()));
    return new TaskRecord(
        task.taskId(),
        task.executionId(),
        sentRequest,
        sentPhase,
        (ArrayNode) through(task.journal()),
        sentInput,
        task.lease(),
        task.attempts());
  }

  private static JsonNode through(JsonNode tree) {
    return tree == null ? null : TaskJson.read(TaskJson.write(tree));
  }
}
