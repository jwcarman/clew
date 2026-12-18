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

import java.util.Objects;
import org.jwcarman.clew.engine.dispatch.MethodHandler;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.internal.Cancellation;
import org.jwcarman.clew.engine.internal.GuardedSink;
import org.jwcarman.clew.engine.jsonrpc.ClewException;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcError;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcMessage;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcRequest;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResult;
import org.jwcarman.clew.model.ProtocolVersion;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Transport-agnostic core: dispatches one parsed JSON-RPC message to its handler.
 *
 * <p>Handling is synchronous on the caller's thread. The transport cancels a request by
 * interrupting that thread. When a request fails while its thread is interrupted, or with an {@link
 * InterruptedException} in the failure's cause chain, the engine treats it as cancelled and sends
 * <strong>no response</strong>; this is logged at DEBUG and the thread's interrupt flag is set. The
 * engine cannot tell a real cancellation from a stray interrupt (a tool that rethrows a wrapped
 * {@code InterruptedException} of its own), so the transport must check, when {@code handle}
 * returns without a response, whether its client is still connected, and answer with an internal
 * error if it is. Likewise an {@link Error} escapes {@code handle} unanswered, and the transport
 * must answer for it.
 *
 * <p>The engine is stateless: its only fields are immutable collaborators, so one instance serves
 * all requests concurrently. It calls {@code sink.respond} at most once per request and never calls
 * {@code notify} afterwards; handlers receive a guarded view of the sink that enforces the same
 * rule.
 */
public final class ClewEngine {

  private static final Logger LOG = LoggerFactory.getLogger(ClewEngine.class);

  private final MethodRegistry registry;

  /** Creates an engine over the given registry. Transports own the JSON codec. */
  public ClewEngine(MethodRegistry registry) {
    this.registry = Objects.requireNonNull(registry, "registry");
  }

  /**
   * Handles one parsed message.
   *
   * <p>A request is dispatched and answered through the sink. A notification goes to {@link
   * #handleNotification} and the sink receives nothing.
   *
   * @throws IllegalArgumentException if the message is a response, which a server never receives
   */
  public void handle(JsonRpcMessage message, RequestContext ctx, ResponseSink sink) {
    switch (message) {
      case JsonRpcRequest request -> handleRequest(request, ctx, new GuardedSink(sink));
      case JsonRpcNotification notification -> handleNotification(notification);
      case JsonRpcResponse response ->
          throw new IllegalArgumentException(
              "A server does not accept JSON-RPC responses: "
                  + response.getClass().getSimpleName());
    }
  }

  /** Handles a notification. M1 has no notification handlers, so unknown ones are ignored. */
  public void handleNotification(JsonRpcNotification n) {
    if (LOG.isDebugEnabled()) {
      LOG.debug("Ignoring notification {}", LogSafe.clientString(n.method()));
    }
  }

  private void handleRequest(JsonRpcRequest request, RequestContext ctx, GuardedSink sink) {
    JsonRpcResponse response;
    try {
      response = dispatch(request, ctx, sink);
    } catch (RuntimeException e) {
      response = failureResponse(request, e);
    }
    if (response != null && !sink.tryRespond(response) && LOG.isWarnEnabled()) {
      LOG.warn(
          "Handler for {} already responded; engine response dropped",
          LogSafe.clientString(request.method()));
    }
  }

  private JsonRpcResponse dispatch(JsonRpcRequest request, RequestContext ctx, GuardedSink sink) {
    String version = ctx.protocolVersion();
    if (version == null || version.isBlank()) {
      // The spec requires _meta io.modelcontextprotocol/protocolVersion on every request.
      throw new ClewException.InvalidParams("Missing protocol version");
    }
    if (!ProtocolVersion.CURRENT.equals(version)) {
      return unsupportedVersion(request, ctx.protocolVersion());
    }
    MethodHandler handler = registry.find(request.method()).orElse(null);
    if (handler == null) {
      throw new ClewException.MethodNotFound("Method not found: " + request.method());
    }
    JsonNode result = handler.handle(request.params(), ctx, sink);
    if (result == null) {
      throw new IllegalStateException("Handler for " + request.method() + " returned null");
    }
    return new JsonRpcResult(request.id(), result);
  }

  /** Returns the response for a failed request, or null if the request was cancelled. */
  private JsonRpcResponse failureResponse(JsonRpcRequest request, RuntimeException e) {
    if (Cancellation.isCancellation(e)) {
      if (LOG.isDebugEnabled()) {
        LOG.debug("Request {} cancelled; no response sent", LogSafe.clientString(request.method()));
      }
      Thread.currentThread().interrupt();
      return null;
    }
    if (e instanceof ClewException clew) {
      return new JsonRpcError(request.id(), clew.code(), clew.getMessage(), clew.data());
    }
    if (LOG.isWarnEnabled()) {
      LOG.warn("Unhandled exception in handler for {}", LogSafe.clientString(request.method()), e);
    }
    return new JsonRpcError(
        request.id(), ErrorCodes.INTERNAL_ERROR, ErrorCodes.INTERNAL_ERROR_MESSAGE, null);
  }

  /**
   * Builds the error {@code schema.ts} defines for {@code UnsupportedProtocolVersionError}: code
   * -32022 with {@code data} of {@code requested} and {@code supported}.
   */
  private static JsonRpcError unsupportedVersion(JsonRpcRequest request, String requested) {
    JsonNodeFactory nodes = JsonNodeFactory.instance;
    ObjectNode data = nodes.objectNode();
    data.put("requested", requested);
    data.set("supported", nodes.arrayNode().add(ProtocolVersion.CURRENT));
    return new JsonRpcError(
        request.id(),
        ErrorCodes.UNSUPPORTED_PROTOCOL_VERSION,
        "Unsupported protocol version: " + requested,
        data);
  }
}
