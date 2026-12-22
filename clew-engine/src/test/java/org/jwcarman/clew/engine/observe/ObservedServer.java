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
package org.jwcarman.clew.engine.observe;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import io.swagger.v3.oas.annotations.media.Schema;
import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.completion.ClewCompletion;
import org.jwcarman.clew.api.elicit.ElicitResult;
import org.jwcarman.clew.api.error.ClewProtocolException;
import org.jwcarman.clew.api.error.ClewToolException;
import org.jwcarman.clew.api.error.ProtocolError;
import org.jwcarman.clew.api.prompt.ClewPrompt;
import org.jwcarman.clew.api.resource.ClewResourceTemplate;
import org.jwcarman.clew.api.tool.ClewTask;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.ClewToolContext;
import org.jwcarman.clew.api.tool.TakeoverPolicy;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.RecordingSink;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.access.HandlerGate;
import org.jwcarman.clew.engine.apps.AppViews;
import org.jwcarman.clew.engine.completion.CompletionHandlers;
import org.jwcarman.clew.engine.completion.CompletionRegistry;
import org.jwcarman.clew.engine.completion.CompletionResultMapper;
import org.jwcarman.clew.engine.completion.CompletionSignature;
import org.jwcarman.clew.engine.completion.RegisteredCompletion;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.encryption.EncryptionKeys;
import org.jwcarman.clew.engine.handler.DefaultStringConverter;
import org.jwcarman.clew.engine.handler.ExceptionTranslators;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.handler.StringConverter;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcRequest;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResult;
import org.jwcarman.clew.engine.prompt.PromptHandlers;
import org.jwcarman.clew.engine.prompt.PromptRegistry;
import org.jwcarman.clew.engine.prompt.PromptResultMapper;
import org.jwcarman.clew.engine.prompt.PromptSignature;
import org.jwcarman.clew.engine.prompt.RegisteredPrompt;
import org.jwcarman.clew.engine.replay.ElicitationShapes;
import org.jwcarman.clew.engine.replay.Replay;
import org.jwcarman.clew.engine.replay.ReplaySettings;
import org.jwcarman.clew.engine.replay.RequestStateCodec;
import org.jwcarman.clew.engine.replay.Round;
import org.jwcarman.clew.engine.resource.RegisteredResourceTemplate;
import org.jwcarman.clew.engine.resource.ResourceHandlers;
import org.jwcarman.clew.engine.resource.ResourceRegistry;
import org.jwcarman.clew.engine.resource.ResourceResultMapper;
import org.jwcarman.clew.engine.resource.ResourceTemplateSignature;
import org.jwcarman.clew.engine.resource.StaticResource;
import org.jwcarman.clew.engine.task.Heartbeat;
import org.jwcarman.clew.engine.task.InMemoryTaskStore;
import org.jwcarman.clew.engine.task.TaskRunner;
import org.jwcarman.clew.engine.task.TaskSettings;
import org.jwcarman.clew.engine.task.wire.TaskHandlers;
import org.jwcarman.clew.engine.tool.RegisteredTool;
import org.jwcarman.clew.engine.tool.ToolHandlers;
import org.jwcarman.clew.engine.tool.ToolRegistry;
import org.jwcarman.clew.engine.tool.ToolResultMapper;
import org.jwcarman.clew.engine.tool.ToolSchemaGenerator;
import org.jwcarman.clew.engine.tool.ToolSignature;
import org.jwcarman.clew.model.resource.ReadResourceResult;
import org.jwcarman.clew.model.resource.Resource;
import org.jwcarman.clew.model.resource.TextResourceContents;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * A whole engine over real handlers, a real task runner and an in-memory store, observed in the
 * given registry. Every stopped observation's context is recorded, in stop order.
 */
final class ObservedServer {

  static final Instant T0 = Instant.parse("2026-12-19T10:00:00Z");
  static final String TASKS =
      "{\"extensions\":{\"io.modelcontextprotocol/tasks\":{}},\"elicitation\":{\"form\":{}}}";
  static final String PLAIN = "{\"elicitation\":{\"form\":{}}}";
  static final String VIEW = "ui://weather";
  static final String ANSWER = "{\"who\":{\"action\":\"accept\",\"content\":{\"name\":\"Ada\"}}}";

  private static final StringConverter STRINGS = new DefaultStringConverter();

  /** The answer the elicits ask for. */
  record Name(String name) {}

  /** What the tools saw of the MDC, and how often a step's work ran. */
  static final class Seen {
    final List<Map<String, String>> mdc = new CopyOnWriteArrayList<>();
    final AtomicInteger stepRuns = new AtomicInteger();
    final CountDownLatch blocked = new CountDownLatch(1);
    final CountDownLatch release = new CountDownLatch(1);
  }

  /** The tools, each named by its method. */
  public static class Tools {
    private final Seen seen;

    Tools(Seen seen) {
      this.seen = seen;
    }

    @ClewTool(description = "Echo")
    public String echo(@Schema(description = "The text") String text) {
      return text;
    }

    @ClewTool(description = "Failing")
    public String failing() {
      throw new ClewToolException("The order is gone");
    }

    @ClewTool(description = "Refusing")
    public String refusing() {
      throw new ClewProtocolException(ProtocolError.invalidParams("No such city"));
    }

    @ClewTool(description = "Forbidden")
    public String forbidden() {
      throw new ClewProtocolException(
          ProtocolError.of(ErrorCodes.FORBIDDEN, ErrorCodes.FORBIDDEN_MESSAGE));
    }

    @ClewTool(description = "Mdc")
    public String mdc() {
      seen.mdc.add(copyOfMdc());
      return "seen";
    }

    @ClewTool(description = "Ticket")
    public String ticket(ClewToolContext ctx) {
      ctx.step("a", Integer.class, seen.stepRuns::incrementAndGet);
      ElicitResult<Name> answer = ctx.elicit("who", "Who?", Name.class);
      return "ticket " + (answer instanceof ElicitResult.Accepted<Name> a ? a.value().name() : "");
    }

    @ClewTool(description = "Survey")
    @ClewTask
    public String survey(ClewToolContext ctx) {
      ctx.step(
          "a",
          Integer.class,
          () -> {
            seen.mdc.add(copyOfMdc());
            return seen.stepRuns.incrementAndGet();
          });
      ElicitResult<Name> answer = ctx.elicit("who", "Who?", Name.class);
      String name = answer instanceof ElicitResult.Accepted<Name> a ? a.value().name() : "";
      return ctx.step("b", String.class, () -> "survey " + name);
    }

    @ClewTool(description = "Fragile")
    @ClewTask(onTakeover = TakeoverPolicy.FAIL)
    public String fragile(ClewToolContext ctx) {
      return blocking(ctx);
    }

    @ClewTool(description = "Blocking")
    @ClewTask
    public String blocking(ClewToolContext ctx) {
      return ctx.step(
          "wait",
          String.class,
          () -> {
            seen.blocked.countDown();
            try {
              seen.release.await();
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
              throw new IllegalStateException("interrupted", e);
            }
            return "released";
          });
    }
  }

  /** The prompts. */
  public static class Prompts {
    @ClewPrompt(description = "Greeting")
    public String greeting(@Schema(description = "The name") String name) {
      return "Hello, " + name;
    }

    /** An untranslated exception in a prompt is answered -32603; in a tool it is an isError. */
    @ClewPrompt(description = "Crashing")
    public String crashing() {
      throw new IllegalStateException("the cause stays in the log");
    }
  }

  /** The resource templates: every caller may read an item, and none a vault. */
  public static class Templates {
    @ClewResourceTemplate(uriTemplate = "docs://items/{id}", description = "Item")
    public String item(@Schema(description = "The id") String id) {
      return "item " + id;
    }

    @ClewResourceTemplate(uriTemplate = "vault://{id}", description = "Vault")
    public String vault(@Schema(description = "The id") String id) {
      return "vault " + id;
    }
  }

  /** The completers: one for the greeting prompt's name, one for the item template's id. */
  public static class Completers {
    @ClewCompletion(prompt = "greeting", argument = "name")
    public List<String> names(String name) {
      return List.of(name + "a");
    }

    @ClewCompletion(resourceTemplate = "docs://items/{id}", argument = "id")
    public List<String> ids(String id) {
      return List.of(id + "1");
    }
  }

  /** A gate that permits nobody. */
  private static final HandlerGate NOBODY =
      new HandlerGate() {
        @Override
        public boolean permits(ClewIdentity caller) {
          return false;
        }

        @Override
        public Object invoke(ClewIdentity caller, boolean taskRun, Supplier<Object> proceed) {
          return proceed.get();
        }
      };

  /**
   * A gate that permits everyone and counts how often it is asked whether its handler is visible,
   * which is once per match of its handler; its admission check is not counted.
   */
  static final class CountingGate implements HandlerGate {
    final AtomicInteger visibilityChecks = new AtomicInteger();

    @Override
    public boolean permits(ClewIdentity caller) {
      visibilityChecks.incrementAndGet();
      return true;
    }

    @Override
    public boolean admits(ClewIdentity caller) {
      return true;
    }

    @Override
    public Object invoke(ClewIdentity caller, boolean taskRun, Supplier<Object> proceed) {
      return proceed.get();
    }
  }

  /** Records the context of every observation that stops. */
  static final class Recorder implements ObservationHandler<Observation.Context> {
    final List<Observation.Context> stopped = new CopyOnWriteArrayList<>();

    @Override
    public void onStop(Observation.Context context) {
      stopped.add(context);
    }

    @Override
    public boolean supportsContext(Observation.Context context) {
      return true;
    }
  }

  /**
   * Request params that count how often their {@code _meta} is read. The engine reads it only to
   * build a request's observation context, so the count is the number of contexts built.
   */
  static final class MetaCountingParams extends ObjectNode {
    private static final long serialVersionUID = 1L;

    final transient AtomicInteger metaReads = new AtomicInteger();

    MetaCountingParams() {
      super(JsonNodeFactory.instance);
    }

    @Override
    public JsonNode get(String name) {
      if ("_meta".equals(name)) {
        metaReads.incrementAndGet();
      }
      return super.get(name);
    }
  }

  /** A clock tests move forward. */
  static final class MutableClock extends Clock {
    private volatile Instant now = T0;

    void advance(Duration by) {
      now = now.plus(by);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      throw new UnsupportedOperationException("withZone");
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  final JsonMapper json = JsonMapper.builder().build();
  final MutableClock clock = new MutableClock();
  final InMemoryTaskStore store = new InMemoryTaskStore();
  final Seen seen = new Seen();
  final Recorder recorder = new Recorder();
  final TaskSettings settings;
  final MethodRegistry methods = new MethodRegistry();
  final CountingGate itemGate = new CountingGate();
  final ListAppender<ILoggingEvent> logs = new ListAppender<>();
  private final Logger engineLogger = (Logger) LoggerFactory.getLogger("org.jwcarman.clew.engine");
  private final boolean engineAdditive = engineLogger.isAdditive();
  final TaskRunner runner;
  final ClewEngine engine;
  private final List<Thread> taskThreads = new CopyOnWriteArrayList<>();

  /** A heartbeat that never ticks: nothing here runs as long as its ten-second interval. */
  private final Heartbeat heartbeat = (interval, tick) -> () -> {};

  /** A server observed in {@code registry}, which also gets the recorder. */
  ObservedServer(ObservationRegistry registry) {
    this(new ClewObservations(registry));
  }

  /** A server observed as {@code observations} say; a non-noop registry also gets the recorder. */
  ObservedServer(ClewObservations observations) {
    this(observations, TaskSettings.Limits.defaults().maxAttempts());
  }

  /**
   * A server, as {@link #ObservedServer(ClewObservations)}, that starts a task at most so often.
   */
  ObservedServer(ClewObservations observations, int maxAttempts) {
    TaskSettings.Limits limits = TaskSettings.Limits.defaults();
    settings =
        new TaskSettings(
            Duration.ofHours(1),
            Duration.ofSeconds(2),
            Duration.ofSeconds(30),
            Duration.ofSeconds(10),
            1_048_576,
            "node-a",
            new TaskSettings.Limits(
                limits.maxRunning(),
                limits.statusInterval(),
                maxAttempts,
                limits.maxActive(),
                limits.maxActivePerOwner()));
    // The engine's expected WARNs (a handler's failure, a task lost by policy) are kept off the
    // console and recorded here.
    logs.start();
    engineLogger.addAppender(logs);
    engineLogger.setAdditive(false);
    if (observations.registry() != ObservationRegistry.NOOP) {
      observations.registry().observationConfig().observationHandler(recorder);
    }
    Round.Services services =
        new Round.Services(
            new ElicitationShapes(json), json, json, ReplaySettings.DEFAULTS, observations);
    runner =
        new TaskRunner(
            store,
            settings,
            services,
            clock,
            task -> {
              Thread thread = Thread.ofVirtual().unstarted(task);
              taskThreads.add(thread);
              return thread;
            },
            heartbeat);
    Replay replay =
        new Replay(new RequestStateCodec(EncryptionKeys.ephemeral(), json), services, clock);
    ExceptionTranslators none = new ExceptionTranslators(List.of());
    HandlerFailures failures = new HandlerFailures(none, json, json);
    ToolHandlers tools =
        new ToolHandlers(
            tools(),
            new ToolResultMapper(json),
            none,
            failures,
            json,
            replay,
            new ToolHandlers.Options(
                new ToolHandlers.Tasks(store, runner, settings, clock), true, AppViews.none()));
    tools.registerWith(methods);
    PromptRegistry prompts = new PromptRegistry();
    Prompts promptBean = new Prompts();
    for (Method m : annotated(Prompts.class, ClewPrompt.class)) {
      prompts.register(
          RegisteredPrompt.of(PromptSignature.of(m, Prompts.class, STRINGS), promptBean, STRINGS));
    }
    new PromptHandlers(prompts, new PromptResultMapper(json), failures, json, replay)
        .registerWith(methods);
    ResourceRegistry resources = new ResourceRegistry();
    Templates templates = new Templates();
    for (Method m : annotated(Templates.class, ClewResourceTemplate.class)) {
      resources.register(
          RegisteredResourceTemplate.of(
                  ResourceTemplateSignature.of(m, Templates.class, STRINGS), templates, STRINGS)
              .withGate(m.getName().equals("vault") ? NOBODY : itemGate));
    }
    // A file view: a static resource, open to every caller.
    resources.register(
        new StaticResource(
            new Resource(VIEW, "weather", null, null, null, null, null, null, null),
            () -> ReadResourceResult.of(TextResourceContents.of(VIEW, "<p>weather</p>")),
            false));
    new ResourceHandlers(
            resources, new ResourceResultMapper(json), failures, json, replay, AppViews.none())
        .registerWith(methods);
    CompletionRegistry completions = new CompletionRegistry(prompts, resources);
    Completers completerBean = new Completers();
    for (Method m : annotated(Completers.class, ClewCompletion.class)) {
      completions.register(
          RegisteredCompletion.of(
              CompletionSignature.of(m, Completers.class, STRINGS), completerBean, STRINGS));
    }
    new CompletionHandlers(completions, new CompletionResultMapper(json), failures, json, replay)
        .registerWith(methods);
    new TaskHandlers(store, runner, settings, tools::workFor, json, clock).registerWith(methods);
    // Answers at once; MetaCountingParams counts the request contexts built for it.
    methods.register("test/counted", (params, ctx, sink) -> json.createObjectNode());
    methods.register(
        "test/boom",
        (params, ctx, sink) -> {
          throw new IllegalStateException("the vault is on fire");
        });
    engine = new ClewEngine(methods, null, observations);
  }

  private ToolRegistry tools() {
    ToolSchemaGenerator schemas = new ToolSchemaGenerator(json);
    ToolRegistry registry = new ToolRegistry();
    Tools bean = new Tools(seen);
    Arrays.stream(Tools.class.getDeclaredMethods())
        .filter(m -> m.isAnnotationPresent(ClewTool.class))
        .map(m -> {
          RegisteredTool tool =
              RegisteredTool.of(ToolSignature.of(m, Tools.class), schemas, bean, json, false);
          ClewTask task = m.getAnnotation(ClewTask.class);
          return task == null ? tool : tool.withTask(task);
        })
        .forEach(registry::register);
    return registry;
  }

  /** The methods of {@code type} that carry {@code annotation}, not a coverage agent's own. */
  private static List<Method> annotated(Class<?> type, Class<? extends Annotation> annotation) {
    return Arrays.stream(type.getDeclaredMethods())
        .filter(m -> m.isAnnotationPresent(annotation))
        .toList();
  }

  static Map<String, String> copyOfMdc() {
    Map<String, String> copy = MDC.getCopyOfContextMap();
    return copy == null ? Map.of() : Map.copyOf(copy);
  }

  /** A client context with these capabilities, as anonymous. */
  RequestContext client(String capabilities) {
    return RequestContext.of(
        new RequestMeta(ProtocolVersion.CURRENT, (ObjectNode) json.readTree(capabilities), null));
  }

  /** Sends one request with id 7 and returns its one response. */
  JsonRpcResponse send(String method, String params, RequestContext ctx) {
    return send(json.getNodeFactory().numberNode(7), method, params, ctx);
  }

  /** Sends one request and returns its one response. */
  JsonRpcResponse send(JsonNode id, String method, String params, RequestContext ctx) {
    RecordingSink sink = new RecordingSink();
    engine.handle(new JsonRpcRequest(id, method, json.readTree(params)), ctx, sink);
    assertThat(sink.responses()).hasSize(1);
    return sink.responses().get(0);
  }

  /**
   * Sends {@code test/counted} with params that count their {@code _meta} reads, and returns how
   * many request contexts the engine built for it.
   */
  int contextsBuiltForCounted() {
    MetaCountingParams params = new MetaCountingParams();
    RecordingSink sink = new RecordingSink();
    engine.handle(
        new JsonRpcRequest(json.getNodeFactory().numberNode(7), "test/counted", params),
        client(PLAIN),
        sink);
    assertThat(sink.responses()).singleElement().isInstanceOf(JsonRpcResult.class);
    return params.metaReads.get();
  }

  /** Sends one request and returns its result. */
  JsonNode result(String method, String params, RequestContext ctx) {
    JsonRpcResponse response = send(method, params, ctx);
    assertThat(response).isInstanceOf(JsonRpcResult.class);
    return ((JsonRpcResult) response).result();
  }

  /** Waits for every task thread started so far to end. */
  void awaitTasks() throws InterruptedException {
    for (Thread thread : new ArrayList<>(taskThreads)) {
      assertThat(thread.join(Duration.ofSeconds(10))).isTrue();
    }
  }

  /** The stopped contexts of the given type, in stop order. */
  <T extends Observation.Context> List<T> stopped(Class<T> type) {
    return recorder.stopped.stream().filter(type::isInstance).map(type::cast).toList();
  }

  /** Releases blocked work, closes the runner and waits for every task thread. */
  void close() throws InterruptedException {
    seen.release.countDown();
    runner.close();
    awaitTasks();
    engineLogger.detachAppender(logs);
    engineLogger.setAdditive(engineAdditive);
    logs.stop();
  }
}
