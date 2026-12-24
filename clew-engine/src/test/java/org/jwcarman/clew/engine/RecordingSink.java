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

import java.util.ArrayList;
import java.util.List;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;

/**
 * Test fake that records every notification and response in arrival order, and reports a transport
 * cancel once {@link #cancelByTransport()} is called.
 */
public final class RecordingSink implements ResponseSink {

  private final List<Object> events = new ArrayList<>();
  private final List<JsonRpcResponse> responses = new ArrayList<>();
  private volatile boolean cancelRequested;
  private volatile boolean timedOut;
  private boolean keptOpen;

  @Override
  public void notify(JsonRpcNotification n) {
    events.add(n);
  }

  @Override
  public void respond(JsonRpcResponse r) {
    events.add(r);
    responses.add(r);
  }

  @Override
  public void keepOpen() {
    keptOpen = true;
  }

  /** Returns whether the handler asked to keep the request open. */
  public boolean keptOpen() {
    return keptOpen;
  }

  @Override
  public boolean cancelRequested() {
    return cancelRequested;
  }

  @Override
  public boolean timedOut() {
    return timedOut;
  }

  /** Reports, from now on, that the transport cancelled the request. */
  public void cancelByTransport() {
    cancelRequested = true;
  }

  /** Reports, from now on, that the transport cancelled the request because it ran out of time. */
  public void timeOutByTransport() {
    cancelRequested = true;
    timedOut = true;
  }

  public List<Object> events() {
    return events;
  }

  public List<JsonRpcResponse> responses() {
    return responses;
  }
}
