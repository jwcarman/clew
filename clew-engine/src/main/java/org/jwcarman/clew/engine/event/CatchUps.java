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
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Bounds how many streams of this node read the store at the same time. After a restart thousands
 * of clients come back at once, and each may have to read; the store's connections are also the
 * application's.
 *
 * <p>A stream asks for each read. If it may not read yet it is in a queue, and goes on with its
 * other work. It is given a turn only in its sleep: a stream that writes to a client that does not
 * read, or waits for the application's code, would keep the turn from the others. So the queue may
 * have streams although reads are free; they keep their places.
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
    private boolean asleep;
    private boolean allowed;

    private Turn(Runnable wake) {
      this.wake = wake;
    }

    /**
     * Returns whether the stream may read, which it then does before anything else. If not, it is
     * in the queue.
     */
    boolean request() {
      lock.lock();
      try {
        if (!allowed) {
          // If one is free, nobody in the queue sleeps: a sleeper would have been given it.
          if (free > 0) {
            allow();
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

    /** From now on the stream, if it is in the queue, may be given a turn, and is woken by it. */
    void fallAsleep() {
      lock.lock();
      try {
        asleep = true;
        giveOut();
      } finally {
        lock.unlock();
      }
    }

    /**
     * From now on the stream is not given a turn.
     *
     * @return whether it has been given one: then it reads, or closes this, before anything else
     */
    boolean wakeUp() {
      lock.lock();
      try {
        asleep = false;
        return allowed;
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
          allowed = false;
          free++;
          if (stuck) {
            stuck = false;
            LOG.info("Streams can read the store again");
          }
          giveOut();
        }
      } finally {
        lock.unlock();
      }
    }

    /** Gives what is free to the first in the queue that sleep. */
    private void giveOut() {
      while (free > 0) {
        Optional<Turn> next = waiting.stream().filter(turn -> turn.asleep).findFirst();
        if (next.isEmpty()) {
          return;
        }
        next.get().allow();
        next.get().wake.run();
      }
    }

    private void allow() {
      waiting.remove(this);
      free--;
      allowed = true;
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
}
