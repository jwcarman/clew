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
package org.jwcarman.clew.stdio;

import tools.jackson.databind.JsonNode;

/**
 * A request from its start to its end: its id, its thread, and whether it was cancelled.
 *
 * <p>A client may cancel only a request whose handler keeps it open. The client's cancel can come
 * before the handler has asked for that, so it is noted, and ends the request once it does. Neither
 * side locks: each sets its own flag and then reads the other's, so whichever is second sees both.
 */
final class RunningRequest {

  private final JsonNode id;
  private final Thread thread;
  private volatile boolean keptOpen;
  private volatile boolean endAsked;
  private volatile boolean cancelled;

  /** Creates the state of the request {@code id}, which runs on {@code thread}. */
  RunningRequest(JsonNode id, Thread thread) {
    this.id = id;
    this.thread = thread;
  }

  /** Returns whether this request has the id; the number 1 is not the text "1". */
  boolean hasId(JsonNode other) {
    return id.equals(other);
  }

  /** Marks the request as kept open, and cancels it if that was already asked for. */
  void keepOpen() {
    keptOpen = true;
    if (endAsked) {
      cancel();
    }
  }

  /** Cancels the request if it is kept open, or as soon as it is; otherwise does nothing. */
  void endIfKeptOpen() {
    endAsked = true;
    if (keptOpen) {
      cancel();
    }
  }

  /** Cancels the request, whatever it is: it writes nothing more, and its thread is interrupted. */
  void cancel() {
    cancelled = true;
    thread.interrupt();
  }

  boolean isCancelled() {
    return cancelled;
  }
}
