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

import io.micrometer.observation.Observation;
import java.util.Objects;
import org.jwcarman.clew.engine.dispatch.MethodHandler;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.internal.Cancellation;
import org.jwcarman.clew.engine.internal.GuardedSink;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Transport-agnostic core: dispatches one parsed JSON-RPC message to its handler.
 *
 * <p>Handling is synchronous on the caller's thread. The transport cancels a request by
 * interrupting that thread and reporting it through {@link ResponseSink#cancelRequested()}. When a
 * request fails while its thread is interrupted, with an {@link InterruptedException} in the
 * failure's cause chain, or after its transport cancelled it (a handler that swallowed the
 * interrupt from a disconnect or timeout and then threw), the engine treats it as cancelled and
 * sends <strong>no response</strong>; this is logged at DEBUG and the thread's interrupt flag is
 * set. The engine cannot tell a real cancellation from a stray interrupt (a tool that rethrows a
 * wrapped {@code InterruptedException} of its own), so the transport must check, when {@code
 * handle} returns without a response, whether its client is still connected, and answer with an
 * internal error if it is. Likewise an {@link Error} escapes {@code handle} unanswered, and the
 * transport must answer for it.
 *
 * <p>The engine keeps no record of running requests. A {@code notifications/cancelled} is accepted
 * like any other notification and does nothing: a plain call is cancelled only by its transport,
 * which interrupts the request thread and reports the cancel through {@link
 * ResponseSink#cancelRequested()}.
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
 * {@code isError} of a tool result, is recorded on it, whoever sends the response. While the
 * request runs, its method and ID are in the MDC under the {@link ClewMdc} keys; the handler may
 * add the tool and execution ID, and every clew key gets back its earlier value however the request
 * ends, an escaping {@link Error} included. Over stdio the request thread is the transport's, and
 * gets the same keys.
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
   * Creates an engine over the given registry that adds nothing to its responses. Transports own
   * the JSON codec.
   */
  public ClewEngine(MethodRegistry registry) {
    this(registry, null);
  }

  /**
   * Creates an engine over the given registry that adds {@code serverInfo} to the {@code _meta} of
   * every final response it sends. Transports own the JSON codec.
   *
   * @param serverInfo the server's identity as it is written on the wire, shared by every response
   *     and never modified; null to add nothing
   */
  public ClewEngine(MethodRegistry registry, JsonNode serverInfo) {
    this(registry, serverInfo, ClewObservations.NOOP);
  }

  /**
   * Creates an engine, as {@link #ClewEngine(MethodRegistry, JsonNode)} does, that observes each
   * request in {@code observations}.
   *
   * @param serverInfo the server's identity as it is written on the wire; null to add nothing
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
   * ignored at DEBUG. Every other notification, {@code notifications/cancelled} included, is
   * accepted and ignored at DEBUG.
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
    if (LOG.isDebugEnabled()) {
      LOG.debug("Ignoring notification {}", LogSafe.clientString(n.method()));
    }
  }

  private void handleRequest(JsonRpcRequest request, RequestContext ctx, ResponseSink transport) {
    MethodHandler handler = registry.find(request.method()).orElse(null);
    String method =
        handler == null ? DefaultClewRequestObservationConvention.OTHER : request.method();
    String requestId = ClewObservations.requestId(request.id());
    try (var _ = ClewMdc.forRequest(method, requestId)) {
      if (observations.isNoop()) {
        // Nothing observes: no context is built, and the path is the one it was without them.
        respond(request, ctx, handler, new GuardedSink(transport, this::withServerInfo), null);
      } else {
        respondObserved(request, ctx, handler, transport, requestId);
      }
    }
  }

  /** Handles the request inside its observation, which records the final response. */
  private void respondObserved(
      JsonRpcRequest request,
      RequestContext ctx,
      MethodHandler handler,
      ResponseSink transport,
      String requestId) {
    ClewRequestObservationContext observed = observedRequest(request, ctx, handler, requestId);
    Observation observation = observations.request(observed).start();
    GuardedSink sink =
        new GuardedSink(transport, response -> withServerInfo(recordResponse(observed, response)));
    // A RuntimeException is answered with -32603 and recorded there. An Error escapes the engine
    // unrecorded here: the transport's own observation and the audit see it.
    try (var _ = observation.openScope()) {
      respond(request, ctx, handler, sink, observation);
    } finally {
      observation.stop();
    }
  }

  /**
   * Dispatches the request and sends the engine's response, unless a handler already sent one.
   *
   * @param observation the request's observation, given an unexpected failure; null for none
   */
  private void respond(
      JsonRpcRequest request,
      RequestContext ctx,
      MethodHandler handler,
      GuardedSink sink,
      Observation observation) {
    JsonRpcResponse response;
    try {
      response = dispatch(request, ctx, handler, sink);
    } catch (RuntimeException e) {
      response = failureResponse(request, e, sink, observation);
    }
    if (response != null && !sink.tryRespond(response) && LOG.isWarnEnabled()) {
      LOG.warn(
          "Handler for {} already responded; engine response dropped",
          LogSafe.clientString(request.method()));
    }
  }

  /**
   * The observation context of a request: the registered method and target only, and the
   * client-sent strings sanitised.
   */
  private static ClewRequestObservationContext observedRequest(
      JsonRpcRequest request, RequestContext ctx, MethodHandler handler, String requestId) {
    JsonNode params = request.params();
    String target = handler == null ? null : handler.observedTarget(params, ctx).orElse(null);
    JsonNode uri =
        handler != null && RESOURCES_READ.equals(request.method()) && params != null
            ? params.get("uri")
            : null;
    String protocolVersion = ctx.protocolVersion();
    return new ClewRequestObservationContext(
        params == null ? null : params.get(META),
        new ClewRequestObservationContext.Subject(
            handler == null ? null : request.method(),
            target,
            uri != null && uri.isString() ? LogSafe.clientString(uri.asString()) : null),
        requestId,
        protocolVersion == null ? null : LogSafe.clientString(protocolVersion),
        ctx.identity(),
        ctx.carriesHeaders()
            ? ClewRequestObservationContext.TCP
            : ClewRequestObservationContext.PIPE);
  }

  /**
   * Records the final response's error code, or a tool result's {@code isError}, and returns it.
   */
  private static JsonRpcResponse recordResponse(
      ClewRequestObservationContext context, JsonRpcResponse response) {
    context.setResponded(true);
    switch (response) {
      case JsonRpcError error -> context.setErrorCode(error.code());
      case JsonRpcResult result ->
          context.setError(result.result().path(IS_ERROR).asBoolean(false));
    }
    return response;
  }

  private JsonRpcResponse dispatch(
      JsonRpcRequest request, RequestContext ctx, MethodHandler handler, GuardedSink sink) {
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
  private JsonRpcResponse failureResponse(
      JsonRpcRequest request, RuntimeException e, ResponseSink sink, Observation observation) {
    if (Cancellation.isCancellation(e) || sink.cancelRequested()) {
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
    if (observation != null) {
      observation.error(e);
    }
    return new JsonRpcError(
        request.id(), ErrorCodes.INTERNAL_ERROR, ErrorCodes.INTERNAL_ERROR_MESSAGE, null);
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
