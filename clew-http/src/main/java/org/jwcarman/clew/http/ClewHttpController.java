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
package org.jwcarman.clew.http;

import io.micrometer.context.ContextSnapshot;
import io.micrometer.context.ContextSnapshotFactory;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ThreadFactory;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.LogSafe;
import org.jwcarman.clew.engine.NetworkPeer;
import org.jwcarman.clew.engine.ProtocolVersions;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcError;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcMessage;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcRequest;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.context.request.async.DeferredResult;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import tools.jackson.databind.JsonNode;

/**
 * Serves MCP's Streamable HTTP transport: {@code POST} of one JSON-RPC message to the endpoint.
 *
 * <p>Each request runs on its own virtual thread, named {@code clew-request-N} and carrying a
 * context-propagation snapshot of the servlet thread but none of its inheritable thread-locals,
 * while the servlet thread returns at once with a {@link DeferredResult}. The engine sends the
 * request's one response. The handler's thread never touches the servlet response: its first output
 * completes the {@code DeferredResult} with a {@link ResponseEntity} that carries the status, the
 * headers and a {@link ResponseBodyEmitter}, so Spring writes status and headers on a container
 * thread and the handler's thread only sends body text through the emitter. Whether the response is
 * plain JSON or an event stream is decided then. Before that hand-over, the {@code
 * DeferredResult}'s timeout (the request timed out) and error callbacks end the request; after it,
 * the emitter's completion, timeout and error callbacks do. Either way they interrupt the handler
 * thread and never write. {@code GET} and {@code DELETE} get Spring's 405 with {@code Allow: POST};
 * session and resumption headers are ignored.
 *
 * <p>An exception that leaves the engine is handed to Spring MVC, as the request's error result or,
 * once a response has started, by completing its emitter with it; this controller's own exception
 * handler then answers it with one JSON-RPC internal error (-32603) carrying the request's id, and
 * logs it at ERROR. It handles only clew's own request failures: Spring answers its own exceptions,
 * a request timeout among them, as it always does. An {@link Error} is not caught: the request is
 * answered with the same internal error as its thread ends, and the thread's uncaught exception
 * handler logs it at ERROR.
 *
 * <p>A plain call is cancelled only by its own exchange ending early: the client disconnects, the
 * exchange fails, or {@code clew.http.request-timeout} passes. That timeout does not end an event
 * stream whose handler keeps it open, such as {@code events/stream}. A notification whose headers
 * pass is answered with 202 on the servlet thread and logged at DEBUG; a {@code
 * notifications/cancelled} does not touch the running call. The caller's identity is what the
 * {@link ClewIdentityResolver} makes of the servlet request.
 */
@Controller
@RequestMapping("${clew.http.path:/mcp}")
public class ClewHttpController {

  private static final Logger LOG = LoggerFactory.getLogger(ClewHttpController.class);

  private static final String RESPONSE_NOT_ACCEPTED = "A server does not accept JSON-RPC responses";

  /**
   * The servlet request attribute that holds the JSON-RPC id of the request being served, set once
   * the body has parsed as a request, for the exception handler to answer with.
   */
  static final String REQUEST_ID_ATTRIBUTE = ClewHttpController.class.getName() + ".requestId";

  private static final Set<String> LOOPBACK_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]");

  private final ClewEngine engine;
  private final JsonRpcCodec codec;
  private final ClewHttpSettings settings;
  private final ClewIdentityResolver identities;
  private final HeaderValidator headerValidator = new HeaderValidator();
  private final ContextSnapshotFactory snapshots = ContextSnapshotFactory.builder().build();
  private final ThreadFactory threads =
      Thread.ofVirtual().name("clew-request-", 0).inheritInheritableThreadLocals(false).factory();

  /** Creates a controller that serves the engine, resolving each caller with {@code identities}. */
  public ClewHttpController(
      ClewEngine engine,
      JsonRpcCodec codec,
      ClewHttpSettings settings,
      ClewIdentityResolver identities) {
    this.engine = Objects.requireNonNull(engine, "engine");
    this.codec = Objects.requireNonNull(codec, "codec");
    this.settings = Objects.requireNonNull(settings, "settings");
    this.identities = Objects.requireNonNull(identities, "identities");
  }

  /**
   * Handles one JSON-RPC request or notification. Rejections and the 202 for a notification are
   * written on the servlet thread and return {@code null}.
   */
  @PostMapping
  public DeferredResult<ResponseEntity<ResponseBodyEmitter>> post(
      @RequestHeader HttpHeaders headers, HttpServletRequest request, HttpServletResponse response)
      throws IOException {
    if (!acceptsJsonAndEventStream(headers)) {
      return reject(response, HttpServletResponse.SC_NOT_ACCEPTABLE);
    }
    if (!originAllowed(headers.getOrigin())) {
      return reject(response, HttpServletResponse.SC_FORBIDDEN);
    }
    if (!isJson(headers)) {
      return reject(response, HttpServletResponse.SC_UNSUPPORTED_MEDIA_TYPE);
    }
    Optional<byte[]> body = readBody(request);
    if (body.isEmpty()) {
      return reject(response, HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
    }
    JsonRpcMessage message;
    try {
      message = codec.parse(codec.readTree(body.get()));
    } catch (JsonRpcException e) {
      return writeError(response, HttpServletResponse.SC_BAD_REQUEST, null, e);
    }
    // Every rejection before dispatch is 400, whatever its JSON-RPC code.
    try {
      headerValidator.validate(headers, message);
      // The header's version comes first, so an older client always gets the supported list to
      // negotiate with.
      ProtocolVersions.requireSupported(headers.getFirst(HeaderValidator.PROTOCOL_VERSION_HEADER));
    } catch (JsonRpcException e) {
      return writeError(response, HttpServletResponse.SC_BAD_REQUEST, idOf(message), e);
    }
    return switch (message) {
      case JsonRpcRequest r -> {
        request.setAttribute(REQUEST_ID_ATTRIBUTE, r.id());
        yield startRequest(r, headers, request, response);
      }
      case JsonRpcNotification n -> acceptNotification(n, response);
      // HeaderValidator has already rejected a response.
      case JsonRpcResponse _ -> throw new IllegalStateException(RESPONSE_NOT_ACCEPTED);
    };
  }

  /**
   * Answers a notification whose headers passed with 202 on the servlet thread. Nothing in a
   * notification needs the server, {@code notifications/cancelled} included: a plain call is
   * cancelled only by its own exchange ending.
   */
  private static DeferredResult<ResponseEntity<ResponseBodyEmitter>> acceptNotification(
      JsonRpcNotification notification, HttpServletResponse response) {
    if (LOG.isDebugEnabled()) {
      LOG.debug("Ignoring notification {}", LogSafe.clientString(notification.method()));
    }
    response.setStatus(HttpServletResponse.SC_ACCEPTED);
    return null;
  }

  /**
   * Returns the caller's identity, as the resolver gives it.
   *
   * @throws IllegalStateException if the resolver returned null
   */
  private ClewIdentity identityOf(HttpServletRequest request) {
    ClewIdentity identity = identities.resolve(request);
    if (identity == null) {
      throw new IllegalStateException("The ClewIdentityResolver returned null");
    }
    return identity;
  }

  /** When the caller's credential expires; null if it does not, or if that is not known. */
  private Instant expiryOf(HttpServletRequest servletRequest) {
    Optional<Instant> expiry = identities.credentialExpiry(servletRequest);
    if (expiry == null) {
      throw new IllegalStateException(
          "The ClewIdentityResolver returned null for the credential's expiry");
    }
    return expiry.orElse(null);
  }

  /** Returns the id of a request, or null for a notification, which has none. */
  private static JsonNode idOf(JsonRpcMessage message) {
    return message instanceof JsonRpcRequest request ? request.id() : null;
  }

  /** Reads the body, or returns empty if it exceeds the limit (declared or not). */
  private Optional<byte[]> readBody(HttpServletRequest request) throws IOException {
    int limit = settings.maxRequestBytes();
    if (request.getContentLengthLong() > limit) {
      return Optional.empty();
    }
    byte[] bytes = request.getInputStream().readNBytes(limit + 1);
    return bytes.length > limit ? Optional.empty() : Optional.of(bytes);
  }

  /**
   * Starts a request whose headers passed, once its {@code _meta} is valid and its caller resolved.
   *
   * @throws IllegalStateException if the identity resolver returned null, for the identity or for
   *     the credential's expiry
   */
  private DeferredResult<ResponseEntity<ResponseBodyEmitter>> startRequest(
      JsonRpcRequest request,
      HttpHeaders headers,
      HttpServletRequest servletRequest,
      HttpServletResponse response)
      throws IOException {
    RequestContext context;
    try {
      context =
          RequestContext.of(RequestMeta.parse(request.params()))
              .withIdentity(identityOf(servletRequest))
              .withCredentialExpiry(expiryOf(servletRequest))
              .withParamHeaders(headerValidator.paramHeaders(headers))
              .withPeer(
                  NetworkPeer.http(
                      servletRequest.getProtocol(),
                      servletRequest.getRemoteAddr(),
                      servletRequest.getRemotePort()));
    } catch (JsonRpcException e) {
      return writeError(response, HttpServletResponse.SC_BAD_REQUEST, request.id(), e);
    }
    long startNanos = System.nanoTime();
    Duration timeout = settings.requestTimeout();
    // Spring reads a timeout of 0 as none, so a nonzero timeout is at least 1 ms.
    long timeoutMillis = timeout.isZero() ? 0L : Math.max(1L, HttpResponseSink.millisOf(timeout));
    RequestLifecycle lifecycle = new RequestLifecycle();
    DeferredResult<ResponseEntity<ResponseBodyEmitter>> result =
        new DeferredResult<>(timeoutMillis);
    // These callbacks cover only the time before the hand-over: a timeout means the request timed
    // out before any output, and is recorded as one for the observation; an error that the
    // exchange failed. After the hand-over the emitter's callbacks own the lifecycle. No
    // onCompletion: another container or a later Spring may fire it at the hand-over, which would
    // interrupt a streaming handler. On Spring 7 with Tomcat it fires only when the whole exchange
    // ends, so no test can catch that mistake; keep it out.
    result.onTimeout(lifecycle::timeOut);
    result.onError(_ -> lifecycle.close());
    HttpResponseSink sink = new HttpResponseSink(result, codec, lifecycle, timeout, startNanos);
    // A snapshot of the servlet thread's context: every ThreadLocal registered with Micrometer's
    // context-propagation, such as the security context, the current observation and the MDC when
    // their libraries register them. The request thread restores it.
    ContextSnapshot snapshot = snapshots.captureAll();
    Thread thread = threads.newThread(() -> run(snapshot, request, context, sink, lifecycle));
    // A thread that inherits no thread-locals gets the system class loader, which cannot see the
    // application's classes in an executable jar.
    thread.setContextClassLoader(Thread.currentThread().getContextClassLoader());
    thread.setUncaughtExceptionHandler((ended, thrown) -> uncaught(request, ended, thrown));
    thread.start();
    return result;
  }

  /**
   * Runs the request on its own thread, named {@code clew-request-N}, inside {@code snapshot}. The
   * engine sends the one response, and the exchange is then completed. The thread is the edge of
   * the request: an exception that leaves it, restoring the snapshot or from the engine, is handed
   * to Spring MVC, which passes it to {@link #requestFailed}. An {@link Error} goes on to {@link
   * #uncaught}, once the request is answered.
   */
  private void run(
      ContextSnapshot snapshot,
      JsonRpcRequest request,
      RequestContext context,
      HttpResponseSink sink,
      RequestLifecycle lifecycle) {
    boolean errorLeaving = true;
    try (var _ = snapshot.setThreadLocals()) {
      lifecycle.bind();
      try {
        engine.handle(request, context, sink);
      } finally {
        lifecycle.finish();
      }
      sink.complete();
      errorLeaving = false;
    } catch (RuntimeException e) {
      errorLeaving = false;
      if (sink.fail(new RequestFailure(e), internalError(request)) && LOG.isErrorEnabled()) {
        // Answered on the event stream, so the exception handler, which logs, is not reached.
        LOG.error("Request {} failed", LogSafe.clientString(String.valueOf(request.id())), e);
      }
    } finally {
      if (errorLeaving) {
        sink.end(internalError(request));
      }
    }
  }

  private JsonRpcResponse internalError(JsonRpcRequest request) {
    return engine.withServerInfo(
        new JsonRpcError(
            request.id(), ErrorCodes.INTERNAL_ERROR, ErrorCodes.INTERNAL_ERROR_MESSAGE, null));
  }

  /**
   * Logs the {@link Error} that ended a request's thread, then passes it to the JVM's default
   * handler if the application set one, since a thread with a handler of its own bypasses it.
   */
  private static void uncaught(JsonRpcRequest request, Thread thread, Throwable thrown) {
    try {
      if (LOG.isErrorEnabled()) {
        LOG.error("Request {} failed", LogSafe.clientString(String.valueOf(request.id())), thrown);
      }
    } finally {
      // Also when logging fails, as it may after an OutOfMemoryError.
      Thread.UncaughtExceptionHandler applications = Thread.getDefaultUncaughtExceptionHandler();
      if (applications != null) {
        applications.uncaughtException(thread, thrown);
      }
    }
  }

  /**
   * Answers a request whose thread failed with one JSON-RPC internal error carrying the request's
   * id, written like every other response, with the server info, and logged once at ERROR. A
   * request whose event stream had started is answered on the stream instead (see {@link
   * HttpResponseSink#fail}) and never reaches this handler. If a response had already been sent, it
   * cannot change any more: the failure is only logged, and the exchange ends with it.
   */
  @ExceptionHandler
  ResponseEntity<String> requestFailed(
      RequestFailure failure, HttpServletRequest request, HttpServletResponse response) {
    JsonNode id = (JsonNode) request.getAttribute(REQUEST_ID_ATTRIBUTE);
    if (LOG.isErrorEnabled()) {
      LOG.error("Request {} failed", LogSafe.clientString(String.valueOf(id)), failure.getCause());
    }
    if (response.isCommitted()) {
      return null;
    }
    JsonRpcError error =
        new JsonRpcError(id, ErrorCodes.INTERNAL_ERROR, ErrorCodes.INTERNAL_ERROR_MESSAGE, null);
    return ResponseEntity.status(ErrorStatus.httpStatus(error.code()))
        .contentType(MediaType.APPLICATION_JSON)
        .body(codec.write(engine.withServerInfo(error)).toString());
  }

  private static DeferredResult<ResponseEntity<ResponseBodyEmitter>> reject(
      HttpServletResponse response, int status) {
    response.setStatus(status);
    return null;
  }

  /**
   * Writes an error for a message that never reached the engine; a null id is omitted. Like every
   * JSON-RPC body this layer writes, it carries the engine's server info. The rejections that are a
   * bare status with no body (406, 403, 415 and 413) have nowhere to carry it.
   */
  private DeferredResult<ResponseEntity<ResponseBodyEmitter>> writeError(
      HttpServletResponse response, int status, JsonNode id, JsonRpcException e)
      throws IOException {
    JsonRpcResponse error =
        engine.withServerInfo(new JsonRpcError(id, e.code(), e.getMessage(), e.data()));
    response.setStatus(status);
    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
    response
        .getOutputStream()
        .write(codec.write(error).toString().getBytes(StandardCharsets.UTF_8));
    return null;
  }

  private static boolean acceptsJsonAndEventStream(HttpHeaders headers) {
    try {
      var accept = headers.getAccept();
      return accept.stream().anyMatch(range -> range.includes(MediaType.APPLICATION_JSON))
          && accept.stream().anyMatch(range -> range.includes(MediaType.TEXT_EVENT_STREAM));
    } catch (IllegalArgumentException _) {
      return false;
    }
  }

  /**
   * Returns whether the body is declared as JSON; parameters such as {@code charset} are allowed.
   */
  private static boolean isJson(HttpHeaders headers) {
    try {
      MediaType type = headers.getContentType();
      // MimeType lower-cases both parts, so plain equality is case-insensitive.
      return type != null
          && MediaType.APPLICATION_JSON.getType().equals(type.getType())
          && MediaType.APPLICATION_JSON.getSubtype().equals(type.getSubtype());
    } catch (IllegalArgumentException _) {
      return false;
    }
  }

  private boolean originAllowed(String origin) {
    if (origin == null) {
      return true;
    }
    if (settings.allowedOrigins().isEmpty()) {
      return isLoopbackOrigin(origin);
    }
    return settings.allowedOrigins().contains(origin);
  }

  /**
   * Accepts a loopback origin on any port. The request's own Host is not trusted: after DNS
   * rebinding a browser sends a hostile name as both Host and Origin.
   */
  private static boolean isLoopbackOrigin(String origin) {
    try {
      String host = new URI(origin).getHost();
      return host != null && LOOPBACK_HOSTS.contains(host.toLowerCase(Locale.ROOT));
    } catch (URISyntaxException _) {
      return false;
    }
  }
}
