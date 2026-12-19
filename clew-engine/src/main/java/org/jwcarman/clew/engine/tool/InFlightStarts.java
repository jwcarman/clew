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
package org.jwcarman.clew.engine.tool;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The task starts this node has in flight: reserved before the active-task caps are counted, and
 * released once the create has returned or thrown. Counted per owner and in all, so a start on this
 * node adds those ahead of it to what the store counts, and concurrent starts on one node never
 * pass a cap together. Nothing here waits: a reservation is one atomic update of each counter.
 *
 * <p>Why this holds: of two starts on this node, the later reservation either sees the earlier one
 * still held, or the earlier one released after its create returned, and its count, made after the
 * reservation, sees that create. A start whose create has already landed may be counted twice, by
 * the store and here, which only makes a check near the cap conservative.
 *
 * <p>Owners compare exactly; null, the anonymous owner, is an owner of its own. An owner's entry is
 * removed when its last reservation is released.
 */
final class InFlightStarts {

  /** An owner as a map key; null is the anonymous owner. */
  private record Owner(String key) {}

  private final AtomicInteger total = new AtomicInteger();
  private final ConcurrentHashMap<Owner, Integer> byOwner = new ConcurrentHashMap<>();

  /**
   * Reserves a start for {@code owner}; close the reservation once the create has returned or
   * thrown.
   *
   * @param owner the task's owner, or null for the anonymous owner
   * @return the reservation, with how many starts were already in flight
   */
  Reservation reserve(String owner) {
    Owner key = new Owner(owner);
    int heldByOwner = byOwner.merge(key, 1, Integer::sum);
    int heldInAll = total.incrementAndGet();
    return new Reservation(key, heldByOwner - 1, heldInAll - 1);
  }

  /** How many starts are in flight in all. */
  int total() {
    return total.get();
  }

  /** How many starts are in flight for {@code owner}. */
  int held(String owner) {
    return byOwner.getOrDefault(new Owner(owner), 0);
  }

  /** How many owners have a start in flight. */
  int owners() {
    return byOwner.size();
  }

  private void release(Owner key) {
    byOwner.computeIfPresent(key, (owner, held) -> held == 1 ? null : held - 1);
    total.decrementAndGet();
  }

  /** One start in flight; closing it releases it, once. */
  final class Reservation implements AutoCloseable {

    private final Owner key;
    private final int ownerAhead;
    private final int totalAhead;
    private boolean released;

    private Reservation(Owner key, int ownerAhead, int totalAhead) {
      this.key = key;
      this.ownerAhead = ownerAhead;
      this.totalAhead = totalAhead;
    }

    /** How many starts of the same owner were in flight when this one was reserved. */
    int ownerAhead() {
      return ownerAhead;
    }

    /** How many starts were in flight in all when this one was reserved. */
    int totalAhead() {
      return totalAhead;
    }

    @Override
    public void close() {
      if (!released) {
        released = true;
        release(key);
      }
    }
  }
}
