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

import io.micrometer.context.ContextSnapshotFactory;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ThreadFactory;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.LogSafe;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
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
 * context-propagation snapshot of the servlet thread, while the servlet thread returns at once with
 * a {@link DeferredResult}. The handler's thread never touches the servlet response: its first
 * output completes the {@code DeferredResult} with a {@link ResponseEntity} that carries the
 * status, the headers and a {@link ResponseBodyEmitter}, so Spring writes status and headers on a
 * container thread and the handler's thread only sends body text through the emitter. Whether the
 * response is plain JSON or an event stream is decided then. Before that hand-over, the {@code
 * DeferredResult}'s timeout (the request timed out) and error callbacks end the request; after it,
 * the emitter's completion, timeout and error callbacks do. Either way they interrupt the handler
 * thread and never write. {@code GET} and {@code DELETE} get Spring's 405 with {@code Allow: POST};
 * session and resumption headers are ignored.
 *
 * <p>A plain call is cancelled only by its own exchange ending early: the client disconnects, the
 * exchange fails, or {@code clew.http.request-timeout} passes. A {@code notifications/cancelled} is
 * accepted with 202 like any other notification and does not touch the running call. The caller's
 * identity is what the {@link ClewIdentityResolver} makes of the servlet request.
 */
@Controller
@RequestMapping("${clew.http.path:/mcp}")
public class ClewHttpController {

  private static final Logger LOG = LoggerFactory.getLogger(ClewHttpController.class);

  private static final String RESPONSE_NOT_ACCEPTED = "A server does not accept JSON-RPC responses";

  private static final Set<String> LOOPBACK_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]");

  private final ClewEngine engine;
  private final JsonRpcCodec codec;
  private final ClewHttpSettings settings;
  private final ClewIdentityResolver identities;
  private final HeaderValidator headerValidator = new HeaderValidator();
  private final ContextSnapshotFactory snapshots = ContextSnapshotFactory.builder().build();
  private final ThreadFactory threads = Thread.ofVirtual().name("clew-request-", 0).factory();

  /**
   * Creates a controller that serves the engine, taking the caller's identity from the servlet
   * request's user principal ({@link ClewIdentityResolver#fromUserPrincipal()}).
   */
  public ClewHttpController(ClewEngine engine, JsonRpcCodec codec, ClewHttpSettings settings) {
    this(engine, codec, settings, ClewIdentityResolver.fromUserPrincipal());
  }

  /**
   * Creates a controller that serves the engine, resolving each caller with {@code identities}.
   * Spring uses this constructor when it builds the controller.
   */
  @Autowired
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
    RequestContext context;
    try {
      headerValidator.validate(headers, message);
      context =
          contextOf(message, headers)
              .withIdentity(identityOf(request))
              .withParamHeaders(headerValidator.paramHeaders(headers));
    } catch (JsonRpcException e) {
      return writeError(response, HttpServletResponse.SC_BAD_REQUEST, idOf(message), e);
    }
    return switch (message) {
      case JsonRpcRequest r -> startRequest(r, context);
      case JsonRpcNotification n -> acceptNotification(n, context, response);
      // HeaderValidator has already rejected a response.
      case JsonRpcResponse _ -> throw new IllegalStateException(RESPONSE_NOT_ACCEPTED);
    };
  }

  /**
   * Returns the context of a message whose headers passed. The {@code MCP-Protocol-Version} header
   * must name a supported version first, so an older client always gets the supported list to
   * negotiate with; then a request's {@code _meta} is validated, while a notification, which
   * carries no {@code _meta} version, takes the header's.
   *
   * @throws JsonRpcException.ProtocolError if the header's version is unsupported
   * @throws JsonRpcException.InvalidParams if a request's {@code _meta} is missing or invalid
   */
  private static RequestContext contextOf(JsonRpcMessage message, HttpHeaders headers) {
    String version = headers.getFirst(HeaderValidator.PROTOCOL_VERSION_HEADER);
    ProtocolVersions.requireSupported(version);
    return switch (message) {
      case JsonRpcRequest r -> RequestContext.of(RequestMeta.parse(r.params()));
      case JsonRpcNotification _ -> RequestContext.of(RequestMeta.notification(version));
      case JsonRpcResponse _ -> throw new IllegalStateException(RESPONSE_NOT_ACCEPTED);
    };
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

  private DeferredResult<ResponseEntity<ResponseBodyEmitter>> startRequest(
      JsonRpcRequest request, RequestContext context) {
    long startNanos = System.nanoTime();
    Duration timeout = settings.requestTimeout();
    // Spring reads a timeout of 0 as none, so a nonzero timeout is at least 1 ms.
    long timeoutMillis = timeout.isZero() ? 0L : Math.max(1L, timeout.toMillis());
    RequestLifecycle lifecycle = new RequestLifecycle();
    DeferredResult<ResponseEntity<ResponseBodyEmitter>> result =
        new DeferredResult<>(timeoutMillis);
    // These callbacks cover only the time before the hand-over: a timeout means the request timed
    // out before any output, an error that the exchange failed. After the hand-over the emitter's
    // callbacks own the lifecycle. No onCompletion: another container or a later Spring may fire it
    // at the hand-over, which would interrupt a streaming handler. On Spring 7 with Tomcat it fires
    // only when the whole exchange ends, so no test can catch that mistake; keep it out.
    result.onTimeout(lifecycle::close);
    result.onError(_ -> lifecycle.close());
    HttpResponseSink sink = new HttpResponseSink(result, codec, lifecycle, timeout, startNanos);
    start(() -> run(request, context, sink, lifecycle));
    return result;
  }

  /**
   * Runs {@code task} on a new virtual thread named {@code clew-request-N}, inside a snapshot of
   * the calling (servlet) thread's context: every {@code ThreadLocal} registered with Micrometer's
   * context-propagation, such as the security context, the current observation and the MDC when
   * their libraries register them.
   */
  private void start(Runnable task) {
    threads.newThread(snapshots.captureAll().wrap(task)).start();
  }

  private void run(
      JsonRpcRequest request,
      RequestContext context,
      HttpResponseSink sink,
      RequestLifecycle lifecycle) {
    lifecycle.bind();
    Throwable failure = null;
    try {
      engine.handle(request, context, sink);
    } catch (Error e) {
      // A tool's Error (an assertion, OutOfMemoryError, a linkage failure) arrives here by design.
      failure = e;
      LOG.error("Request {} failed with an Error", LogSafe.clientString(request.method()), e);
    } catch (RuntimeException e) {
      failure = e;
      LOG.error(
          "Request {} failed with an exception the engine did not handle",
          LogSafe.clientString(request.method()),
          e);
    } finally {
      lifecycle.finish();
    }
    if (failure != null) {
      sink.abort(engine.withServerInfo(internalError(request.id())));
    } else if (!sink.responded() && !lifecycle.isClosed()) {
      // The engine sends nothing for a request it judges cancelled, but only the transport knows
      // whether the client really went away. It is still here, so answer it rather than end the
      // exchange with an empty body. The interrupt that misled the engine no longer matters.
      Thread.interrupted();
      LOG.warn(
          "Request {} ended without a response while its client was still connected; sent an"
              + " internal error",
          LogSafe.clientString(request.method()));
      sink.abort(engine.withServerInfo(internalError(request.id())));
    } else {
      sink.complete();
    }
    if (failure instanceof VirtualMachineError fatal) {
      throw fatal;
    }
  }

  private DeferredResult<ResponseEntity<ResponseBodyEmitter>> acceptNotification(
      JsonRpcNotification notification, RequestContext context, HttpServletResponse response) {
    start(() -> runNotification(notification, context));
    response.setStatus(HttpServletResponse.SC_ACCEPTED);
    return null;
  }

  private void runNotification(JsonRpcNotification notification, RequestContext context) {
    try {
      engine.handleNotification(notification, context);
    } catch (VirtualMachineError fatal) {
      throw fatal;
    } catch (RuntimeException | Error e) {
      LOG.error("Notification {} failed", LogSafe.clientString(notification.method()), e);
    }
  }

  private static JsonRpcError internalError(JsonNode id) {
    return new JsonRpcError(id, ErrorCodes.INTERNAL_ERROR, ErrorCodes.INTERNAL_ERROR_MESSAGE, null);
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
