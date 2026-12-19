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
package org.jwcarman.clew.task.tck.memory;

import java.time.Clock;
import java.time.Duration;
import org.jwcarman.clew.api.TakeoverPolicy;
import org.jwcarman.clew.engine.task.InMemoryTaskStore;
import org.jwcarman.clew.engine.task.TaskRecord;
import org.jwcarman.clew.engine.task.TaskRequest;
import org.jwcarman.clew.engine.task.TaskStore;
import org.jwcarman.clew.task.tck.TaskStoreContract;
import tools.jackson.databind.node.JsonNodeFactory;

class InMemoryTaskStoreContractTest extends TaskStoreContract {

  private final MovableClock clock = new MovableClock(Clock.systemUTC().instant());
  private final TaskStore store = new InMemoryTaskStore(clock);

  @Override
  protected TaskStore store() {
    return store;
  }

  @Override
  protected Clock clock() {
    return clock;
  }

  /**
   * The store sweeps on a create at least a minute after its last sweep: the clock moves on a
   * minute, and a task of no one's is created.
   */
  @Override
  protected void sweep() {
    clock.advance(Duration.ofMinutes(1));
    JsonNodeFactory nodes = JsonNodeFactory.instance;
    TaskRequest request =
        new TaskRequest(
            "sweeper",
            nodes.objectNode(),
            null,
            null,
            nodes.objectNode(),
            TakeoverPolicy.RESUME,
            clock.instant(),
            Duration.ofHours(1));
    store.create(TaskRecord.of("sweeper", "exec-sweeper", request, nodes.arrayNode()));
  }
}
