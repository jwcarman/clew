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
package org.jwcarman.clew.http;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Connects a request's handler thread to the container's disconnect callbacks.
 *
 * <p>The handler thread calls {@link #bind()} before it runs the engine and {@link #finish()} when
 * it is done. Container threads call {@link #close()} when the client goes away. Neither side
 * locks: {@code bind} publishes the thread and then reads the closed flag, while {@code close} sets
 * the flag and then reads the thread, so whichever happens second sees the other and the handler is
 * always interrupted.
 */
final class RequestLifecycle {

  private final AtomicReference<Thread> handler = new AtomicReference<>();
  private final AtomicBoolean closed = new AtomicBoolean();
  private final AtomicBoolean timedOut = new AtomicBoolean();
  private final AtomicBoolean finished = new AtomicBoolean();

  /** Records the calling thread as the handler; interrupts it at once if already closed. */
  void bind() {
    handler.set(Thread.currentThread());
    if (closed.get()) {
      Thread.currentThread().interrupt();
    }
  }

  /** Marks the handler done, so a later close no longer interrupts its thread. */
  void finish() {
    finished.set(true);
  }

  /** Marks the request closed and, the first time only, interrupts the running handler thread. */
  void close() {
    close(false);
  }

  /**
   * Closes the request because it ran out of time. It is remembered as a time out only if this call
   * is the one that closes the request: the first cause wins.
   */
  void timeOut() {
    close(true);
  }

  private void close(boolean byTimeOut) {
    if (closed.getAndSet(true)) {
      return;
    }
    timedOut.set(byTimeOut);
    Thread thread = handler.get();
    if (thread != null && !finished.get()) {
      thread.interrupt();
    }
  }

  /** Returns whether the client has gone away or the request has been closed. */
  boolean isClosed() {
    return closed.get();
  }

  /** Returns whether the request was closed because it ran out of time. */
  boolean isTimedOut() {
    return timedOut.get();
  }
}
