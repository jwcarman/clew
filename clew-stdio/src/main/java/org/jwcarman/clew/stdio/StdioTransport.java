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

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.LogSafe;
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
import org.jwcarman.clew.stdio.LineReader.End;
import org.jwcarman.clew.stdio.LineReader.Line;
import org.jwcarman.clew.stdio.LineReader.Message;
import org.jwcarman.clew.stdio.LineReader.Oversized;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * MCP's stdio transport: reads newline-delimited JSON-RPC messages from one stream and writes the
 * output of each, a line per message, to another.
 *
 * <p>{@link #run()} reads on the calling thread. Each request runs on its own virtual thread named
 * {@code clew-request-N}, which inherits no inheritable thread-locals from the reader, so a slow
 * handler never stalls the reader, and the lines of concurrent requests never interleave. Each
 * request gets exactly one response, unless the transport cancelled it: the engine's, or, if an
 * exception leaves the engine, an internal error (-32603) with the request's id, which the request
 * thread writes after logging the exception at ERROR. An {@link Error} is not caught: its request
 * gets the same answer as the thread ends, and the thread's uncaught exception handler logs it at
 * ERROR. A line that is not JSON gets -32700, and one that is not a valid request, or is longer
 * than {@link StdioSettings#maxMessageBytes()}, gets -32600; both without an id, since none could
 * be read. A blank line is ignored, and a JSON-RPC response from the client is dropped, since this
 * server sends no requests of its own.
 *
 * <p>Every request is anonymous: one process serves the one client that launched it, and there is
 * no credential to resolve. stdio carries no headers, so a tool's {@code Mcp-Param-*} header
 * requirements are not enforced ({@link RequestContext#withoutHeaders()}). A notification is
 * dropped on the reader thread and logged at DEBUG, with one exception: {@code
 * notifications/cancelled} cancels the request it names if its handler keeps it open, as {@code
 * events/stream} does. Of any other request it is dropped too.
 *
 * <p>When the input ends, reading stops and the requests that are kept open are cancelled. The
 * others may finish and answer for up to {@link StdioSettings#shutdownGrace()}; then each one left
 * is cancelled. A cancelled request's sink reports {@code cancelRequested()}, its thread is
 * interrupted, and it writes nothing more. The set of running requests is the transport's only
 * state.
 */
public final class StdioTransport {

  private static final Logger LOG = LoggerFactory.getLogger(StdioTransport.class);

  private static final String CANCELLED = "notifications/cancelled";

  private final ClewEngine engine;
  private final JsonRpcCodec codec;
  private final InputStream in;
  private final LineWriter writer;
  private final StdioSettings settings;
  private final ThreadFactory threads =
      Thread.ofVirtual().name("clew-request-", 0).inheritInheritableThreadLocals(false).factory();
  private final Map<Thread, RunningRequest> inFlight = new ConcurrentHashMap<>();
  private final AtomicBoolean closed = new AtomicBoolean();

  /**
   * Creates a transport.
   *
   * @param engine the engine that handles each message
   * @param wire the clew wire mapper, which reads and writes the protocol messages
   * @param in the stream to read messages from, usually standard input
   * @param out the stream to write messages to, usually the real standard output
   * @param settings the line limit and shutdown grace
   */
  public StdioTransport(
      ClewEngine engine,
      JsonMapper wire,
      InputStream in,
      OutputStream out,
      StdioSettings settings) {
    this.engine = Objects.requireNonNull(engine, "engine");
    this.codec = new JsonRpcCodec(Objects.requireNonNull(wire, "wire"));
    this.in = Objects.requireNonNull(in, "in");
    this.writer = new LineWriter(Objects.requireNonNull(out, "out"), wire);
    this.settings = Objects.requireNonNull(settings, "settings");
  }

  /**
   * Serves messages until the input ends or {@link #close()} is called, then cancels the requests
   * that are kept open, lets the others answer for up to the shutdown grace and cancels the rest.
   * Blocks the calling thread throughout; if that thread is interrupted while waiting, every
   * request is cancelled at once.
   */
  public void run() {
    read();
    if (!closed.get()) {
      inFlight.values().forEach(RunningRequest::endIfKeptOpen);
      awaitInFlight();
    }
    cancelInFlight();
    writer.seal();
  }

  /**
   * Stops reading and cancels every request still running; nothing more is written. Safe to call
   * from any thread, and more than once.
   */
  public void close() {
    if (closed.getAndSet(true)) {
      return;
    }
    cancelInFlight();
    writer.seal();
    try {
      in.close();
    } catch (IOException e) {
      LOG.debug("Closing the input failed: {}", e.toString());
    }
  }

  private void read() {
    LineReader reader = new LineReader(in, settings.maxMessageBytes());
    while (!closed.get()) {
      Line line;
      try {
        line = reader.next();
      } catch (IOException e) {
        if (!closed.get()) {
          LOG.warn("Reading the input failed; treating it as ended: {}", e.toString());
        }
        return;
      }
      switch (line) {
        case End _ -> {
          return;
        }
        case Oversized _ ->
            writeError(
                null,
                new JsonRpcException.InvalidRequest(
                    "Message exceeds the %d-byte limit".formatted(settings.maxMessageBytes())));
        case Message(byte[] bytes) -> accept(bytes);
      }
    }
  }

  private void accept(byte[] bytes) {
    if (isBlank(bytes)) {
      return;
    }
    JsonNode body;
    try {
      body = codec.readTree(bytes);
    } catch (JsonRpcException e) {
      writeError(null, e);
      return;
    }
    if (isResponse(body)) {
      LOG.debug("Dropped a JSON-RPC response from the client; this server sends no requests");
      return;
    }
    JsonRpcMessage message;
    try {
      message = codec.parse(body);
    } catch (JsonRpcException e) {
      // Over stdio the id is the only link between an error and its request, so echo it if valid.
      writeError(readableId(body), e);
      return;
    }
    switch (message) {
      case JsonRpcRequest request -> start(request);
      case JsonRpcNotification notification -> accept(notification);
      case JsonRpcResponse _ ->
          throw new IllegalStateException("The codec never parses a response");
    }
  }

  /**
   * Passes a cancel on to the request it names, which ends if it is kept open. Nothing else in a
   * notification needs the server.
   */
  private void accept(JsonRpcNotification notification) {
    List<RunningRequest> named = cancelledBy(notification);
    if (named.isEmpty() && LOG.isDebugEnabled()) {
      LOG.debug("Ignoring notification {}", LogSafe.clientString(notification.method()));
    }
    named.forEach(RunningRequest::endIfKeptOpen);
  }

  /**
   * Returns the running requests with the id that a cancel names; none for another notification.
   */
  private List<RunningRequest> cancelledBy(JsonRpcNotification notification) {
    if (!CANCELLED.equals(notification.method()) || notification.params() == null) {
      return List.of();
    }
    JsonNode id = notification.params().path("requestId");
    return inFlight.values().stream().filter(request -> request.hasId(id)).toList();
  }

  /** Runs a request on a new virtual thread, tracked as in flight until it ends. */
  private void start(JsonRpcRequest request) {
    Thread thread =
        threads.newThread(() -> {
          try {
            serve(request);
          } finally {
            inFlight.remove(Thread.currentThread());
          }
        });
    // A thread that inherits no thread-locals gets the system class loader, which cannot see the
    // application's classes in an executable jar.
    thread.setContextClassLoader(Thread.currentThread().getContextClassLoader());
    thread.setUncaughtExceptionHandler((ended, thrown) -> uncaught(request, ended, thrown));
    inFlight.put(thread, new RunningRequest(request.id(), thread));
    thread.start();
  }

  /**
   * Serves one request on its own thread, the stdio transport's one edge: an exception that leaves
   * the engine is logged here, through SLF4J, and the request is answered with an internal error
   * unless it already was. One that leaves a request the transport cancelled is logged at DEBUG
   * only, and nothing is written. An {@link Error} is answered alike, and goes on to {@link
   * #uncaught}.
   */
  private void serve(JsonRpcRequest request) {
    StdioResponseSink sink =
        new StdioResponseSink(writer, codec, inFlight.get(Thread.currentThread()));
    try {
      handle(request, sink);
    } catch (RuntimeException e) {
      if (sink.cancelRequested()) {
        LOG.debug(
            "Request {} cancelled; no response sent", LogSafe.clientString(request.method()), e);
      } else {
        LOG.error("Request thread for {} failed", LogSafe.clientString(request.method()), e);
      }
    } finally {
      if (!sink.responded() && !sink.cancelRequested()) {
        // An interrupt the request was left with would fail the write.
        Thread.interrupted();
        sink.respond(
            engine.withServerInfo(
                new JsonRpcError(
                    request.id(),
                    ErrorCodes.INTERNAL_ERROR,
                    ErrorCodes.INTERNAL_ERROR_MESSAGE,
                    null)));
      }
    }
  }

  /**
   * Logs the {@link Error} that ended a request's thread, then passes it to the JVM's default
   * handler if the application set one, since a thread with a handler of its own bypasses it.
   */
  private static void uncaught(JsonRpcRequest request, Thread thread, Throwable thrown) {
    try {
      LOG.error("Request thread for {} failed", LogSafe.clientString(request.method()), thrown);
    } finally {
      // Also when logging fails, as it may after an OutOfMemoryError.
      Thread.UncaughtExceptionHandler applications = Thread.getDefaultUncaughtExceptionHandler();
      if (applications != null) {
        applications.uncaughtException(thread, thrown);
      }
    }
  }

  private void handle(JsonRpcRequest request, StdioResponseSink sink) {
    RequestContext context;
    try {
      context = RequestContext.of(RequestMeta.parse(request.params())).withoutHeaders();
    } catch (JsonRpcException e) {
      sink.respond(engine.withServerInfo(errorOf(request.id(), e)));
      return;
    }
    engine.handle(request, context, sink);
  }

  /** Waits up to the shutdown grace for every request still running to end. */
  private void awaitInFlight() {
    long deadline = System.nanoTime() + settings.shutdownGrace().toNanos();
    for (Thread thread : List.copyOf(inFlight.keySet())) {
      long left = Math.max(1L, deadline - System.nanoTime());
      try {
        if (!thread.join(Duration.ofNanos(left))) {
          return;
        }
      } catch (InterruptedException _) {
        Thread.currentThread().interrupt();
        return;
      }
    }
  }

  /** Cancels every request still running; it writes nothing more. */
  private void cancelInFlight() {
    inFlight.forEach((thread, request) -> {
      request.cancel();
      LOG.info("Cancelled request on {} at shutdown", thread.getName());
    });
  }

  /**
   * Writes an error for a line that never became a request. It carries the line's id when one could
   * be read, and no id otherwise: MCP's request id is a string or an integer, never null.
   */
  private void writeError(JsonNode id, JsonRpcException e) {
    LOG.debug("Rejected a line: {}", e.getMessage());
    writer.write(codec.write(engine.withServerInfo(errorOf(id, e))));
  }

  /** Returns the message's id if it is a valid request id (a string or an integer), else null. */
  private static JsonNode readableId(JsonNode body) {
    JsonNode id = body.path("id");
    return id.isString() || id.isIntegralNumber() ? id : null;
  }

  private static JsonRpcResponse errorOf(JsonNode id, JsonRpcException e) {
    return new JsonRpcError(id, e.code(), e.getMessage(), e.data());
  }

  private static boolean isResponse(JsonNode body) {
    return !body.has("method") && (body.has("result") || body.has("error"));
  }

  private static boolean isBlank(byte[] bytes) {
    for (byte b : bytes) {
      if (b != ' ' && b != '\t' && b != '\r') {
        return false;
      }
    }
    return true;
  }
}
