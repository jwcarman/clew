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
package org.jwcarman.clew.engine.internal;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;
import tools.jackson.databind.JsonNode;

/**
 * The requests running on this node that a {@code notifications/cancelled} may stop, keyed by the
 * authenticated principal and the request id.
 *
 * <p>This map is the one documented exception to clew's statelessness rule. It holds no data a
 * request needs: it only points at running threads, an entry lives exactly as long as its request
 * runs, and losing it loses nothing but the chance to cancel. A request with no principal is never
 * registered, because request ids are small integers any client could guess (Decision 8). Ids
 * compare by their JSON text, so {@code 1} and {@code "1"} are different requests.
 *
 * <p>The principal is the name the transport reports ({@code Principal.getName()} on HTTP). Callers
 * whose names are equal share one cancel scope, so a deployment whose principal names are not
 * unique per user lets those users cancel each other's requests.
 *
 * <p>No locks: a {@link ConcurrentHashMap} holds the entries and each entry's state moves by
 * compare-and-set. A cancel that wins the race against the request's end interrupts the thread
 * before {@link Registration#close()} returns, so an interrupt never lands after the request has
 * finished.
 */
public final class InFlightRequests {

  private static final int RUNNING = 0;
  private static final int INTERRUPTING = 1;
  private static final int CANCELLED = 2;
  private static final int CLOSED = 3;

  private static final Registration UNREGISTERED = new Registration(null, null, null);

  private final ConcurrentMap<Key, Registration> entries = new ConcurrentHashMap<>();

  private record Key(String principal, String id) {

    static Key of(String principal, JsonNode id) {
      return new Key(principal, id.toString());
    }
  }

  /**
   * Registers the calling thread as running request {@code id} for {@code principal}. A null
   * principal, or an id already registered for that principal, registers nothing cancellable.
   */
  public Registration register(String principal, JsonNode id) {
    if (principal == null || id == null) {
      return UNREGISTERED;
    }
    Key key = Key.of(principal, id);
    Registration registration = new Registration(this, key, Thread.currentThread());
    return entries.putIfAbsent(key, registration) == null ? registration : UNREGISTERED;
  }

  /**
   * Cancels request {@code id} of {@code principal}: marks its registration and interrupts its
   * thread. Returns whether a running request was found; a null principal never finds one.
   */
  public boolean cancel(String principal, JsonNode id) {
    if (principal == null || id == null) {
      return false;
    }
    Registration registration = entries.get(Key.of(principal, id));
    return registration != null && registration.cancel();
  }

  /** Returns how many requests are registered. */
  public int size() {
    return entries.size();
  }

  /** One registered request; closing it ends the registration. */
  public static final class Registration implements AutoCloseable {

    private final InFlightRequests owner;
    private final Key key;
    private final Thread thread;
    private final AtomicInteger state = new AtomicInteger(RUNNING);

    private Registration(InFlightRequests owner, Key key, Thread thread) {
      this.owner = owner;
      this.key = key;
      this.thread = thread;
    }

    /**
     * Returns whether a cancel reached this request while it ran. True from the moment the cancel
     * starts interrupting, so a thread woken by that interrupt already sees it.
     */
    public boolean cancelRequested() {
      int current = state.get();
      return current == INTERRUPTING || current == CANCELLED;
    }

    private boolean cancel() {
      if (!state.compareAndSet(RUNNING, INTERRUPTING)) {
        return false;
      }
      thread.interrupt();
      state.set(CANCELLED);
      return true;
    }

    /**
     * Ends the registration, so no later cancel reaches the thread. If a cancel is interrupting the
     * thread right now, waits the few instructions until it has.
     */
    @Override
    public void close() {
      if (owner == null) {
        return;
      }
      while (!state.compareAndSet(RUNNING, CLOSED) && state.get() == INTERRUPTING) {
        // Yield rather than spin, so a virtual thread gives up its carrier while it waits.
        Thread.yield();
      }
      owner.entries.remove(key, this);
    }
  }
}
