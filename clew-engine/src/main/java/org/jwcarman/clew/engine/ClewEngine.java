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
import java.util.concurrent.atomic.AtomicReference;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Transport-agnostic core: dispatches one parsed JSON-RPC message to its handler.
 *
 * <p>Handling is synchronous on the caller's thread. The transport cancels a request by
 * interrupting that thread and reporting it through {@link ResponseSink#cancelRequested()}; a
 * request that fails after its transport cancelled it gets <strong>no response</strong>, which is
 * logged at DEBUG, and the thread's interrupt flag is set. Every other request gets exactly one
 * response: the handler's, the error its failure maps to, or an internal error (-32603). A request
 * that fails with an {@link InterruptedException} in the failure's cause chain, or while its thread
 * is interrupted, but that its transport did not cancel, is a stray interrupt: its client is still
 * waiting, so the engine clears the interrupt, logs a WARN that the request ended without a
 * response, and sends the internal error. An {@link Error} gets the internal error too and is
 * logged at ERROR; only a {@link VirtualMachineError} is rethrown, once that response is sent. The
 * guarantee covers the whole request, not only its handler: a failure in setting up or ending its
 * MDC or its observation, or in sending its response, is logged at ERROR and answered with the
 * internal error if the request is still unanswered, and a handler that fails to stop the
 * observation after the response is only logged. The transport has nothing to answer for.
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
 * {@code isError} of a tool result, is recorded on it, whoever sends the response. While the
 * request runs, its method and ID are in the MDC under the {@link ClewMdc} keys; the handler may
 * add the tool and execution ID, and every clew key gets back its earlier value however the request
 * ends, a rethrown {@link VirtualMachineError} included. Over stdio the request thread is the
 * transport's, and gets the same keys.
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
   * cancelled it. A notification is ignored at DEBUG and the sink receives nothing; the transports
   * answer notifications themselves and never pass them here.
   *
   * @throws IllegalArgumentException if the message is a response, which a server never receives
   * @throws VirtualMachineError if handling the request threw one; it is logged at ERROR and
   *     rethrown after the response
   */
  public void handle(JsonRpcMessage message, RequestContext ctx, ResponseSink sink) {
    switch (message) {
      case JsonRpcRequest request -> handleRequest(request, ctx, sink);
      case JsonRpcNotification notification -> {
        if (LOG.isDebugEnabled()) {
          LOG.debug("Ignoring notification {}", LogSafe.clientString(notification.method()));
        }
      }
      case JsonRpcResponse response ->
          throw new IllegalArgumentException(
              "A server does not accept JSON-RPC responses: "
                  + response.getClass().getSimpleName());
    }
  }

  /**
   * Handles a request inside one guard, which every response goes through, so that whatever fails,
   * and wherever, the request gets one response: setting up or ending its MDC or its observation
   * included. A failure outside {@link #respond} is logged at ERROR, once, and the request is
   * answered with an internal error unless it already was or its transport cancelled it; nothing
   * but a {@link VirtualMachineError} leaves.
   */
  private void handleRequest(JsonRpcRequest request, RequestContext ctx, ResponseSink transport) {
    // Set once the observation has started, so that the response is recorded on it.
    AtomicReference<ClewRequestObservationContext> observed = new AtomicReference<>();
    GuardedSink sink =
        new GuardedSink(
            transport, response -> withServerInfo(recordResponse(observed.get(), response)));
    try {
      handleGuarded(request, ctx, sink, observed);
    } catch (RuntimeException | Error e) {
      LOG.error("Request {} failed", LogSafe.clientString(request.method()), e);
      if (!sink.responded() && !sink.cancelRequested()) {
        try {
          answerUnanswered(request, sink);
        } catch (RuntimeException | Error unsent) {
          // The transport cannot write; a VirtualMachineError must still be the one that leaves.
          couldNotAnswer(request, e, unsent);
        }
      }
      if (e instanceof VirtualMachineError fatal) {
        throw fatal;
      }
    }
  }

  private void handleGuarded(
      JsonRpcRequest request,
      RequestContext ctx,
      GuardedSink sink,
      AtomicReference<ClewRequestObservationContext> observed) {
    MethodHandler handler = registry.find(request.method()).orElse(null);
    String method =
        handler == null ? DefaultClewRequestObservationConvention.OTHER : request.method();
    String requestId = ClewObservations.requestId(request.id());
    try (var _ = ClewMdc.forRequest(method, requestId)) {
      if (observations.isNoop()) {
        // Nothing observes: no context is built, and the path is the one it was without them.
        respond(request, ctx, handler, sink, null);
      } else {
        ClewRequestObservationContext context = observedRequest(request, ctx, handler, requestId);
        Observation observation = observations.request(context).start();
        observed.set(context);
        try (var _ = observation.openScope()) {
          respond(request, ctx, handler, sink, observation);
        } finally {
          stop(observation, request);
        }
      }
    }
  }

  /**
   * Stops the request's observation. A handler failing to stop it is logged and goes no further,
   * unless it fails with a {@link VirtualMachineError}: the response is sent by then, and a {@link
   * VirtualMachineError} on its way out must stay the one that leaves.
   */
  private static void stop(Observation observation, JsonRpcRequest request) {
    try {
      observation.stop();
    } catch (RuntimeException | Error e) {
      if (e instanceof VirtualMachineError fatal) {
        throw fatal;
      }
      LOG.error(
          "Observation of request {} failed to stop", LogSafe.clientString(request.method()), e);
    }
  }

  /**
   * Dispatches the request and sends its one response: the handler's, or else the engine's. A
   * request that ends with no response sent, and that its transport did not cancel, gets an
   * internal error. A {@link VirtualMachineError} is rethrown once that response is sent, for the
   * caller to log; any other {@link Error} is answered and logged like an unexpected exception.
   *
   * @param observation the request's observation, given an unexpected failure; null for none
   */
  private static void respond(
      JsonRpcRequest request,
      RequestContext ctx,
      MethodHandler handler,
      GuardedSink sink,
      Observation observation) {
    JsonRpcResponse response;
    Error error = null;
    try {
      response = dispatch(request, ctx, handler, sink);
    } catch (RuntimeException e) {
      response = failureResponse(request, e, sink, observation);
    } catch (Error e) {
      error = e;
      response = null;
      if (!(e instanceof VirtualMachineError)) {
        LOG.error("Request {} failed with an Error", LogSafe.clientString(request.method()), e);
      }
      recordError(observation, e, request);
    }
    boolean unsent = false;
    if (response != null) {
      try {
        if (!sink.tryRespond(response) && LOG.isWarnEnabled()) {
          LOG.warn(
              "Handler for {} already responded; engine response dropped",
              LogSafe.clientString(request.method()));
        }
      } catch (RuntimeException | Error e) {
        // Nothing reached the client, so it is answered below; a VirtualMachineError is rethrown
        // once it is, and logged by the caller.
        unsent = true;
        if (e instanceof VirtualMachineError fatal) {
          error = fatal;
        } else {
          LOG.error(
              "Response to request {} could not be sent",
              LogSafe.clientString(request.method()),
              e);
        }
        recordError(observation, e, request);
      }
    }
    if (!sink.responded() && !sink.cancelRequested()) {
      if (error == null && !unsent && LOG.isWarnEnabled()) {
        LOG.warn(
            "Request {} ended without a response although its transport did not cancel it; sent"
                + " an internal error",
            LogSafe.clientString(request.method()));
      }
      if (error instanceof VirtualMachineError) {
        try {
          answerUnanswered(request, sink);
        } catch (RuntimeException | Error lastFailed) {
          couldNotAnswer(request, error, lastFailed);
        }
      } else {
        answerUnanswered(request, sink);
      }
    }
    if (error instanceof VirtualMachineError fatal) {
      throw fatal;
    }
  }

  /**
   * Logs that a request could not be answered at all, as its failure leaves: {@code failure} goes
   * on to the caller if it is a {@link VirtualMachineError}; otherwise one that {@code unsent} is
   * leaves instead, and anything else ends here.
   */
  private static void couldNotAnswer(JsonRpcRequest request, Throwable failure, Throwable unsent) {
    LOG.error("Request {} could not be answered", LogSafe.clientString(request.method()), unsent);
    if (!(failure instanceof VirtualMachineError) && unsent instanceof VirtualMachineError fatal) {
      throw fatal;
    }
  }

  /**
   * Sends an internal error to a client that still waits for an answer. It is the last answer: if
   * it fails too, the failure is the caller's to log, and nothing is tried again.
   */
  private static void answerUnanswered(JsonRpcRequest request, GuardedSink sink) {
    // An interrupt that made the engine judge the request cancelled no longer matters, and it
    // would fail the transport's write.
    Thread.interrupted();
    sink.respondLast(internalError(request.id()));
  }

  /**
   * Records an unexpected failure on the request's observation, if it has one. A handler failing to
   * record it is logged and goes no further, unless it fails with a {@link VirtualMachineError}:
   * the failure being recorded, a {@link VirtualMachineError} included, must stay the one that
   * leaves.
   */
  private static void recordError(Observation observation, Throwable e, JsonRpcRequest request) {
    if (observation == null) {
      return;
    }
    try {
      observation.error(e);
    } catch (RuntimeException | Error failure) {
      if (failure instanceof VirtualMachineError fatal) {
        throw fatal;
      }
      LOG.error(
          "Observation of request {} failed to record an error",
          LogSafe.clientString(request.method()),
          failure);
    }
  }

  /**
   * The observation context of a request: the registered method and target only, and the
   * client-sent strings sanitised.
   */
  private static ClewRequestObservationContext observedRequest(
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
            : ClewRequestObservationContext.PIPE);
  }

  /**
   * Records the final response's error code, or a tool result's {@code isError}, on {@code context}
   * unless it is null, and returns it.
   */
  private static JsonRpcResponse recordResponse(
      ClewRequestObservationContext context, JsonRpcResponse response) {
    if (context == null) {
      return response;
    }
    context.setResponded(true);
    switch (response) {
      case JsonRpcError error -> context.setErrorCode(error.code());
      case JsonRpcResult result ->
          context.setError(result.result().path(IS_ERROR).asBoolean(false));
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
    if (result == null) {
      throw new IllegalStateException("Handler for " + request.method() + " returned null");
    }
    return new JsonRpcResult(request.id(), result);
  }

  /**
   * Returns the response for a failed request, or null if the request was cancelled: its transport
   * cancelled it, or it failed with an interrupt, which only a transport's cancel should cause.
   */
  private static JsonRpcResponse failureResponse(
      JsonRpcRequest request, RuntimeException e, ResponseSink sink, Observation observation) {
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
    if (e instanceof JsonRpcException clew) {
      return new JsonRpcError(request.id(), clew.code(), clew.getMessage(), clew.data());
    }
    if (LOG.isWarnEnabled()) {
      LOG.warn("Unhandled exception in handler for {}", LogSafe.clientString(request.method()), e);
    }
    recordError(observation, e, request);
    return internalError(request.id());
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
