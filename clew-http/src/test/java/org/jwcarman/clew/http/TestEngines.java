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

import io.swagger.v3.oas.annotations.media.Schema;
import java.lang.reflect.Method;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.jwcarman.clew.api.ClewParam;
import org.jwcarman.clew.api.Progress;
import org.jwcarman.clew.api.error.ClewToolException;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.ClewToolContext;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.apps.AppViews;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.encryption.EncryptionKeys;
import org.jwcarman.clew.engine.handler.ExceptionTranslators;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.handler.HandlerInvoker;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.observe.ClewObservations;
import org.jwcarman.clew.engine.replay.ElicitationShapes;
import org.jwcarman.clew.engine.replay.Replay;
import org.jwcarman.clew.engine.replay.ReplaySettings;
import org.jwcarman.clew.engine.replay.RequestStateCodec;
import org.jwcarman.clew.engine.replay.Round;
import org.jwcarman.clew.engine.tool.RegisteredTool;
import org.jwcarman.clew.engine.tool.ToolHandlers;
import org.jwcarman.clew.engine.tool.ToolRegistry;
import org.jwcarman.clew.engine.tool.ToolResultMapper;
import org.jwcarman.clew.engine.tool.ToolSchemaGenerator;
import org.jwcarman.clew.engine.tool.ToolSignature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Builds engines for the transport tests: a few tools plus hand-registered methods. */
final class TestEngines {

  static final JsonMapper JSON = JsonMapper.builder().build();

  /** The settings the properties bind by default: loopback origins, 4 MiB bodies, five minutes. */
  static final ClewHttpSettings SETTINGS =
      new ClewHttpSettings(List.of(), 4 * 1024 * 1024, Duration.ofMinutes(5));

  /** The replay the tools, and the hand-registered methods that build a context, run in. */
  static final Replay REPLAY =
      new Replay(
          new RequestStateCodec(EncryptionKeys.ephemeral(), JSON),
          new Round.Services(new ElicitationShapes(JSON), JSON, JSON, ReplaySettings.DEFAULTS),
          Clock.systemUTC());

  /** A value the tests set on the servlet thread, to check it reaches the tool's thread. */
  static final ThreadLocal<String> CALLER = new ThreadLocal<>();

  /**
   * Released once a response has switched to SSE, which a container thread does after the first
   * notification. A handler that must still be running at that moment waits for it; a test that
   * calls one installs a fresh latch and releases it when it sees the switch.
   *
   * <p>Integration tests in {@code clew-http} run serially (failsafe's default; do not enable
   * parallel forks), which is why the latch is static.
   */
  static final AtomicReference<CountDownLatch> SWITCHED_TO_SSE =
      new AtomicReference<>(new CountDownLatch(0));

  /** What the {@code ask} tool asks for. */
  public record Name(String name) {}

  /** An error a tool dies of, with a message no client may see. */
  static final class Broken extends LinkageError {
    private static final long serialVersionUID = 1L;

    /** The request's thread, for a test to wait for its end. */
    final transient Thread thread = Thread.currentThread();

    Broken() {
      super("a secret detail");
    }
  }

  /** Tools the transport tests call. */
  public static class Tools {
    @ClewTool(description = "Greet")
    public String greet(@Schema(description = "The name") String name) {
      return "Hello, " + name;
    }

    @ClewTool(description = "Boom")
    public String boom() {
      throw new ClewToolException("kaboom");
    }

    @ClewTool(description = "Broken")
    public String broken() {
      throw new Broken();
    }

    /** Reports progress, which starts the event stream, then dies of an error. */
    @ClewTool(description = "Progress then broken")
    public String progressThenBroken(ClewToolContext ctx) {
      ctx.progress(Progress.of(1));
      throw new Broken();
    }

    /** Reports the propagated caller and the name of the thread the tool runs on. */
    @ClewTool(description = "Who am i")
    public String whoAmI() {
      return CALLER.get() + " on " + Thread.currentThread().getName();
    }

    /** Reports the identity the handler's context carries, claims included. */
    @ClewTool(description = "Who is")
    public String whoIs(ClewToolContext ctx) {
      return ctx.identity() + " " + ctx.identity().claims().getString("email").orElse("no email");
    }

    /** Fails with an interrupt in its cause chain although nothing interrupted the thread. */
    @ClewTool(description = "Stray interrupt")
    public String strayInterrupt() {
      throw new IllegalStateException(new InterruptedException("not a cancellation"));
    }

    /** Mirrors its argument into the {@code Mcp-Param-Region} header. */
    @ClewTool(description = "Route")
    public String route(
        @Schema(description = "The region") @ClewParam(header = "Region") String region) {
      return "routed to " + region;
    }

    /** Asks the user a question, which a client without the elicitation capability cannot get. */
    @ClewTool(description = "Ask")
    public String ask(ClewToolContext ctx) {
      return ctx.elicit("user_name", "What is your name?", Name.class).orElseThrow().name();
    }

    /** Reports two progress steps, then answers. */
    @ClewTool(description = "Progress")
    public String progress(ClewToolContext ctx) {
      ctx.progress(Progress.of(1).withTotal(2).withMessage("half"));
      ctx.progress(Progress.of(2).withTotal(2));
      return "progressed";
    }

    /**
     * Reports progress, waits until the response has switched to SSE, reports again, then answers
     * whether anything interrupted it: the switch must not.
     */
    @ClewTool(description = "Slow progress")
    public String slowProgress(ClewToolContext ctx) {
      ctx.progress(Progress.of(1).withTotal(2));
      boolean interrupted = false;
      try {
        awaitSwitchToSse();
      } catch (InterruptedException _) {
        interrupted = true;
        Thread.currentThread().interrupt();
      }
      ctx.progress(Progress.of(2).withTotal(2));
      return interrupted || ctx.isCancelled() ? "interrupted" : "uninterrupted";
    }
  }

  private TestEngines() {}

  /**
   * Waits for {@link #SWITCHED_TO_SSE}.
   *
   * @throws IllegalStateException if the response has not switched within five seconds
   */
  static void awaitSwitchToSse() throws InterruptedException {
    if (!SWITCHED_TO_SSE.get().await(5, TimeUnit.SECONDS)) {
      throw new IllegalStateException("The response never switched to SSE");
    }
  }

  /**
   * Returns an engine with the tools, {@code test/notify}, {@code test/principal} (echoes the
   * context's principal), {@code test/param-headers} (echoes the context's {@code Mcp-Param-*}
   * headers), {@code test/fail}, {@code test/error}, {@code test/notify-then-error} (notifies, then
   * fails with an exception that leaves the engine) and the extras.
   */
  static ClewEngine create(Consumer<MethodRegistry> extras) {
    return create(extras, null, ClewObservations.NOOP);
  }

  /** Like {@link #create(Consumer)}, with an engine that adds {@code serverInfo} to responses. */
  static ClewEngine create(JsonNode serverInfo) {
    return create(methods -> {}, serverInfo, ClewObservations.NOOP);
  }

  /** Like {@link #create()}, with an engine that observes each request in {@code observations}. */
  static ClewEngine create(ClewObservations observations) {
    return create(methods -> {}, null, observations);
  }

  private static ClewEngine create(
      Consumer<MethodRegistry> extras, JsonNode serverInfo, ClewObservations observations) {
    MethodRegistry methods = new MethodRegistry();
    ToolRegistry tools = new ToolRegistry();
    ToolSchemaGenerator schemas = new ToolSchemaGenerator(JSON);
    Tools bean = new Tools();
    Arrays.stream(Tools.class.getDeclaredMethods())
        .filter(m -> m.isAnnotationPresent(ClewTool.class))
        .map(m -> registered(m, bean, schemas))
        .forEach(tools::register);
    ExceptionTranslators translators = new ExceptionTranslators(List.of());
    new ToolHandlers(
            tools,
            new ToolResultMapper(JSON),
            translators,
            new HandlerFailures(translators, JSON, JSON),
            JSON,
            REPLAY,
            new ToolHandlers.Options(null, true, AppViews.none()))
        .registerWith(methods);
    methods.register(
        "test/notify",
        (params, ctx, sink) -> {
          sink.notify(
              new JsonRpcNotification(
                  "notifications/progress",
                  JSON.readTree("{\"progress\":1,\"message\":\"half – ½\"}")));
          return JSON.readTree("{\"done\":true}");
        });
    methods.register(
        "test/credential-expiry",
        (params, ctx, sink) ->
            JSON.createObjectNode().put("expiry", String.valueOf(ctx.credentialExpiry())));
    methods.register(
        "test/principal",
        (params, ctx, sink) -> JSON.createObjectNode().put("principal", ctx.principal()));
    methods.register(
        "test/param-headers", (params, ctx, sink) -> JSON.valueToTree(ctx.paramHeaders()));
    methods.register(
        "test/fail",
        (params, ctx, sink) -> {
          throw new JsonRpcException.InvalidParams("nope");
        });
    methods.register(
        "test/error",
        (params, ctx, sink) -> {
          throw new IllegalStateException("a handler that broke");
        });
    methods.register(
        "test/notify-then-error",
        (params, ctx, sink) -> {
          sink.notify(
              new JsonRpcNotification("notifications/progress", JSON.readTree("{\"progress\":1}")));
          throw new IllegalStateException("a handler that broke after the stream switched to SSE");
        });
    extras.accept(methods);
    return new ClewEngine(methods, serverInfo, observations);
  }

  static ClewEngine create() {
    return create(methods -> {});
  }

  private static RegisteredTool registered(Method m, Tools bean, ToolSchemaGenerator schemas) {
    ToolSignature sig = ToolSignature.of(m, Tools.class);
    return new RegisteredTool(
        sig,
        schemas.inputSchema(sig),
        schemas.outputSchema(sig).orElse(null),
        new HandlerInvoker(sig.handler(), bean, JSON),
        null);
  }
}
