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

import java.util.concurrent.atomic.AtomicBoolean;
import org.jwcarman.clew.engine.ResponseSink;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One request's sink: each notification and the response go out as a line of their own. Once the
 * transport cancels the request, everything it sends is dropped.
 */
final class StdioResponseSink implements ResponseSink {

  private static final Logger LOG = LoggerFactory.getLogger(StdioResponseSink.class);

  private final LineWriter writer;
  private final JsonRpcCodec codec;
  private final AtomicBoolean cancelled;
  private boolean responded;

  /** Creates a sink that writes through {@code writer} until {@code cancelled} is set. */
  StdioResponseSink(LineWriter writer, JsonRpcCodec codec, AtomicBoolean cancelled) {
    this.writer = writer;
    this.codec = codec;
    this.cancelled = cancelled;
  }

  @Override
  public void notify(JsonRpcNotification n) {
    requireOpen();
    if (!dropped()) {
      writer.write(codec.write(n));
    }
  }

  @Override
  public void respond(JsonRpcResponse r) {
    requireOpen();
    responded = true;
    if (!dropped()) {
      writer.write(codec.write(r));
    }
  }

  /** Returns whether the transport cancelled this request; callable from any thread. */
  @Override
  public boolean cancelRequested() {
    return cancelled.get();
  }

  /** Returns whether a response was sent, or dropped because the request was cancelled. */
  boolean responded() {
    return responded;
  }

  private void requireOpen() {
    if (responded) {
      throw new IllegalStateException("The response has already been sent");
    }
  }

  private boolean dropped() {
    if (cancelled.get()) {
      LOG.debug("Request cancelled; output dropped");
      return true;
    }
    return false;
  }
}
