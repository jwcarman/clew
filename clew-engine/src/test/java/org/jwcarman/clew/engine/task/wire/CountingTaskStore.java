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
import org.jwcarman.clew.engine.task.ForwardingTaskStore;
import org.jwcarman.clew.engine.task.TaskRecord;
import org.jwcarman.clew.engine.task.TaskStore;

/** A store that counts the calls made to it, reads and writes apart, and passes them on. */
final class CountingTaskStore extends ForwardingTaskStore {

  private final AtomicInteger calls = new AtomicInteger();
  private final AtomicInteger reads = new AtomicInteger();

  CountingTaskStore(TaskStore delegate) {
    super(delegate);
  }

  /** How many calls were made, reads and writes alike. */
  int calls() {
    return calls.get();
  }

  /** How many calls that may change a task were made, whether or not they did. */
  int writes() {
    return calls.get() - reads.get();
  }

  @Override
  protected TaskStore delegate() {
    calls.incrementAndGet();
    return super.delegate();
  }

  @Override
  public Optional<TaskRecord> get(String taskId) {
    reads.incrementAndGet();
    return super.get(taskId);
  }

  @Override
  public ActiveCounts countActive(String owner, Instant now) {
    reads.incrementAndGet();
    return super.countActive(owner, now);
  }
}
