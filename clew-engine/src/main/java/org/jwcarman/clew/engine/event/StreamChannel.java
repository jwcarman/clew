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
import java.util.Map;
import org.jwcarman.clew.engine.ResponseSink;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.model.ResultType;
import org.jwcarman.clew.model.event.EventOccurrence;
import org.jwcarman.clew.model.event.EventStreamActive;
import org.jwcarman.clew.model.event.EventStreamError;
import org.jwcarman.clew.model.event.EventStreamError.ErrorObject;
import org.jwcarman.clew.model.event.EventStreamHeartbeat;
import org.jwcarman.clew.model.event.StreamEventsResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Writes one stream's messages, each with the id of the request that opened it. */
final class StreamChannel {

  private static final String SUBSCRIPTION_ID = "io.modelcontextprotocol/subscriptionId";

  private final ResponseSink sink;
  private final ObjectMapper wire;
  private final Map<String, Object> meta;

  /**
   * Creates the channel.
   *
   * @param sink takes the request's output
   * @param wire clew's own mapper
   * @param requestId the JSON-RPC id of the request
   */
  StreamChannel(ResponseSink sink, ObjectMapper wire, JsonNode requestId) {
    this.sink = sink;
    this.wire = wire;
    this.meta = Map.of(SUBSCRIPTION_ID, requestId);
  }

  /** Lifts the request's time limit; before the first message. */
  void keepOpen() {
    sink.keepOpen();
  }

  /** Returns whether the client has gone or has cancelled the stream. */
  boolean closed() {
    return sink.cancelRequested();
  }

  void active(String cursor, boolean truncated, Duration heartbeat) {
    send("active", new EventStreamActive(cursor, truncated, heartbeat.toMillis(), meta));
  }

  void event(EventOccurrence event, String cursor) {
    send(
        "event",
        new EventOccurrence(
            event.eventId(), event.name(), event.timestamp(), event.data(), cursor, meta));
  }

  void heartbeat(String cursor) {
    send("heartbeat", new EventStreamHeartbeat(cursor, meta));
  }

  /** Tells the client of a failure that clew tries to get over. */
  void error(JsonRpcException error) {
    send("error", failure(error));
  }

  /** Tells the client why its subscription has ended. */
  void terminated(JsonRpcException error) {
    send("terminated", failure(error));
  }

  /** Returns the result that ends the stream. */
  StreamEventsResult result() {
    return new StreamEventsResult(meta, ResultType.COMPLETE);
  }

  private EventStreamError failure(JsonRpcException error) {
    return new EventStreamError(
        new ErrorObject(error.code(), error.getMessage(), error.data()), meta);
  }

  private void send(String message, Record params) {
    sink.notify(
        new JsonRpcNotification("notifications/events/" + message, wire.valueToTree(params)));
  }
}
