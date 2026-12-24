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
package org.jwcarman.clew.engine;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.UnaryOperator;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;

/**
 * Per-request view of a {@link ResponseSink} that enforces "any notifications, then exactly one
 * response": nothing is accepted after the response. {@link #cancelRequested()} forwards to the
 * transport's sink, which knows whether the request was cancelled.
 *
 * <p>It is bound to the thread that created it, the request thread. Calls from any other thread
 * throw {@link IllegalStateException}. That keeps the delegate single-threaded, so the contract
 * need not require a thread-safe sink, and it makes a check-then-act race between {@code notify}
 * and {@code respond} impossible without locks.
 *
 * <p>Every response it passes on goes through its {@code finish} step first, whoever sends it, the
 * engine or a handler, so a final response is finished (stamped with the server info, say) once and
 * in one place.
 */
final class GuardedSink implements ResponseSink {

  private final ResponseSink delegate;
  private final UnaryOperator<JsonRpcResponse> finish;
  private final Runnable onKeepOpen;
  private final Thread owner = Thread.currentThread();
  private final AtomicBoolean responded = new AtomicBoolean();

  /**
   * Wraps the transport's sink for one request, passing each response on as {@code finish} returns
   * it; must be created on the request thread.
   */
  GuardedSink(ResponseSink delegate, UnaryOperator<JsonRpcResponse> finish) {
    this(delegate, finish, () -> {});
  }

  /** Does the same, and runs {@code onKeepOpen} when the handler keeps the request open. */
  GuardedSink(ResponseSink delegate, UnaryOperator<JsonRpcResponse> finish, Runnable onKeepOpen) {
    this.delegate = delegate;
    this.finish = finish;
    this.onKeepOpen = onKeepOpen;
  }

  @Override
  public void notify(JsonRpcNotification n) {
    requireOwner();
    if (responded.get()) {
      throw ended();
    }
    delegate.notify(n);
  }

  @Override
  public void respond(JsonRpcResponse r) {
    if (!tryRespond(r)) {
      throw ended();
    }
  }

  /**
   * Sends the response unless the request already ended; returns whether this call sent it. The
   * request counts as answered once the transport has taken the response. If finishing it fails, or
   * the transport throws, which it does only when it wrote nothing (a response that cannot be
   * serialized, say), the request stays unanswered, so its transport can still answer it.
   */
  public boolean tryRespond(JsonRpcResponse r) {
    requireOwner();
    if (responded.get()) {
      return false;
    }
    delegate.respond(finish.apply(r));
    // Set only once the transport has taken it: a send that throws leaves the request unanswered.
    responded.set(true);
    return true;
  }

  /**
   * Sends the engine's last answer to a request, unless it already ended. Unlike {@link
   * #tryRespond}, the request counts as answered even if finishing or sending fails, so the last
   * answer is never tried twice.
   */
  void respondLast(JsonRpcResponse r) {
    requireOwner();
    if (responded.getAndSet(true)) {
      return;
    }
    delegate.respond(finish.apply(r));
  }

  @Override
  public void keepOpen() {
    requireOwner();
    if (responded.get()) {
      throw ended();
    }
    delegate.keepOpen();
    onKeepOpen.run();
  }

  /** Returns whether the request's one response has been sent. */
  boolean responded() {
    return responded.get();
  }

  /** Returns what the transport's sink reports; callable from any thread. */
  @Override
  public boolean cancelRequested() {
    return delegate.cancelRequested();
  }

  /** Returns what the transport's sink reports; callable from any thread. */
  @Override
  public boolean timedOut() {
    return delegate.timedOut();
  }

  private static IllegalStateException ended() {
    return new IllegalStateException("Response already sent");
  }

  private void requireOwner() {
    if (Thread.currentThread() != owner) {
      throw new IllegalStateException("ResponseSink may only be used from the request thread");
    }
  }
}
