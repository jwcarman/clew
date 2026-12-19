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
package org.jwcarman.clew.benchmarks;

import org.jwcarman.clew.engine.ResponseSink;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;

/**
 * Keeps the final response of one request and drops notifications. {@link #take()} clears it, so a
 * run that sends nothing cannot pass off the previous run's response as its own.
 */
final class CapturingSink implements ResponseSink {

  private JsonRpcResponse response;

  @Override
  public void notify(JsonRpcNotification n) {
    // The benchmarked requests report no progress.
  }

  @Override
  public void respond(JsonRpcResponse r) {
    this.response = r;
  }

  /** Returns the response the engine sent since the last call, or null if it sent none. */
  JsonRpcResponse take() {
    JsonRpcResponse taken = response;
    response = null;
    return taken;
  }
}
