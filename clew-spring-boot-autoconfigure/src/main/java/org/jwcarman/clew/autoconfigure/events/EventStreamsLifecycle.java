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

package org.jwcarman.clew.autoconfigure.events;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.jwcarman.clew.engine.event.EventStreams;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.SmartLifecycle;

/**
 * Ends the open event streams when the context stops. It does so before the web server's graceful
 * shutdown, which would wait for them as for any request, and while the event store still works.
 */
final class EventStreamsLifecycle implements SmartLifecycle {

  /** Above the web server's graceful shutdown, at {@code DEFAULT_PHASE - 1024}: stops first. */
  static final int PHASE = DEFAULT_PHASE - 512;

  /** The longest wait for the streams' last messages: a client may have stopped reading. */
  private static final Duration GRACE = Duration.ofSeconds(5);

  private final ObjectProvider<EventStreams> streams;

  /** The streams while the context runs, else null. */
  private final AtomicReference<EventStreams> running = new AtomicReference<>();

  /** Creates the lifecycle; the streams are asked for when all singletons exist. */
  EventStreamsLifecycle(ObjectProvider<EventStreams> streams) {
    this.streams = streams;
  }

  @Override
  public void start() {
    EventStreams started = streams.getObject();
    started.start();
    running.set(started);
  }

  @Override
  public void stop() {
    EventStreams stopping = running.getAndSet(null);
    if (stopping != null) {
      try {
        stopping.shutdown(GRACE);
      } catch (InterruptedException _) {
        Thread.currentThread().interrupt();
      }
    }
  }

  @Override
  public boolean isRunning() {
    return running.get() != null;
  }

  @Override
  public int getPhase() {
    return PHASE;
  }
}
