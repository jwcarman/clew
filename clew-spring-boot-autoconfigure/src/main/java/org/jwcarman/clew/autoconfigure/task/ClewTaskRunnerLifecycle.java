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
package org.jwcarman.clew.autoconfigure.task;

import java.util.concurrent.atomic.AtomicReference;
import org.jwcarman.clew.engine.task.TaskRunner;
import org.springframework.context.SmartLifecycle;

/**
 * Closes the task runner while the context stops, so that it releases its leases while the task
 * store can still reach its backend. Lifecycle beans stop before any bean is destroyed, and some
 * stores depend on one: Spring Data Redis's connection factory stops in phase 0. This one stops in
 * an earlier stop phase than that, and after the web server, so no request reaches the runner once
 * it has closed. The runner is lazy: this bean never creates it, and closes it only if it was
 * created.
 */
public final class ClewTaskRunnerLifecycle implements SmartLifecycle {

  /** Stops after the web server (phase {@code DEFAULT_PHASE - 2048}) and before phase 0. */
  static final int PHASE = SmartLifecycle.DEFAULT_PHASE - 4096;

  private final AtomicReference<TaskRunner> runner = new AtomicReference<>();
  private volatile boolean running;

  /** Takes on the runner once it is created. */
  public void manage(TaskRunner created) {
    runner.set(created);
  }

  @Override
  public void start() {
    running = true;
  }

  @Override
  public void stop() {
    running = false;
    TaskRunner created = runner.get();
    if (created != null) {
      created.close();
    }
  }

  @Override
  public boolean isRunning() {
    return running;
  }

  @Override
  public int getPhase() {
    return PHASE;
  }
}
