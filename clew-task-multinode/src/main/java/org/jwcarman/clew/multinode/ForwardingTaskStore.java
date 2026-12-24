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
package org.jwcarman.clew.multinode;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.jwcarman.clew.engine.task.ActiveCounts;
import org.jwcarman.clew.engine.task.Lease;
import org.jwcarman.clew.engine.task.TaskRecord;
import org.jwcarman.clew.engine.task.TaskState;
import org.jwcarman.clew.engine.task.TaskStore;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;

/**
 * A store that passes every call on to another one, the {@linkplain #delegate() delegate}. A test
 * wrapper extends it and overrides only the calls it hooks.
 */
class ForwardingTaskStore implements TaskStore {

  private final TaskStore delegate;

  ForwardingTaskStore(TaskStore delegate) {
    this.delegate = delegate;
  }

  /** The store each call is passed on to, looked up once per call. */
  protected TaskStore delegate() {
    return delegate;
  }

  @Override
  public TaskRecord create(TaskRecord initial) {
    return delegate().create(initial);
  }

  @Override
  public Optional<TaskRecord> get(String taskId) {
    return delegate().get(taskId);
  }

  @Override
  public Optional<TaskRecord> claim(String taskId, Lease lease, Instant now) {
    return delegate().claim(taskId, lease, now);
  }

  @Override
  public boolean renewLease(String taskId, Lease held, Lease next) {
    return delegate().renewLease(taskId, held, next);
  }

  @Override
  public boolean recordJournal(String taskId, Lease held, ArrayNode journal) {
    return delegate().recordJournal(taskId, held, journal);
  }

  @Override
  public boolean reportStatus(String taskId, Lease held, String message, Instant now) {
    return delegate().reportStatus(taskId, held, message, now);
  }

  @Override
  public boolean settle(String taskId, Lease held, TaskState state, JsonNode outcome, Instant now) {
    return delegate().settle(taskId, held, state, outcome, now);
  }

  @Override
  public boolean awaitInput(
      String taskId,
      Lease held,
      String key,
      JsonNode pendingRequest,
      ArrayNode journal,
      Instant now) {
    return delegate().awaitInput(taskId, held, key, pendingRequest, journal, now);
  }

  @Override
  public Optional<TaskRecord> resume(
      String taskId, String owner, JsonNode inputResponses, Lease lease, Instant now) {
    return delegate().resume(taskId, owner, inputResponses, lease, now);
  }

  @Override
  public boolean cancel(String taskId, String owner, Instant now) {
    return delegate().cancel(taskId, owner, now);
  }

  @Override
  public ActiveCounts countActive(String owner, Instant now) {
    return delegate().countActive(owner, now);
  }

  @Override
  public List<String> abandoned(Instant now, int limit) {
    return delegate().abandoned(now, limit);
  }
}
