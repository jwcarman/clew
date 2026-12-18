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
import org.jwcarman.clew.engine.internal.InFlightRequests;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcError;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcMessage;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcRequest;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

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
 * <p>A client may also cancel a request with {@code notifications/cancelled}. The engine honours it
 * only when the notification's principal is the authenticated principal that issued the request, on
 * this node; a cancel with no principal is ignored at DEBUG, since request ids are small integers
 * any client could guess. An honoured cancel interrupts the request's thread, and the request then
 * ends with {@link ResponseSink#cancelled()} instead of a response, whatever the handler returned
 * or threw. A cancel that arrives after the request ended, or names no running request, does
 * nothing.
 *
 * <p>The engine is stateless with one documented exception: the map of in-flight requests a cancel
 * can reach. It only points at running threads, each entry is removed however its request ends, and
 * losing it loses nothing but a cancel. Every other field is an immutable collaborator, so one
 * instance serves all requests concurrently. It calls {@code sink.respond} or {@code
 * sink.cancelled} at most once per request and never calls {@code notify} afterwards; handlers
 * receive a guarded view of the sink that enforces the same rule.
 */
public final class ClewEngine {

  private static final Logger LOG = LoggerFactory.getLogger(ClewEngine.class);

  private static final String CANCELLED = "notifications/cancelled";
  private static final String REQUEST_ID = "requestId";
  private static final String REASON = "reason";

  private final MethodRegistry registry;
  private final InFlightRequests inFlight = new InFlightRequests();

  /** Creates an engine over the given registry. Transports own the JSON codec. */
  public ClewEngine(MethodRegistry registry) {
    this.registry = Objects.requireNonNull(registry, "registry");
  }

  /**
   * Returns how many requests are registered for cancellation: a diagnostics hook, for a gauge or a
   * test that checks no entry outlives its request.
   */
  public int inFlightCount() {
    return inFlight.size();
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
      case JsonRpcRequest request -> handleRequest(request, ctx, sink);
      case JsonRpcNotification notification -> handleNotification(notification, ctx);
      case JsonRpcResponse response ->
          throw new IllegalArgumentException(
              "A server does not accept JSON-RPC responses: "
                  + response.getClass().getSimpleName());
    }
  }

  /**
   * Handles a notification. A notification whose context carries no supported protocol version is
   * ignored at DEBUG. {@code notifications/cancelled} cancels the named request when it was issued
   * by the context's principal; every other notification is ignored.
   */
  public void handleNotification(JsonRpcNotification n, RequestContext ctx) {
    if (!ProtocolVersions.isSupported(ctx.protocolVersion())) {
      if (LOG.isDebugEnabled()) {
        LOG.debug(
            "Ignoring notification {} with unsupported protocol version {}",
            LogSafe.clientString(n.method()),
            LogSafe.clientString(ctx.protocolVersion()));
      }
      return;
    }
    if (CANCELLED.equals(n.method())) {
      cancel(n.params(), ctx.principal());
      return;
    }
    if (LOG.isDebugEnabled()) {
      LOG.debug("Ignoring notification {}", LogSafe.clientString(n.method()));
    }
  }

  private void cancel(JsonNode params, String principal) {
    JsonNode requestId = params == null ? null : params.get(REQUEST_ID);
    if (requestId == null || !(requestId.isString() || requestId.isIntegralNumber())) {
      LOG.debug("Ignoring notifications/cancelled without a valid requestId");
      return;
    }
    if (principal == null) {
      if (LOG.isDebugEnabled()) {
        LOG.debug(
            "Ignoring anonymous notifications/cancelled for request {}",
            LogSafe.clientString(requestId.toString()));
      }
      return;
    }
    boolean found = inFlight.cancel(principal, requestId);
    if (LOG.isDebugEnabled()) {
      JsonNode reason = params.get(REASON);
      LOG.debug(
          found
              ? "Cancelled request {} (reason: {})"
              : "Ignoring notifications/cancelled for {}: no request in flight (reason: {})",
          LogSafe.clientString(requestId.toString()),
          LogSafe.clientString(reason != null && reason.isString() ? reason.asString() : null));
    }
  }

  private void handleRequest(JsonRpcRequest request, RequestContext ctx, ResponseSink transport) {
    JsonRpcResponse response = null;
    RuntimeException failure = null;
    InFlightRequests.Registration registration = inFlight.register(ctx.principal(), request.id());
    GuardedSink sink = new GuardedSink(transport, registration::cancelRequested);
    try {
      response = dispatch(request, ctx, sink);
    } catch (RuntimeException e) {
      failure = e;
    } finally {
      registration.close();
    }
    if (registration.cancelRequested()) {
      // The client cancelled: whatever the handler produced, result or failure, is discarded
      // unexamined, so a handler that swallowed the interrupt and threw logs no WARN.
      Thread.currentThread().interrupt();
      if (failure != null && LOG.isDebugEnabled()) {
        // The class only: the message may carry details never meant for logs at this level.
        LOG.debug(
            "Cancelled request {} ended with {}",
            LogSafe.clientString(request.method()),
            failure.getClass().getName());
      }
      sink.tryCancelled();
      return;
    }
    if (failure != null) {
      response = failureResponse(request, failure);
    }
    if (response != null && !sink.tryRespond(response) && LOG.isWarnEnabled()) {
      LOG.warn(
          "Handler for {} already responded; engine response dropped",
          LogSafe.clientString(request.method()));
    }
  }

  private JsonRpcResponse dispatch(JsonRpcRequest request, RequestContext ctx, GuardedSink sink) {
    if (ctx.meta() == null) {
      // The spec requires _meta on every request; a transport that did not parse one gets -32602.
      throw new JsonRpcException.InvalidParams("Missing _meta");
    }
    // The version comes first, so a client on another version always learns the supported ones.
    ProtocolVersions.requireSupported(ctx.protocolVersion());
    if (ctx.meta().clientCapabilities() == null) {
      // RequestMeta.parse enforces this on HTTP; other transports get the same rule here.
      throw new JsonRpcException.InvalidParams(RequestMeta.MISSING_CLIENT_CAPABILITIES);
    }
    MethodHandler handler = registry.find(request.method()).orElse(null);
    if (handler == null) {
      throw new JsonRpcException.MethodNotFound(
          "Method not found: " + LogSafe.clientString(request.method()));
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
    if (e instanceof JsonRpcException clew) {
      return new JsonRpcError(request.id(), clew.code(), clew.getMessage(), clew.data());
    }
    if (LOG.isWarnEnabled()) {
      LOG.warn("Unhandled exception in handler for {}", LogSafe.clientString(request.method()), e);
    }
    return new JsonRpcError(
        request.id(), ErrorCodes.INTERNAL_ERROR, ErrorCodes.INTERNAL_ERROR_MESSAGE, null);
  }
}
