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
import java.util.Optional;
import org.jwcarman.clew.engine.task.ActiveCounts;
import org.jwcarman.clew.engine.task.Lease;
import org.jwcarman.clew.engine.task.TaskRecord;
import org.jwcarman.clew.engine.task.TaskState;
import org.jwcarman.clew.engine.task.TaskStore;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;

/**
 * A node's task store whose lease renewals wait at the node's {@value Probe#RENEWAL} gate before
 * they reach the store, as a heartbeat stalled by a long pause or a slow store would. Its
 * executions go on writing meanwhile, so once another node takes a task over they are zombie
 * writers; each journal write the store refuses is counted in {@link Probe} as a run of {@value
 * Probe#REFUSED_JOURNAL}. Everything else goes to the store as it is.
 */
final class StallingTaskStore implements TaskStore {

  private final String node;
  private final TaskStore store;

  StallingTaskStore(String node, TaskStore store) {
    this.node = node;
    this.store = store;
  }

  @Override
  public boolean renewLease(String taskId, Lease held, Lease next) {
    Probe.stallRenewal(node);
    return store.renewLease(taskId, held, next);
  }

  @Override
  public boolean recordJournal(String taskId, Lease held, ArrayNode journal) {
    boolean recorded = store.recordJournal(taskId, held, journal);
    if (!recorded) {
      Probe.ran(node, Probe.REFUSED_JOURNAL);
    }
    return recorded;
  }

  @Override
  public TaskRecord create(TaskRecord initial) {
    return store.create(initial);
  }

  @Override
  public Optional<TaskRecord> get(String taskId) {
    return store.get(taskId);
  }

  @Override
  public Optional<TaskRecord> claim(String taskId, Lease lease, Instant now) {
    return store.claim(taskId, lease, now);
  }

  @Override
  public Optional<TaskRecord> failAbandoned(String taskId, JsonNode error, Instant now) {
    return store.failAbandoned(taskId, error, now);
  }

  @Override
  public boolean releaseLease(String taskId, Lease held, Instant now) {
    return store.releaseLease(taskId, held, now);
  }

  @Override
  public boolean reportStatus(String taskId, Lease held, String message, Instant now) {
    return store.reportStatus(taskId, held, message, now);
  }

  @Override
  public boolean settle(String taskId, Lease held, TaskState state, JsonNode outcome, Instant now) {
    return store.settle(taskId, held, state, outcome, now);
  }

  @Override
  public boolean awaitInput(
      String taskId,
      Lease held,
      String key,
      JsonNode pendingRequest,
      ArrayNode journal,
      Instant now) {
    return store.awaitInput(taskId, held, key, pendingRequest, journal, now);
  }

  @Override
  public Optional<TaskRecord> resume(
      String taskId, String owner, JsonNode inputResponses, Lease lease, Instant now) {
    return store.resume(taskId, owner, inputResponses, lease, now);
  }

  @Override
  public boolean cancel(String taskId, String owner, Instant now) {
    return store.cancel(taskId, owner, now);
  }

  @Override
  public ActiveCounts countActive(String owner, Instant now) {
    return store.countActive(owner, now);
  }
}
