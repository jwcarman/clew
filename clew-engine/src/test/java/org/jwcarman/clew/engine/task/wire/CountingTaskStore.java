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
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.jwcarman.clew.engine.task.ActiveCounts;
import org.jwcarman.clew.engine.task.Lease;
import org.jwcarman.clew.engine.task.TaskRecord;
import org.jwcarman.clew.engine.task.TaskState;
import org.jwcarman.clew.engine.task.TaskStore;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;

/** A store that counts the calls made to it, reads and writes apart, and passes them on. */
final class CountingTaskStore implements TaskStore {

  private final TaskStore delegate;
  private final AtomicInteger reads = new AtomicInteger();
  private final AtomicInteger writes = new AtomicInteger();

  CountingTaskStore(TaskStore delegate) {
    this.delegate = delegate;
  }

  /** How many calls were made, reads and writes alike. */
  int calls() {
    return reads.get() + writes.get();
  }

  /** How many calls that may change a task were made, whether or not they did. */
  int writes() {
    return writes.get();
  }

  @Override
  public TaskRecord create(TaskRecord initial) {
    writes.incrementAndGet();
    return delegate.create(initial);
  }

  @Override
  public Optional<TaskRecord> get(String taskId) {
    reads.incrementAndGet();
    return delegate.get(taskId);
  }

  @Override
  public Optional<TaskRecord> claim(String taskId, Lease lease, Instant now) {
    writes.incrementAndGet();
    return delegate.claim(taskId, lease, now);
  }

  @Override
  public Optional<TaskRecord> failAbandoned(String taskId, JsonNode error, Instant now) {
    writes.incrementAndGet();
    return delegate.failAbandoned(taskId, error, now);
  }

  @Override
  public boolean renewLease(String taskId, Lease held, Lease next) {
    writes.incrementAndGet();
    return delegate.renewLease(taskId, held, next);
  }

  @Override
  public boolean releaseLease(String taskId, Lease held, Instant now) {
    writes.incrementAndGet();
    return delegate.releaseLease(taskId, held, now);
  }

  @Override
  public boolean recordJournal(String taskId, Lease held, ArrayNode journal) {
    writes.incrementAndGet();
    return delegate.recordJournal(taskId, held, journal);
  }

  @Override
  public boolean reportStatus(String taskId, Lease held, String message, Instant now) {
    writes.incrementAndGet();
    return delegate.reportStatus(taskId, held, message, now);
  }

  @Override
  public boolean settle(String taskId, Lease held, TaskState state, JsonNode outcome, Instant now) {
    writes.incrementAndGet();
    return delegate.settle(taskId, held, state, outcome, now);
  }

  @Override
  public boolean awaitInput(
      String taskId,
      Lease held,
      String key,
      JsonNode pendingRequest,
      ArrayNode journal,
      Instant now) {
    writes.incrementAndGet();
    return delegate.awaitInput(taskId, held, key, pendingRequest, journal, now);
  }

  @Override
  public Optional<TaskRecord> resume(
      String taskId, String owner, JsonNode inputResponses, Lease lease, Instant now) {
    writes.incrementAndGet();
    return delegate.resume(taskId, owner, inputResponses, lease, now);
  }

  @Override
  public boolean cancel(String taskId, String owner, Instant now) {
    writes.incrementAndGet();
    return delegate.cancel(taskId, owner, now);
  }

  @Override
  public ActiveCounts countActive(String owner, Instant now) {
    return delegate.countActive(owner, now);
  }
}
