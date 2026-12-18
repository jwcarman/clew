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

import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.jwcarman.clew.engine.ResponseSink;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;

/**
 * Per-request view of a {@link ResponseSink} that enforces "any notifications, then exactly one
 * response or one cancellation": nothing is accepted after a response or a cancellation, and only
 * the engine can report a cancellation ({@link #tryCancelled()}); {@link #cancelled()} always
 * throws for a handler.
 *
 * <p>It is bound to the thread that created it, the request thread. Calls from any other thread
 * throw {@link IllegalStateException}. That keeps the delegate single-threaded, so the contract
 * need not require a thread-safe sink, and it makes a check-then-act race between {@code notify}
 * and {@code respond} impossible without locks.
 */
public final class GuardedSink implements ResponseSink {

  private static final int OPEN = 0;
  private static final int RESPONDED = 1;
  private static final int CANCELLED = 2;

  private final ResponseSink delegate;
  private final Thread owner = Thread.currentThread();
  private final AtomicInteger state = new AtomicInteger(OPEN);
  private final BooleanSupplier cancelRequested;

  /** Wraps the transport's sink for one request; must be created on the request thread. */
  public GuardedSink(ResponseSink delegate) {
    this(delegate, () -> false);
  }

  /**
   * Wraps the transport's sink for one request whose cancel state {@code cancelRequested} reports;
   * must be created on the request thread.
   */
  public GuardedSink(ResponseSink delegate, BooleanSupplier cancelRequested) {
    this.delegate = delegate;
    this.cancelRequested = cancelRequested;
  }

  @Override
  public void notify(JsonRpcNotification n) {
    requireOwner();
    if (state.get() != OPEN) {
      throw ended();
    }
    delegate.notify(n);
  }

  @Override
  public void respond(JsonRpcResponse r) {
    requireOwner();
    if (!tryRespond(r)) {
      throw ended();
    }
  }

  /** Sends the response unless the request already ended; returns whether this call sent it. */
  public boolean tryRespond(JsonRpcResponse r) {
    requireOwner();
    if (!state.compareAndSet(OPEN, RESPONDED)) {
      return false;
    }
    delegate.respond(r);
    return true;
  }

  /**
   * Always throws: only the engine reports a cancellation, through {@link #tryCancelled()}, and a
   * handler that calls this leaves the request open.
   */
  @Override
  public void cancelled() {
    requireOwner();
    throw new IllegalStateException("only the engine reports a cancellation");
  }

  /**
   * Reports the client's cancellation unless the request already ended; returns whether this call
   * did. The engine's own path; handlers cannot reach it through {@link ResponseSink}.
   */
  public boolean tryCancelled() {
    requireOwner();
    if (!state.compareAndSet(OPEN, CANCELLED)) {
      return false;
    }
    delegate.cancelled();
    return true;
  }

  /** Returns what the cancel state given at construction reports; callable from any thread. */
  @Override
  public boolean cancelRequested() {
    return cancelRequested.getAsBoolean();
  }

  private IllegalStateException ended() {
    return new IllegalStateException(
        state.get() == CANCELLED ? "Request already cancelled" : "Response already sent");
  }

  private void requireOwner() {
    if (Thread.currentThread() != owner) {
      throw new IllegalStateException("ResponseSink may only be used from the request thread");
    }
  }
}
