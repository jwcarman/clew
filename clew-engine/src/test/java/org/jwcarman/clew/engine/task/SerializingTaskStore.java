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
import java.util.Optional;
import java.util.function.UnaryOperator;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * A store that behaves like a durable one: every record goes in and comes out through {@link
 * TaskFields}, so no caller sees the tree it wrote.
 */
final class SerializingTaskStore implements TaskStore {

  private final InMemoryTaskStore delegate;

  SerializingTaskStore(Clock clock) {
    this.delegate = new InMemoryTaskStore(clock);
  }

  @Override
  public TaskRecord create(TaskRecord initial) {
    return roundTrip(delegate.create(roundTrip(initial)));
  }

  @Override
  public Optional<TaskRecord> get(String taskId) {
    return delegate.get(taskId).map(SerializingTaskStore::roundTrip);
  }

  @Override
  public Optional<TaskRecord> update(String taskId, UnaryOperator<TaskRecord> mutation) {
    return delegate
        .update(taskId, current -> roundTrip(mutation.apply(roundTrip(current))))
        .map(SerializingTaskStore::roundTrip);
  }

  private static TaskRecord roundTrip(TaskRecord task) {
    TaskRequest request = task.request();
    TaskRequest sentRequest =
        new TaskRequest(
            request.toolName(),
            through(request.arguments()),
            (ObjectNode) through(request.clientCapabilities()),
            request.principal(),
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
        task.lease());
  }

  private static JsonNode through(JsonNode tree) {
    return tree == null ? null : TaskJson.read(TaskJson.write(tree));
  }
}
