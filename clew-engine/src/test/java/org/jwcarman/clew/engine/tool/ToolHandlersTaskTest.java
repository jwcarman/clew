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

package org.jwcarman.clew.engine.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.lang.reflect.Method;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewContext;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.ClewProtocolException;
import org.jwcarman.clew.api.ClewTask;
import org.jwcarman.clew.api.ClewTool;
import org.jwcarman.clew.api.ClewToolException;
import org.jwcarman.clew.api.ElicitResult;
import org.jwcarman.clew.api.ElicitResult.Accepted;
import org.jwcarman.clew.api.ProtocolError;
import org.jwcarman.clew.api.StepKey;
import org.jwcarman.clew.api.TakeoverPolicy;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.RecordingSink;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.access.HandlerGate;
import org.jwcarman.clew.engine.access.RecordingGate;
import org.jwcarman.clew.engine.access.SubjectGate;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.handler.ExceptionTranslators;
import org.jwcarman.clew.engine.handler.HandlerFailures;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcError;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcRequest;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResult;
import org.jwcarman.clew.engine.replay.ElicitationShapes;
import org.jwcarman.clew.engine.replay.Replay;
import org.jwcarman.clew.engine.replay.ReplayKeys;
import org.jwcarman.clew.engine.replay.ReplaySettings;
import org.jwcarman.clew.engine.replay.RequestStateCodec;
import org.jwcarman.clew.engine.replay.Round;
import org.jwcarman.clew.engine.task.ActiveCounts;
import org.jwcarman.clew.engine.task.InMemoryTaskStore;
import org.jwcarman.clew.engine.task.Lease;
import org.jwcarman.clew.engine.task.TaskRecord;
import org.jwcarman.clew.engine.task.TaskRequest;
import org.jwcarman.clew.engine.task.TaskRunner;
import org.jwcarman.clew.engine.task.TaskSettings;
import org.jwcarman.clew.engine.task.TaskState;
import org.jwcarman.clew.engine.task.TaskStore;
import org.jwcarman.clew.engine.task.wire.TaskHandlers;
import org.jwcarman.clew.model.ProtocolVersion;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ToolHandlersTaskTest {

  private static final Instant T0 = Instant.parse("2026-12-18T10:00:00Z");
  private static final String TASKS = "\"extensions\":{\"io.modelcontextprotocol/tasks\":{}}";
  private static final String DECLARING = "{" + TASKS + ",\"elicitation\":{\"form\":{}}}";
  private static final String NOT_DECLARING = "{\"elicitation\":{\"form\":{}}}";
  private static final ClewIdentity ALICE_ID = new ClewIdentity(null, "alice", Map.of());
  private static final ClewIdentity BOB_ID = new ClewIdentity(null, "bob", Map.of());
  private static final String ALICE = ALICE_ID.key();
  private static final String BOB = BOB_ID.key();
  private static final String SLOW = "{\"name\":\"slow\"}";
  private static final String ADA =
      "{\"user_name\":{\"action\":\"accept\",\"content\":{\"name\":\"Ada\"}}}";

  record Name(String name) {}

  /** Task tools and one plain tool, each counting what it ran. */
  public static class TaskTools {
    final AtomicInteger work = new AtomicInteger();
    final AtomicInteger mandatoryRuns = new AtomicInteger();
    final List<Thread> bareThreads = new CopyOnWriteArrayList<>();
    final List<StepKey> stepKeys = new CopyOnWriteArrayList<>();

    @ClewTool
    @ClewTask
    public String slow(ClewContext ctx) {
      int run = ctx.step("work", Integer.class, work::incrementAndGet);
      return "done " + run;
    }

    @ClewTool
    @ClewTask
    public String askThenWork(ClewContext ctx) {
      ElicitResult<Name> answer = ctx.elicit("user_name", "What is your name?", Name.class);
      String name = answer instanceof Accepted<Name> accepted ? accepted.value().name() : "nobody";
      return ctx.step("work", String.class, () -> "Hello " + name + " " + work.incrementAndGet());
    }

    @ClewTool
    @ClewTask
    public String whoAmI(ClewContext ctx) {
      String before = ctx.identity() + " " + ctx.identity().claims();
      ctx.step("work", Integer.class, work::incrementAndGet);
      return before + " then " + ctx.identity() + " " + ctx.identity().claims();
    }

    @ClewTool
    @ClewTask
    public String quick(ClewContext ctx) {
      return "quick " + ctx.isCancelled();
    }

    @ClewTool
    @ClewTask
    public String bare() {
      bareThreads.add(Thread.currentThread());
      return "bare";
    }

    @ClewTool
    @ClewTask(required = true)
    public String mandatory(ClewContext ctx) {
      mandatoryRuns.incrementAndGet();
      return ctx.step("work", String.class, () -> "mandatory");
    }

    @ClewTool
    @ClewTask
    public String workThenAsk(ClewContext ctx) {
      String id = ctx.step("work", String.class, () -> "id-" + work.incrementAndGet());
      ElicitResult<Name> answer = ctx.elicit("user_name", "What is your name?", Name.class);
      return id + " " + (answer instanceof Accepted<Name> accepted ? accepted.value().name() : "");
    }

    @ClewTool
    @ClewTask
    public String failing(ClewContext ctx) {
      ctx.step("work", Integer.class, work::incrementAndGet);
      throw new ClewToolException("The order is gone");
    }

    @ClewTool
    @ClewTask
    public String refusing(ClewContext ctx) {
      ctx.step("work", Integer.class, work::incrementAndGet);
      throw new ClewProtocolException(ProtocolError.invalidParams("No such city"));
    }

    @ClewTool
    @ClewTask
    public String exploding(ClewContext ctx) {
      ctx.step("work", Integer.class, work::incrementAndGet);
      throw new IllegalStateException("the vault is on fire");
    }

    @ClewTool
    @ClewTask
    public String askThenKeyed(ClewContext ctx) {
      ctx.elicit("user_name", "What is your name?", Name.class);
      return ctx.step(
          "keyed",
          String.class,
          key -> {
            stepKeys.add(key);
            return key.value();
          });
    }

    @ClewTool
    public String plain(ClewContext ctx) {
      return ctx.step("work", String.class, () -> "plain " + work.incrementAndGet());
    }

    @ClewTool
    @ClewTask
    public String swallowing(ClewContext ctx) {
      try {
        return ctx.step("work", String.class, () -> "worked " + work.incrementAndGet());
      } catch (Exception _) {
        return "swallowed";
      }
    }
  }

  /** A store that counts creates and remembers the created IDs. */
  private static final class CountingStore implements TaskStore {
    private final TaskStore delegate;
    private final List<String> created = new CopyOnWriteArrayList<>();
    private volatile CountDownLatch countGate;
    private volatile String stalledOwner;
    private final CountDownLatch stalled = new CountDownLatch(1);
    private final CountDownLatch unstall = new CountDownLatch(1);

    CountingStore(TaskStore delegate) {
      this.delegate = delegate;
    }

    @Override
    public TaskRecord create(TaskRecord initial) {
      TaskRecord stored = delegate.create(initial);
      created.add(stored.taskId());
      return stored;
    }

    @Override
    public Optional<TaskRecord> get(String taskId) {
      return delegate.get(taskId);
    }

    @Override
    public Optional<TaskRecord> claim(String taskId, Lease lease, Instant now) {
      return delegate.claim(taskId, lease, now);
    }

    @Override
    public Optional<TaskRecord> failAbandoned(String taskId, JsonNode error, Instant now) {
      return delegate.failAbandoned(taskId, error, now);
    }

    @Override
    public boolean renewLease(String taskId, Lease held, Lease next) {
      return delegate.renewLease(taskId, held, next);
    }

    @Override
    public boolean releaseLease(String taskId, Lease held, Instant now) {
      return delegate.releaseLease(taskId, held, now);
    }

    @Override
    public boolean recordJournal(String taskId, Lease held, ArrayNode journal) {
      return delegate.recordJournal(taskId, held, journal);
    }

    @Override
    public boolean reportStatus(String taskId, Lease held, String message, Instant now) {
      return delegate.reportStatus(taskId, held, message, now);
    }

    @Override
    public boolean settle(
        String taskId, Lease held, TaskState state, JsonNode outcome, Instant now) {
      return delegate.settle(taskId, held, state, outcome, now);
    }

    @Override
    public boolean awaitInput(
        String taskId,
        Lease held,
        String key,
        JsonNode pendingRequest,
        ArrayNode journal,
        Instant now) {
      return delegate.awaitInput(taskId, held, key, pendingRequest, journal, now);
    }

    @Override
    public Optional<TaskRecord> resume(
        String taskId, String owner, JsonNode inputResponses, Lease lease, Instant now) {
      return delegate.resume(taskId, owner, inputResponses, lease, now);
    }

    @Override
    public boolean cancel(String taskId, String owner, Instant now) {
      return delegate.cancel(taskId, owner, now);
    }

    @Override
    public ActiveCounts countActive(String owner, Instant now) {
      CountDownLatch gate = countGate;
      if (gate != null) {
        holdAt(gate);
      }
      if (owner != null && owner.equals(stalledOwner)) {
        stalled.countDown();
        awaitQuietly(unstall);
      }
      return delegate.countActive(owner, now);
    }

    /**
     * Holds a counting caller until every caller of the gate has counted, so they all count before
     * any of them creates.
     */
    private static void holdAt(CountDownLatch gate) {
      gate.countDown();
      awaitQuietly(gate);
    }

    private static void awaitQuietly(CountDownLatch latch) {
      try {
        latch.await();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("Interrupted at the count gate", e);
      }
    }
  }

  private final JsonMapper json = JsonMapper.builder().build();
  private final Clock clock = Clock.fixed(T0, ZoneOffset.UTC);
  private final InMemoryTaskStore memory = new InMemoryTaskStore(clock);
  private final CountingStore store = new CountingStore(memory);
  private final TaskSettings settings =
      new TaskSettings(
          Duration.ofHours(1),
          Duration.ofSeconds(2),
          Duration.ofSeconds(30),
          Duration.ofSeconds(10),
          1_048_576,
          "node-a",
          TaskSettings.Limits.defaults());
  private final List<Thread> taskThreads = new CopyOnWriteArrayList<>();
  private final ThreadFactory virtual = Thread.ofVirtual().name("task-", 0).factory();
  private final ScheduledExecutorService heartbeat = Executors.newSingleThreadScheduledExecutor();
  private final Round.Services services =
      new Round.Services(new ElicitationShapes(json), json, json, ReplaySettings.DEFAULTS);
  private final TaskRunner runner =
      new TaskRunner(
          store,
          settings,
          services,
          clock,
          task -> {
            Thread thread = virtual.newThread(task);
            taskThreads.add(thread);
            return thread;
          },
          heartbeat);
  private final TaskTools bean = new TaskTools();
  private final MethodRegistry methods = new MethodRegistry();
  private final ClewEngine engine = new ClewEngine(methods);
  private RecordingSink sink = new RecordingSink();
  private ToolHandlers handlers;

  private final Logger handlerLogger = (Logger) LoggerFactory.getLogger(ToolHandlers.class);
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
  private Level originalLevel;
  private boolean originalAdditive;

  @BeforeEach
  void capture_handler_logs_and_register_tools() {
    originalLevel = handlerLogger.getLevel();
    originalAdditive = handlerLogger.isAdditive();
    handlerLogger.setLevel(Level.DEBUG);
    handlerLogger.setAdditive(false);
    logs.start();
    handlerLogger.addAppender(logs);
    registerTools();
  }

  private void registerTools() {
    ToolSchemaGenerator schemas = new ToolSchemaGenerator(json);
    ToolRegistry registry = new ToolRegistry();
    Arrays.stream(TaskTools.class.getDeclaredMethods())
        .filter(m -> m.isAnnotationPresent(ClewTool.class))
        .map(m -> registered(m, schemas))
        .forEach(registry::register);
    ExceptionTranslators none = new ExceptionTranslators(List.of());
    Replay replay =
        new Replay(new RequestStateCodec(ReplayKeys.ephemeral(), json), services, clock);
    handlers =
        new ToolHandlers(
            registry,
            new ToolResultMapper(json),
            none,
            new HandlerFailures(none, json, json),
            json,
            replay,
            new ToolHandlers.Tasks(store, runner, settings, clock));
    handlers.registerWith(methods);
  }

  @AfterEach
  void stop_tasks() throws InterruptedException {
    awaitTasks();
    runner.close();
    heartbeat.shutdownNow();
    handlerLogger.detachAppender(logs);
    handlerLogger.setLevel(originalLevel);
    handlerLogger.setAdditive(originalAdditive);
    logs.stop();
  }

  private RegisteredTool registered(Method m, ToolSchemaGenerator schemas) {
    RegisteredTool tool =
        RegisteredTool.of(ToolSignature.of(m, TaskTools.class), schemas, bean, json);
    ClewTask task = m.getAnnotation(ClewTask.class);
    return task == null ? tool : tool.withTask(task);
  }

  private void awaitTasks() throws InterruptedException {
    for (Thread thread : new ArrayList<>(taskThreads)) {
      thread.join();
    }
  }

  private RequestContext client(String capabilities) {
    return client(capabilities, ALICE_ID);
  }

  private RequestContext client(String capabilities, ClewIdentity identity) {
    return RequestContext.of(
            new RequestMeta(
                ProtocolVersion.CURRENT, (ObjectNode) json.readTree(capabilities), null))
        .withIdentity(identity);
  }

  private JsonNode call(String capabilities, String params) {
    return call(client(capabilities), params);
  }

  private JsonNode call(RequestContext context, String params) {
    sink = new RecordingSink();
    engine.handle(
        new JsonRpcRequest(
            json.getNodeFactory().numberNode(7), "tools/call", json.readTree(params)),
        context,
        sink);
    assertThat(sink.responses()).hasSize(1);
    assertThat(sink.responses().get(0)).isInstanceOf(JsonRpcResult.class);
    return ((JsonRpcResult) sink.responses().get(0)).result();
  }

  private JsonRpcError callForError(String capabilities, String params) {
    return callForError(client(capabilities), params);
  }

  private JsonRpcError callForError(RequestContext context, String params) {
    sink = new RecordingSink();
    engine.handle(
        new JsonRpcRequest(
            json.getNodeFactory().numberNode(7), "tools/call", json.readTree(params)),
        context,
        sink);
    assertThat(sink.responses()).hasSize(1);
    assertThat(sink.responses().get(0)).isInstanceOf(JsonRpcError.class);
    return (JsonRpcError) sink.responses().get(0);
  }

  private TaskRecord settled(String taskId) throws InterruptedException {
    awaitTasks();
    return store.get(taskId).orElseThrow();
  }

  private static String text(JsonNode callToolResult) {
    return callToolResult.get("content").get(0).get("text").asString();
  }

  @Nested
  class Identity {

    @Test
    void the_task_handler_sees_the_callers_identity_before_and_after_the_hand_off()
        throws Exception {
      JsonNode result = call(DECLARING, "{\"name\":\"who-am-i\"}");

      TaskRecord done = settled(result.get("taskId").asString());
      assertThat(done.phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(text(done.phase().outcome())).isEqualTo(ALICE_ID + " {} then " + ALICE_ID + " {}");
      assertThat(done.request().owner()).isEqualTo(ALICE);
    }

    @Test
    void a_task_sees_the_callers_issuer_and_claims() throws Exception {
      ClewIdentity caller =
          new ClewIdentity("https://kc/realms/a", "alice", Map.of("email", "alice@example.com"));

      JsonNode result = call(client(DECLARING, caller), "{\"name\":\"who-am-i\"}");

      TaskRecord done = settled(result.get("taskId").asString());
      String seen = caller + " " + caller.claims();
      assertThat(text(done.phase().outcome())).isEqualTo(seen + " then " + seen);
      assertThat(done.request().owner()).isEqualTo(caller.key());
      assertThat(done.request().attributes())
          .isEqualTo(
              json.readTree(
                  "{\"identity\":{\"issuer\":\"https://kc/realms/a\",\"subject\":\"alice\","
                      + "\"claims\":{\"email\":\"alice@example.com\"}}}"));
    }

    @Test
    void an_anonymous_task_has_no_owner_and_no_identity() throws Exception {
      JsonNode result = call(client(DECLARING, ClewIdentity.ANONYMOUS), "{\"name\":\"who-am-i\"}");

      TaskRecord done = settled(result.get("taskId").asString());
      assertThat(done.phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(text(done.phase().outcome()))
          .isEqualTo(ClewIdentity.ANONYMOUS + " {} then " + ClewIdentity.ANONYMOUS + " {}");
      assertThat(done.request().owner()).isNull();
      assertThat(done.request().attributes()).isEmpty();
    }
  }

  @Nested
  class Declaring_client {

    @Test
    void a_declaring_client_gets_create_task_result_at_the_first_step() throws Exception {
      JsonNode result = call(DECLARING, "{\"name\":\"slow\"}");

      assertThat(result.get("resultType").asString()).isEqualTo("task");
      assertThat(result.get("status").asString()).isEqualTo("working");
      assertThat(result.get("taskId").asString()).hasSize(22);
      assertThat(result.get("createdAt").asString()).isEqualTo("2026-12-18T10:00:00Z");
      assertThat(result.get("lastUpdatedAt").asString()).isEqualTo("2026-12-18T10:00:00Z");
      assertThat(result.get("ttlMs").asLong()).isEqualTo(3_600_000L);
      assertThat(result.get("pollIntervalMs").asLong()).isEqualTo(2_000L);
      TaskRecord done = settled(result.get("taskId").asString());
      assertThat(done.phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(text(done.phase().outcome())).isEqualTo("done 1");
      assertThat(bean.work).hasValue(1);
      assertThat(done.request().owner()).isEqualTo("[null,\"alice\"]");
      assertThat(done.request().attributes())
          .isEqualTo(
              json.readTree(
                  "{\"identity\":{\"issuer\":null,\"subject\":\"alice\",\"claims\":{}}}"));
      assertThat(done.request().toolName()).isEqualTo("slow");
      assertThat(done.request().clientCapabilities()).isEqualTo(json.readTree(DECLARING));
    }

    @Test
    void elicits_before_the_first_step_are_input_required_without_task_id() {
      JsonNode result = call(DECLARING, "{\"name\":\"ask-then-work\"}");

      assertThat(result.get("resultType").asString()).isEqualTo("input_required");
      assertThat(result.has("taskId")).isFalse();
      assertThat(result.get("requestState").isString()).isTrue();
      assertThat(result.get("inputRequests").has("user_name")).isTrue();
      assertThat(store.created).isEmpty();
      assertThat(bean.work).hasValue(0);
    }

    @Test
    void the_task_result_reflects_answers_gathered_before_the_handoff() throws Exception {
      String state = call(DECLARING, "{\"name\":\"ask-then-work\"}").get("requestState").asString();

      JsonNode result =
          call(
              DECLARING,
              "{\"name\":\"ask-then-work\",\"requestState\":\""
                  + state
                  + "\",\"inputResponses\":"
                  + ADA
                  + "}");

      assertThat(result.get("resultType").asString()).isEqualTo("task");
      TaskRecord done = settled(result.get("taskId").asString());
      assertThat(done.phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(text(done.phase().outcome())).isEqualTo("Hello Ada 1");
      assertThat(done.journal()).hasSize(2);
    }

    @Test
    void create_task_result_has_no_request_state() {
      JsonNode result = call(DECLARING, "{\"name\":\"slow\"}");

      assertThat(result.has("requestState")).isFalse();
      assertThat(result.has("inputRequests")).isFalse();
      assertThat(result.has("task")).isFalse();
      assertThat(result.propertyNames())
          .containsExactlyInAnyOrder(
              "resultType",
              "taskId",
              "status",
              "createdAt",
              "lastUpdatedAt",
              "ttlMs",
              "pollIntervalMs");
    }

    @Test
    void tasks_get_resolves_right_after_create() {
      JsonNode result = call(DECLARING, "{\"name\":\"slow\"}");

      String taskId = result.get("taskId").asString();
      assertThat(store.created).containsExactly(taskId);
      assertThat(store.get(taskId)).isPresent();
    }

    @Test
    void a_tool_that_returns_before_any_step_gives_an_immediate_result() {
      JsonNode result = call(DECLARING, "{\"name\":\"quick\"}");

      assertThat(result.get("resultType").asString()).isEqualTo("complete");
      assertThat(text(result)).isEqualTo("quick false");
      assertThat(store.created).isEmpty();
    }

    @Test
    void a_task_tool_without_clew_context_hands_off_before_running() throws Exception {
      JsonNode result = call(DECLARING, "{\"name\":\"bare\"}");

      assertThat(result.get("resultType").asString()).isEqualTo("task");
      TaskRecord done = settled(result.get("taskId").asString());
      assertThat(done.phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(text(done.phase().outcome())).isEqualTo("bare");
      assertThat(bean.bareThreads).hasSize(1).doesNotContain(Thread.currentThread());
      assertThat(taskThreads).contains(bean.bareThreads.get(0));
    }

    @Test
    void a_swallowed_handoff_still_creates_the_task() throws Exception {
      JsonNode result = call(DECLARING, "{\"name\":\"swallowing\"}");

      assertThat(result.get("resultType").asString()).isEqualTo("task");
      TaskRecord done = settled(result.get("taskId").asString());
      assertThat(done.phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(text(done.phase().outcome())).isEqualTo("worked 1");
      assertThat(bean.work).hasValue(1);
    }

    @Test
    void an_elicit_inside_the_task_waits_for_input_and_warns_nothing() throws Exception {
      JsonNode result = call(DECLARING, "{\"name\":\"work-then-ask\"}");

      TaskRecord waiting = settled(result.get("taskId").asString());
      assertThat(waiting.phase().state()).isEqualTo(TaskState.INPUT_REQUIRED);
      assertThat(waiting.input().pendingKey()).isEqualTo("user_name");
      assertThat(bean.work).hasValue(1);
      assertThat(logs.list).noneMatch(e -> e.getLevel().isGreaterOrEqual(Level.WARN));
    }

    @Test
    void a_tool_error_inside_the_task_completes_it_with_an_error_result() throws Exception {
      JsonNode result = call(DECLARING, "{\"name\":\"failing\"}");

      TaskRecord done = settled(result.get("taskId").asString());
      assertThat(done.phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(done.phase().outcome().get("isError").asBoolean()).isTrue();
      assertThat(text(done.phase().outcome())).isEqualTo("The order is gone");
    }

    @Test
    void an_unexpected_exception_inside_the_task_completes_it_with_a_generic_error_result()
        throws Exception {
      JsonNode result = call(DECLARING, "{\"name\":\"exploding\"}");

      TaskRecord done = settled(result.get("taskId").asString());
      assertThat(done.phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(done.phase().outcome().get("isError").asBoolean()).isTrue();
      assertThat(text(done.phase().outcome())).isEqualTo("Tool execution failed");
      assertThat(logs.list).filteredOn(e -> e.getLevel() == Level.WARN).hasSize(1);
      assertThat(logs.list).noneMatch(e -> e.getLevel().isGreaterOrEqual(Level.ERROR));
    }

    @Test
    void the_execution_id_is_the_same_before_and_after_the_handoff() throws Exception {
      // The input round's token carries the execution ID, so every task handed off from it keeps
      // that ID; one minted at the handoff would differ between two tasks from the same token.
      String state =
          call(DECLARING, "{\"name\":\"ask-then-keyed\"}").get("requestState").asString();
      String answered =
          "{\"name\":\"ask-then-keyed\",\"requestState\":\""
              + state
              + "\",\"inputResponses\":"
              + ADA
              + "}";

      TaskRecord first = settled(call(DECLARING, answered).get("taskId").asString());
      TaskRecord second = settled(call(DECLARING, answered).get("taskId").asString());

      assertThat(first.taskId()).isNotEqualTo(second.taskId());
      assertThat(first.executionId()).isEqualTo(second.executionId());
      assertThat(bean.stepKeys).hasSize(2);
      assertThat(bean.stepKeys)
          .allSatisfy(key -> assertThat(key.executionId()).isEqualTo(first.executionId()));
      assertThat(text(first.phase().outcome())).isEqualTo(bean.stepKeys.get(0).value());
    }

    @Test
    void a_protocol_error_inside_the_task_fails_it() throws Exception {
      JsonNode result = call(DECLARING, "{\"name\":\"refusing\"}");

      TaskRecord done = settled(result.get("taskId").asString());
      assertThat(done.phase().state()).isEqualTo(TaskState.FAILED);
      assertThat(done.phase().outcome().get("code").asInt()).isEqualTo(-32602);
      assertThat(done.phase().outcome().get("message").asString()).isEqualTo("No such city");
    }

    @Test
    void a_sync_only_tool_never_becomes_a_task() {
      JsonNode result = call(DECLARING, "{\"name\":\"plain\"}");

      assertThat(result.get("resultType").asString()).isEqualTo("complete");
      assertThat(text(result)).isEqualTo("plain 1");
      assertThat(store.created).isEmpty();
    }
  }

  /** A working task of {@code owner}, created {@code age} before now and kept for an hour. */
  private TaskRecord active(String taskId, String owner, Duration age) {
    TaskRequest request =
        new TaskRequest(
            "slow",
            json.createObjectNode(),
            json.createObjectNode(),
            owner,
            json.createObjectNode(),
            TakeoverPolicy.RESUME,
            T0.minus(age),
            Duration.ofHours(1));
    return TaskRecord.of(taskId, "exec-" + taskId, request, json.createArrayNode());
  }

  /** Stores {@code count} working tasks of {@code owner}, straight into the store. */
  private void storeActive(String owner, int count) {
    for (int i = 0; i < count; i++) {
      memory.create(active(owner + "-" + i, owner, Duration.ZERO));
    }
  }

  @Nested
  class Active_caps {

    private void assertRefused(ClewIdentity caller) {
      String principal = caller.key();
      ActiveCounts before = memory.countActive(principal, T0);

      JsonRpcError error = callForError(client(DECLARING, caller), SLOW);

      assertThat(error.code()).isEqualTo(-32000);
      assertThat(error.message()).isEqualTo("Too many active tasks");
      assertThat(store.created).isEmpty();
      assertThat(memory.countActive(principal, T0)).isEqualTo(before);
      assertThat(bean.work).hasValue(0);
    }

    @Test
    void the_per_owner_cap_refuses_the_next_task() throws Exception {
      storeActive(ALICE, 100);

      assertRefused(ALICE_ID);

      JsonNode created = call(client(DECLARING, BOB_ID), SLOW);
      assertThat(created.get("resultType").asString()).isEqualTo("task");
      assertThat(store.created).hasSize(1);
      assertThat(settled(store.created.getFirst()).request().owner()).isEqualTo(BOB);
    }

    @Test
    void the_global_cap_refuses_the_next_task() {
      for (int owner = 0; owner < 100; owner++) {
        storeActive("owner-" + owner, 100);
      }

      assertRefused(BOB_ID);
    }

    @Test
    void anonymous_callers_share_one_owner_cap() {
      storeActive(null, 100);

      assertRefused(ClewIdentity.ANONYMOUS);
    }

    @Test
    void a_task_handed_off_after_an_elicitation_round_is_refused_over_the_cap() {
      String state = call(DECLARING, "{\"name\":\"ask-then-work\"}").get("requestState").asString();
      storeActive(ALICE, 100);

      JsonRpcError error =
          callForError(
              client(DECLARING, ALICE_ID),
              "{\"name\":\"ask-then-work\",\"requestState\":\""
                  + state
                  + "\",\"inputResponses\":"
                  + ADA
                  + "}");

      assertThat(error.code()).isEqualTo(-32000);
      assertThat(error.message()).isEqualTo("Too many active tasks");
      assertThat(store.created).isEmpty();
      assertThat(bean.work).hasValue(0);
    }

    @Test
    void a_task_tool_without_a_context_is_refused_over_the_cap() {
      storeActive(ALICE, 100);

      JsonRpcError error = callForError(client(DECLARING, ALICE_ID), "{\"name\":\"bare\"}");

      assertThat(error.code()).isEqualTo(-32000);
      assertThat(error.message()).isEqualTo("Too many active tasks");
      assertThat(store.created).isEmpty();
      assertThat(bean.bareThreads).isEmpty();
    }

    @Test
    void a_burst_on_one_node_never_exceeds_the_cap() throws Exception {
      storeActive(ALICE, 99);
      int burst = 4;
      store.countGate = new CountDownLatch(burst);
      CountDownLatch start = new CountDownLatch(1);
      List<JsonRpcResponse> responses = new CopyOnWriteArrayList<>();
      List<Thread> callers = new ArrayList<>();
      for (int i = 0; i < burst; i++) {
        callers.add(Thread.ofVirtual().start(() -> responses.addAll(callAfter(start))));
      }

      start.countDown();
      for (Thread caller : callers) {
        caller.join();
      }

      assertThat(store.created).hasSize(1);
      assertThat(responses).hasSize(burst);
      assertThat(responses).filteredOn(JsonRpcResult.class::isInstance).hasSize(1);
      assertThat(responses)
          .filteredOn(JsonRpcError.class::isInstance)
          .extracting(response -> ((JsonRpcError) response).code())
          .containsOnly(-32000)
          .hasSize(burst - 1);
    }

    @Test
    void a_start_stalled_on_the_store_holds_up_no_other_start() throws Exception {
      store.stalledOwner = ALICE;
      List<JsonRpcResponse> stalledResponses = new CopyOnWriteArrayList<>();
      CountDownLatch open = new CountDownLatch(1);
      open.countDown();
      Thread stalledCaller =
          Thread.ofVirtual().start(() -> stalledResponses.addAll(callAfter(open)));
      store.stalled.await();

      JsonNode created = call(client(DECLARING, BOB_ID), SLOW);

      assertThat(created.get("resultType").asString()).isEqualTo("task");
      assertThat(store.created).hasSize(1);
      store.unstall.countDown();
      stalledCaller.join();
      assertThat(stalledResponses).singleElement().isInstanceOf(JsonRpcResult.class);
      assertThat(store.created).hasSize(2);
    }

    /**
     * Calls work-then-ask as Alice once {@code start} opens, with a sink of its own. Its task waits
     * for input, so it stays active.
     */
    private List<JsonRpcResponse> callAfter(CountDownLatch start) {
      try {
        start.await();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("Interrupted before the burst", e);
      }
      RecordingSink own = new RecordingSink();
      engine.handle(
          new JsonRpcRequest(
              json.getNodeFactory().numberNode(7),
              "tools/call",
              json.readTree("{\"name\":\"work-then-ask\"}")),
          client(DECLARING, ALICE_ID),
          own);
      return own.responses();
    }

    @Test
    void terminal_and_expired_tasks_do_not_count() throws Exception {
      for (int i = 0; i < 50; i++) {
        memory.create(active("expired-" + i, ALICE, Duration.ofHours(2)));
        memory.create(active("cancelled-" + i, ALICE, Duration.ZERO));
        assertThat(memory.cancel("cancelled-" + i, ALICE, T0)).isTrue();
      }
      storeActive(ALICE, 99);

      JsonNode created = call(client(DECLARING, ALICE_ID), SLOW);

      assertThat(created.get("resultType").asString()).isEqualTo("task");
      assertThat(settled(store.created.getFirst()).phase().state()).isEqualTo(TaskState.COMPLETED);
    }
  }

  @Nested
  class Setup {

    @Test
    void a_task_tool_without_a_task_runner_fails_at_registration() {
      ToolRegistry registry = new ToolRegistry();
      registry.register(
          registered(
              Arrays.stream(TaskTools.class.getDeclaredMethods())
                  .filter(m -> m.getName().equals("slow"))
                  .findFirst()
                  .orElseThrow(),
              new ToolSchemaGenerator(json)));
      ExceptionTranslators none = new ExceptionTranslators(List.of());
      ToolHandlers withoutRunner =
          new ToolHandlers(
              registry,
              new ToolResultMapper(json),
              none,
              new HandlerFailures(none, json, json),
              json,
              new Replay(new RequestStateCodec(ReplayKeys.ephemeral(), json), services, clock));
      MethodRegistry registered = new MethodRegistry();

      assertThatThrownBy(() -> withoutRunner.registerWith(registered))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("Tool 'slow' (")
          .hasMessageEndingWith(") is a task tool, but no task runner was given");
    }

    @Test
    void work_is_found_only_for_task_tools() {
      assertThat(handlers.workFor("slow")).isNotNull();
      assertThat(handlers.workFor("plain")).isNull();
      assertThat(handlers.workFor("missing")).isNull();
    }
  }

  @Nested
  class Non_declaring_client {

    @Test
    void a_non_declaring_client_runs_an_optional_task_tool_synchronously() {
      JsonNode result = call(NOT_DECLARING, "{\"name\":\"slow\"}");

      assertThat(result.get("resultType").asString()).isEqualTo("complete");
      assertThat(text(result)).isEqualTo("done 1");
      assertThat(store.created).isEmpty();
    }

    @Test
    void a_non_declaring_client_gets_32021_for_a_required_task_tool_and_the_handler_never_runs() {
      JsonRpcError error = callForError(NOT_DECLARING, "{\"name\":\"mandatory\"}");

      assertThat(error.code()).isEqualTo(-32021);
      assertThat(error.message()).isEqualTo("Missing required client capability");
      assertThat(error.data())
          .isEqualTo(
              json.readTree(
                  "{\"requiredCapabilities\":{\"extensions\":"
                      + "{\"io.modelcontextprotocol/tasks\":{}}}}"));
      assertThat(bean.mandatoryRuns).hasValue(0);
      assertThat(store.created).isEmpty();
    }

    @Test
    void the_legacy_task_param_is_ignored() {
      JsonNode result = call(NOT_DECLARING, "{\"name\":\"slow\",\"task\":{\"ttl\":60000}}");

      assertThat(result.get("resultType").asString()).isEqualTo("complete");
      assertThat(text(result)).isEqualTo("done 1");
      assertThat(store.created).isEmpty();
    }

    @Test
    void an_extensions_member_that_is_not_an_object_is_not_a_declaration() {
      JsonNode result =
          call("{\"extensions\":{\"io.modelcontextprotocol/tasks\":true}}", "{\"name\":\"slow\"}");

      assertThat(result.get("resultType").asString()).isEqualTo("complete");
      assertThat(store.created).isEmpty();
    }
  }

  @Nested
  class Gates {

    private ToolHandlers gated(String toolName, HandlerGate gate, MethodRegistry registered) {
      ToolRegistry registry = new ToolRegistry();
      registry.register(
          registered(
                  Arrays.stream(TaskTools.class.getDeclaredMethods())
                      .filter(m -> m.getName().equals(toolName))
                      .findFirst()
                      .orElseThrow(),
                  new ToolSchemaGenerator(json))
              .withGate(gate));
      ExceptionTranslators none = new ExceptionTranslators(List.of());
      ToolHandlers gatedHandlers =
          new ToolHandlers(
              registry,
              new ToolResultMapper(json),
              none,
              new HandlerFailures(none, json, json),
              json,
              new Replay(new RequestStateCodec(ReplayKeys.ephemeral(), json), services, clock),
              new ToolHandlers.Tasks(store, runner, settings, clock));
      gatedHandlers.registerWith(registered);
      return gatedHandlers;
    }

    private JsonNode send(MethodRegistry registered, String params) {
      return registered
          .find("tools/call")
          .orElseThrow()
          .handle(json.readTree(params), client(DECLARING), new RecordingSink());
    }

    @Test
    void task_tool_is_checked_at_acceptance_only() throws InterruptedException {
      RecordingGate gate = new RecordingGate();
      MethodRegistry registered = new MethodRegistry();
      gated("slow", gate, registered);

      JsonNode result = send(registered, SLOW);

      assertThat(result.get("resultType").asString()).isEqualTo("task");
      TaskRecord done = settled(result.get("taskId").asString());
      assertThat(done.phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(gate.asked()).containsExactly(ALICE_ID);
    }

    @Test
    void a_task_resumed_through_a_second_call_is_checked_once_per_call_and_not_on_its_run()
        throws InterruptedException {
      RecordingGate gate = new RecordingGate();
      MethodRegistry registered = new MethodRegistry();
      gated("askThenWork", gate, registered);
      String name = "{\"name\":\"ask-then-work\"";
      String state = send(registered, name + "}").get("requestState").asString();

      JsonNode result =
          send(
              registered,
              name + ",\"requestState\":\"" + state + "\",\"inputResponses\":" + ADA + "}");

      settled(result.get("taskId").asString());
      assertThat(gate.asked()).hasSize(2);
    }

    @Test
    void a_tasks_update_resume_does_not_ask_the_gate_again() throws InterruptedException {
      RecordingGate gate = new RecordingGate();
      MethodRegistry registered = new MethodRegistry();
      ToolHandlers gatedHandlers = gated("workThenAsk", gate, registered);
      new TaskHandlers(store, runner, settings, gatedHandlers::workFor, json, clock)
          .registerWith(registered);
      String taskId = send(registered, "{\"name\":\"work-then-ask\"}").get("taskId").asString();
      assertThat(settled(taskId).phase().state()).isEqualTo(TaskState.INPUT_REQUIRED);

      registered
          .find("tasks/update")
          .orElseThrow()
          .handle(
              json.readTree("{\"taskId\":\"" + taskId + "\",\"inputResponses\":" + ADA + "}"),
              client(DECLARING),
              new RecordingSink());

      assertThat(settled(taskId).phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(gate.asked()).containsExactly(ALICE_ID);
    }

    @Test
    void argument_dependent_task_tool_fails_startup() {
      HandlerGate argumentDependent = SubjectGate.dependingOnArguments();
      MethodRegistry registered = new MethodRegistry();

      assertThatThrownBy(() -> gated("slow", argumentDependent, registered))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("Tool 'slow' (")
          .hasMessageContaining("is a task tool whose access depends on its arguments")
          .hasMessageContaining("hasRole");
    }

    @Test
    void an_argument_dependent_gate_on_a_plain_tool_starts() {
      ToolRegistry registry = new ToolRegistry();
      registry.register(
          registered(
                  Arrays.stream(TaskTools.class.getDeclaredMethods())
                      .filter(m -> m.getName().equals("plain"))
                      .findFirst()
                      .orElseThrow(),
                  new ToolSchemaGenerator(json))
              .withGate(SubjectGate.dependingOnArguments()));
      ExceptionTranslators none = new ExceptionTranslators(List.of());

      assertThatCode(() ->
              new ToolHandlers(
                      registry,
                      new ToolResultMapper(json),
                      none,
                      new HandlerFailures(none, json, json),
                      json,
                      new Replay(
                          new RequestStateCodec(ReplayKeys.ephemeral(), json), services, clock),
                      new ToolHandlers.Tasks(store, runner, settings, clock))
                  .registerWith(new MethodRegistry()))
          .doesNotThrowAnyException();
    }
  }
}
