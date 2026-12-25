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

import java.time.Duration;

/**
 * Runs the {@link TaskRunner}'s two schedules: its lease renewals, and its search for abandoned
 * tasks. Neither may hold up the other, so that a slow search costs no lease: run each {@link
 * #every} call's ticks on a thread of its own. The scheduler behind it owns that thread: it logs
 * whatever a tick throws, an {@link Error} included, and runs the next tick as scheduled.
 */
@FunctionalInterface
public interface Heartbeat {

  /**
   * Runs {@code tick} every {@code interval}, each run starting a fixed delay after the previous
   * one ends, until the returned handle is closed.
   *
   * @param interval the delay before the first run and between the end of a run and the next
   * @param tick what each run does
   * @return the handle that stops the runs
   */
  Handle every(Duration interval, Runnable tick);

  /** Stops the runs of one {@link #every} call; a run already started finishes. */
  @FunctionalInterface
  interface Handle extends AutoCloseable {

    /** Stops the runs. Closing a closed handle does nothing. */
    @Override
    void close();
  }
}
