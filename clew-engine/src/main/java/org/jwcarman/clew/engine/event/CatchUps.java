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
package org.jwcarman.clew.engine.event;

import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Bounds how many streams of this node read the store at the same time. After a restart thousands
 * of clients come back at once, and each may have to read; the store's connections are also the
 * application's. Streams wait their turn in the order in which they asked.
 *
 * <p>A stream asks for each read and does not block meanwhile: it goes on with its heartbeats, and
 * is woken when its turn has come.
 */
final class CatchUps {

  private static final Logger LOG = LoggerFactory.getLogger(CatchUps.class);

  /** How long the streams wait with no read ending before that is logged. */
  private static final Duration TOO_LONG = Duration.ofSeconds(10);

  private final int most;
  private final StreamTime time;

  /** Guards the fields that follow, and those of the turns. */
  private final ReentrantLock lock = new ReentrantLock();

  private final LinkedHashSet<Turn> waiting = new LinkedHashSet<>();
  private int free;

  /** When a read was last allowed. */
  private long lastAllowed;

  /** Whether it has been logged that no read ends. */
  private boolean stuck;

  /**
   * Allows reads.
   *
   * @param most how many at the same time
   * @param time the time to go by
   */
  CatchUps(int most, StreamTime time) {
    this.most = most;
    this.free = most;
    this.time = time;
  }

  /**
   * Returns a stream's turns, of which it has or awaits none yet.
   *
   * @param wake wakes the stream; callable from any thread
   */
  Turn turn(Runnable wake) {
    return new Turn(wake);
  }

  /** One stream's turn to read, again and again. Only its stream calls it. */
  final class Turn implements AutoCloseable {

    private final Runnable wake;
    private boolean allowed;

    private Turn(Runnable wake) {
      this.wake = wake;
    }

    /** Returns whether the stream may read now; if not, it is in the queue and will be woken. */
    boolean request() {
      lock.lock();
      try {
        if (!allowed) {
          // Someone in the queue means that none is free.
          if (free > 0) {
            free--;
            allow(this);
          } else {
            waiting.add(this);
            logIfStuck();
          }
        }
        return allowed;
      } finally {
        lock.unlock();
      }
    }

    /**
     * Lets the next one read first if this stream was allowed to, and keeps the first place in the
     * queue: for when the stream has something to do that may take long.
     */
    void putOff() {
      lock.lock();
      try {
        if (allowed) {
          boolean othersWait = !waiting.isEmpty();
          passOn();
          if (othersWait) {
            waiting.addFirst(this);
          }
        }
      } finally {
        lock.unlock();
      }
    }

    /** Gives the turn back, or leaves the queue; does nothing if the stream has and awaits none. */
    @Override
    public void close() {
      lock.lock();
      try {
        waiting.remove(this);
        if (allowed) {
          passOn();
        }
      } finally {
        lock.unlock();
      }
    }

    private void passOn() {
      allowed = false;
      if (stuck) {
        stuck = false;
        LOG.info("Streams can read the store again");
      }
      if (waiting.isEmpty()) {
        free++;
      } else {
        Turn next = waiting.removeFirst();
        allow(next);
        next.wake.run();
      }
    }
  }

  private void allow(Turn turn) {
    turn.allowed = true;
    lastAllowed = time.nanos();
  }

  private void logIfStuck() {
    if (!stuck && time.nanos() - lastAllowed > TOO_LONG.toNanos()) {
      stuck = true;
      LOG.warn(
          "Streams that have to read the store have waited more than {} seconds for one of the {}"
              + " reads that may run at the same time (clew.events.push.max-catch-ups) to end;"
              + " until one does, only streams that need no read get events",
          TOO_LONG.toSeconds(),
          most);
    }
  }
}
