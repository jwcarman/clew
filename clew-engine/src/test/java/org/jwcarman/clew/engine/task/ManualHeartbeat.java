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
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A heartbeat that runs nothing by itself: {@link #beat()} runs every tick not yet closed, once, on
 * the calling thread. Unlike a real scheduler, it lets what a tick throws reach its caller.
 */
final class ManualHeartbeat implements Heartbeat {

  private final List<Run> runs = new CopyOnWriteArrayList<>();

  /** Runs every tick whose handle is open, once. */
  void beat() {
    for (Run run : runs) {
      if (!run.closed) {
        run.tick.run();
      }
    }
  }

  /** The interval of each tick registered so far. */
  List<Duration> intervals() {
    return runs.stream().map(run -> run.interval).toList();
  }

  /** Whether every tick registered so far has had its handle closed. */
  boolean allClosed() {
    return runs.stream().allMatch(run -> run.closed);
  }

  @Override
  public Handle every(Duration interval, Runnable tick) {
    Run run = new Run(interval, tick);
    runs.add(run);
    return () -> run.closed = true;
  }

  /** One registered tick and whether its handle was closed. */
  private static final class Run {

    private final Duration interval;
    private final Runnable tick;
    private volatile boolean closed;

    Run(Duration interval, Runnable tick) {
      this.interval = interval;
      this.tick = tick;
    }
  }
}
