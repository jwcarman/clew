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
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcError;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcMessage;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcRequest;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResult;
import org.jwcarman.clew.engine.observe.ClewMdc;
import org.jwcarman.clew.engine.observe.ClewObservations;
import org.jwcarman.clew.engine.observe.ClewRequestObservationContext;
import org.jwcarman.clew.engine.observe.DefaultClewRequestObservationConvention;
import org.jwcarman.clew.engine.observe.OperationFailed;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Transport-agnostic core: dispatches one parsed JSON-RPC message to its handler.
 *
 * <p>Handling is synchronous on the caller's thread. A handler answers a request with its result or
 * by throwing a {@link JsonRpcException}, which becomes the JSON-RPC error it carries; a handler
 * that returns null, or a request that otherwise ends with nothing sent, gets an internal error
 * (-32603), logged at WARN. The transport cancels a request by interrupting that thread and
 * reporting it through {@link ResponseSink#cancelRequested()}; a request that fails with a {@link
 * JsonRpcException} after its transport cancelled it gets <strong>no response</strong>, which is
 * logged at DEBUG, and the thread's interrupt flag is set. One that fails with a {@link
 * JsonRpcException} while its thread is interrupted, but that its transport did not cancel, is a
 * stray interrupt: its client is still waiting, so the engine clears the interrupt and sends the
 * internal error.
 *
 * <p>Any other exception, from the handler, the MDC, the observation or the sink, is not caught: it
 * leaves {@link #handle}, recorded on the request's observation first, and the transport answers
 * it, since only the transport knows how. The engine sends nothing more for it.
 *
 * <p>The engine keeps no record of running requests. A {@code notifications/cancelled}, like every
 * notification, is answered by the transport and never reaches the engine: a plain call is
 * cancelled only by its transport, which interrupts the request thread and reports the cancel
 * through {@link ResponseSink#cancelRequested()}.
 *
 * <p>The engine is stateless: every field is an immutable collaborator, so one instance serves all
 * requests concurrently. It calls {@code sink.respond} at most once per request and never calls
 * {@code notify} afterwards; handlers receive a guarded view of the sink that enforces the same
 * rule.
 *
 * <p>When the engine has a server info it adds it, under {@code
 * _meta["io.modelcontextprotocol/serverInfo"]}, to every final response, whether the engine sends
 * it or a handler sends it through its sink. A result gets it in its own {@code _meta}; an error
 * gets it in {@code data._meta}, since a JSON-RPC error has no {@code _meta} of its own. It is
 * merged into what is there and never replaces it, and a response whose result, data or {@code
 * _meta} is not an object is left as it is, unstamped, since there is nowhere to put it.
 * Notifications never carry it. The one-argument constructor makes an engine that sends no server
 * info.
 *
 * <p>Each request is observed once, from before dispatch until its response is sent, in the {@link
 * ClewObservations} the engine was made with (none by default): a SERVER observation whose remote
 * parent is the trace context in the request's {@code _meta}, named and tagged as {@link
 * DefaultClewRequestObservationConvention} describes. The error code of the final response, or the
 * {@code isError} of a tool result, is recorded on it, whoever sends the response; one that the
 * conventions count as an error also marks it failed, so a trace's span has status ERROR. While the
 * request runs, its method and ID are in the MDC under the {@link ClewMdc} keys; the handler may
 * add the tool and execution ID, and every clew key gets back its earlier value however the request
 * ends. Over stdio the request thread is the transport's, and gets the same keys.
 *
 * <p>The observation of a request that its handler {@linkplain ResponseSink#keepOpen() keeps open}
 * ends at that moment, so that it says how long the request took to open and not how long it was
 * open. Nothing that happens to the request later is recorded on it.
 */
public final class ClewEngine {

  private static final Logger LOG = LoggerFactory.getLogger(ClewEngine.class);

  private static final String META = "_meta";
  private static final String SERVER_INFO_KEY = "io.modelcontextprotocol/serverInfo";
  private static final String IS_ERROR = "isError";
  private static final String RESOURCES_READ = "resources/read";

  private final MethodRegistry registry;
  private final JsonNode serverInfo;
  private final ClewObservations observations;

  /**
   * Creates an engine over the given registry that adds {@code serverInfo} to the {@code _meta} of
   * every final response it sends and observes each request in {@code observations}. Transports own
   * the JSON codec.
   *
   * @param serverInfo the server's identity as it is written on the wire, shared by every response
   *     and never modified; null to add nothing
   * @param observations where each request is observed; {@link ClewObservations#NOOP} for nowhere
   */
  public ClewEngine(MethodRegistry registry, JsonNode serverInfo, ClewObservations observations) {
    this.registry = Objects.requireNonNull(registry, "registry");
    this.serverInfo = serverInfo;
    this.observations = Objects.requireNonNull(observations, "observations");
  }

  /**
   * Handles one parsed message.
   *
   * <p>A request is dispatched and gets exactly one response through the sink, unless its transport
   * cancelled it or an exception leaves. A notification is ignored at DEBUG and the sink receives
   * nothing; the transports answer notifications themselves and never pass them here.
   *
   * @throws IllegalArgumentException if the message is a response, which a server never receives
   * @throws RuntimeException any exception other than a handler's protocol error, from the handler,
   *     the MDC, the observation or the sink; the request is then unanswered, for the transport to
   *     answer, unless its sink took a response first
   */
  public void handle(JsonRpcMessage message, RequestContext ctx, ResponseSink sink) {
    switch (message) {
      case JsonRpcRequest request -> handleRequest(request, ctx, sink);
      case JsonRpcNotification notification -> ignore(notification);
      case JsonRpcResponse response ->
          throw new IllegalArgumentException(
              "A server does not accept JSON-RPC responses: "
                  + response.getClass().getSimpleName());
    }
  }

  private static void ignore(JsonRpcNotification notification) {
    if (LOG.isDebugEnabled()) {
      LOG.debug("Ignoring notification {}", LogSafe.clientString(notification.method()));
    }
  }

  /**
   * Handles a request under its MDC and, unless nothing observes, its observation. An exception
   * that escapes, from setting up or ending either, from dispatch or from the sink, leaves for the
   * transport to answer; the observation records it first.
   */
  private void handleRequest(
      JsonRpcRequest request, RequestContext received, ResponseSink transport) {
    RequestContext ctx = received.withRequestId(request.id());
    MethodHandler handler = registry.find(request.method()).orElse(null);
    String method =
        handler == null ? DefaultClewRequestObservationConvention.OTHER : request.method();
    String requestId = ClewObservations.requestId(request.id());
    try (var _ = ClewMdc.forRequest(method, requestId)) {
      if (observations.isNoop()) {
        // Nothing observes: no context is built, and the path is the one it was without them.
        respond(request, ctx, handler, new GuardedSink(transport, this::withServerInfo));
      } else {
        ClewRequestObservationContext context = observedRequest(request, ctx, handler, requestId);
        RequestObservation observation =
            new RequestObservation(observations.request(context), observations.registry());
        GuardedSink sink =
            new GuardedSink(
                transport,
                response -> withServerInfo(recordResponse(observation, context, response)),
                observation::leave);
        observation.observe(() -> {
          try {
            respond(request, ctx, handler, sink);
          } finally {
            // Also when the cancel made the handler throw: the cancel is the cause.
            recordCancel(observation, context, sink);
          }
        });
      }
    }
  }

  /**
   * Dispatches the request and sends its one response: the handler's, or the protocol error it
   * threw. A request that ends with no response sent, and that its transport did not cancel, gets
   * an internal error. Any other exception leaves.
   */
  private static void respond(
      JsonRpcRequest request, RequestContext ctx, MethodHandler handler, GuardedSink sink) {
    JsonRpcResponse response;
    try {
      response = dispatch(request, ctx, handler, sink);
    } catch (JsonRpcException e) {
      response = protocolError(request, e, sink);
    }
    if (response != null && !sink.tryRespond(response) && LOG.isWarnEnabled()) {
      LOG.warn(
          "Handler for {} already responded; engine response dropped",
          LogSafe.clientString(request.method()));
    }
    if (!sink.responded() && !sink.cancelRequested()) {
      if (LOG.isWarnEnabled()) {
        LOG.warn(
            "Request {} ended without a response although its transport did not cancel it; sent"
                + " an internal error",
            LogSafe.clientString(request.method()));
      }
      answerUnanswered(request, sink);
    }
  }

  /**
   * Records a request its transport cancelled, which got no response, as a failure: the context
   * says whether it ran out of time or its client went away, and the observation gets a stackless
   * {@link OperationFailed} so a tracing handler sets the span's status. Runs inside the
   * observation, as the response does, so nothing is recorded after it stops.
   */
  private static void recordCancel(
      RequestObservation observation, ClewRequestObservationContext context, GuardedSink sink) {
    if (!sink.responded() && sink.cancelRequested()) {
      context.setCancelled(sink.timedOut());
      observation.error(new OperationFailed(null));
    }
  }

  /** Sends an internal error to a client that still waits for an answer. */
  private static void answerUnanswered(JsonRpcRequest request, GuardedSink sink) {
    // An interrupt that made the engine judge the request cancelled no longer matters, and it
    // would fail the transport's write.
    Thread.interrupted();
    sink.respondLast(internalError(request.id()));
  }

  /**
   * The observation context of a request: the registered method and target only, and the
   * client-sent strings sanitised.
   */
  private ClewRequestObservationContext observedRequest(
      JsonRpcRequest request, RequestContext ctx, MethodHandler handler, String requestId) {
    JsonNode params = request.params();
    JsonNode uri =
        handler != null && RESOURCES_READ.equals(request.method()) && params != null
            ? params.get("uri")
            : null;
    String protocolVersion = ctx.protocolVersion();
    return new ClewRequestObservationContext(
        params == null ? null : params.get(META),
        new ClewRequestObservationContext.Subject(
            handler == null ? null : request.method(),
            uri != null && uri.isString() ? LogSafe.clientString(uri.asString()) : null),
        requestId,
        protocolVersion == null ? null : LogSafe.clientString(protocolVersion),
        ctx.identity(),
        ctx.carriesHeaders()
            ? ClewRequestObservationContext.TCP
            : ClewRequestObservationContext.PIPE,
        observedPeer(ctx.peer()));
  }

  /** The peer an observation sees: the client's address and port only if they are recorded. */
  private NetworkPeer observedPeer(NetworkPeer peer) {
    if (peer == null || observations.recordClientAddress()) {
      return peer;
    }
    return peer.withoutClient();
  }

  /**
   * Records the final response's error code, or a tool result's {@code isError}, on the request's
   * observation context, and returns it. A response the conventions count as an error is also
   * passed to the observation as a stackless {@link OperationFailed}, so a tracing handler sets the
   * span's status: described by the JSON-RPC message, or by nothing for an {@code isError} result,
   * whose text is the tool's output. A caller error, such as an unknown tool, leaves it unset.
   */
  private static JsonRpcResponse recordResponse(
      RequestObservation observation,
      ClewRequestObservationContext context,
      JsonRpcResponse response) {
    context.setResponded(true);
    switch (response) {
      case JsonRpcError error -> {
        context.setErrorCode(error.code());
        if (ErrorCodes.isError(error.code())) {
          observation.error(new OperationFailed(error.message()));
        }
      }
      case JsonRpcResult result -> {
        boolean isError = result.result().path(IS_ERROR).asBoolean(false);
        context.setError(isError);
        if (isError) {
          observation.error(new OperationFailed(null));
        }
      }
    }
    return response;
  }

  private static JsonRpcResponse dispatch(
      JsonRpcRequest request, RequestContext ctx, MethodHandler handler, GuardedSink sink) {
    // The version comes first, so a client on another version always learns the supported ones.
    ProtocolVersions.requireSupported(ctx.protocolVersion());
    if (handler == null) {
      throw new JsonRpcException.MethodNotFound(
          "Method not found: " + LogSafe.clientString(request.method()));
    }
    JsonNode result = handler.handle(request.params(), ctx, sink);
    // A handler that broke its contract and returned null is answered as a request left unanswered.
    return result == null ? null : new JsonRpcResult(request.id(), result);
  }

  /**
   * Returns the error response for a protocol error the request failed with, or null if the request
   * was cancelled: its transport cancelled it, or it failed while interrupted, which only a
   * transport's cancel should cause.
   */
  private static JsonRpcResponse protocolError(
      JsonRpcRequest request, JsonRpcException e, ResponseSink sink) {
    if (sink.cancelRequested()) {
      if (LOG.isDebugEnabled()) {
        LOG.debug("Request {} cancelled; no response sent", LogSafe.clientString(request.method()));
      }
      Thread.currentThread().interrupt();
      return null;
    }
    if (Cancellation.isCancellation(e)) {
      // A stray interrupt, not the transport's cancel: answered as a request left unanswered.
      return null;
    }
    return new JsonRpcError(request.id(), e.code(), e.getMessage(), e.data());
  }

  private static JsonRpcError internalError(JsonNode id) {
    return new JsonRpcError(id, ErrorCodes.INTERNAL_ERROR, ErrorCodes.INTERNAL_ERROR_MESSAGE, null);
  }

  /**
   * Returns {@code response} with the server info added as described in the class comment, or
   * {@code response} itself if this engine has none. A transport that writes a JSON-RPC body of its
   * own, such as an error for a message that never reached the engine, passes it through here so
   * that every body carries the same server info. A reply that is only an HTTP status with no body
   * (such as a 403, 406, 413 or 415) has nowhere to carry it and is sent without it. Calling this
   * again on its own result changes nothing.
   *
   * <p>The returned tree shares the server info node with every other response: do not modify it.
   */
  public JsonRpcResponse withServerInfo(JsonRpcResponse response) {
    if (serverInfo == null) {
      return response;
    }
    return switch (response) {
      case JsonRpcResult(var id, var result) -> new JsonRpcResult(id, withServerInfo(result));
      case JsonRpcError(var id, var code, var message, var data) ->
          new JsonRpcError(
              id,
              code,
              message,
              withServerInfo(data == null ? JsonNodeFactory.instance.objectNode() : data));
    };
  }

  /**
   * Returns a copy of {@code holder} whose {@code _meta} also has the server info, or {@code
   * holder} itself if it, or its {@code _meta}, is not an object. The copy is shallow: handlers may
   * return one node for every request, so it is never written to.
   */
  private JsonNode withServerInfo(JsonNode holder) {
    if (!(holder instanceof ObjectNode object)) {
      return holder;
    }
    JsonNode existing = object.get(META);
    if (existing != null && !(existing instanceof ObjectNode)) {
      return holder;
    }
    ObjectNode meta = JsonNodeFactory.instance.objectNode();
    if (existing != null) {
      meta.setAll((ObjectNode) existing);
    }
    meta.putIfAbsent(SERVER_INFO_KEY, serverInfo);
    ObjectNode stamped = JsonNodeFactory.instance.objectNode();
    stamped.setAll(object);
    stamped.set(META, meta);
    return stamped;
  }
}
