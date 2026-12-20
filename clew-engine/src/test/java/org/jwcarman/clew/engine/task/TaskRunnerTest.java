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
package org.jwcarman.clew.engine.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.jwcarman.clew.engine.task.TaskFixtures.T0;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.read.ListAppender;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.jwcarman.clew.api.ClewContext;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.Progress;
import org.jwcarman.clew.api.TakeoverPolicy;
import org.jwcarman.clew.engine.RecordingSink;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.TestEngines;
import org.jwcarman.clew.engine.access.GatedCall;
import org.jwcarman.clew.engine.access.RecordingGate;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.handler.HandlerInvoker;
import org.jwcarman.clew.engine.handler.HandlerMethod;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcException;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcRequest;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResult;
import org.jwcarman.clew.engine.replay.ElicitationShapes;
import org.jwcarman.clew.engine.replay.ReplaySettings;
import org.jwcarman.clew.engine.replay.Round;
import org.jwcarman.clew.engine.task.HookedStore.Write;
import org.jwcarman.clew.engine.task.wire.TaskHandlers;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class TaskRunnerTest {

  static final String INTERNAL_ERROR = "Internal error";
  static final String STORE_DOWN = "store down";

  static final JsonMapper JSON = JsonMapper.builder().build();
  static final Round.Services SERVICES =
      new Round.Services(new ElicitationShapes(JSON), JSON, JSON, ReplaySettings.DEFAULTS);
  static final Duration LEASE = Duration.ofSeconds(30);
  static final Duration HEARTBEAT = Duration.ofSeconds(10);
  static final String NODE_A = "node-a";
  static final String NODE_B = "node-b";
  static final String ID = "task-1";
  static final String OTHER = "task-2";
  static final String TOKEN = "token-1";
  static final Duration STATUS_INTERVAL = Duration.ofSeconds(1);
  static final int MAX_ATTEMPTS = 5;
  static final String FORM = "{\"elicitation\":{\"form\":{}}}";
  static final ObjectNode RESULT = object("{\"content\":[{\"type\":\"text\",\"text\":\"done\"}]}");

  record Name(String name) {}

  public static class Gated {
    public String run() {
      return "ran";
    }
  }

  private final ManualClock clock = new ManualClock(T0);
  private final HookedStore store = new HookedStore(new InMemoryTaskStore());
  private final ManualHeartbeat heartbeat = new ManualHeartbeat();
  private final TrackedThreads threads = new TrackedThreads();
  private final List<Duration> sleeps = new CopyOnWriteArrayList<>();
  private final AtomicReference<Runnable> onSleep = new AtomicReference<>(() -> {});
  private final StoreRetry.Sleeper sleeper =
      pause -> {
        sleeps.add(pause);
        onSleep.get().run();
      };
  private final TaskRunner runner = runner(NODE_A, 1_048_576);

  private final Logger runnerLogger = (Logger) LoggerFactory.getLogger(TaskRunner.class);
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
  private Level originalLevel;
  private boolean originalAdditive;

  @BeforeEach
  void capture_runner_logs() {
    originalLevel = runnerLogger.getLevel();
    originalAdditive = runnerLogger.isAdditive();
    runnerLogger.setLevel(Level.DEBUG);
    runnerLogger.setAdditive(false);
    logs.start();
    runnerLogger.addAppender(logs);
  }

  @AfterEach
  void release_runner_logs() throws InterruptedException {
    runner.close();
    threads.joinAll();
    runnerLogger.detachAppender(logs);
    runnerLogger.setLevel(originalLevel);
    runnerLogger.setAdditive(originalAdditive);
    logs.stop();
  }

  static ObjectNode object(String json) {
    return (ObjectNode) JSON.readTree(json);
  }

  static TaskSettings settings(String nodeId, int maxJournalBytes) {
    return new TaskSettings(
        Duration.ofHours(1),
        Duration.ofSeconds(1),
        LEASE,
        HEARTBEAT,
        maxJournalBytes,
        nodeId,
        TaskSettings.Limits.defaults());
  }

  static TaskRecord claimed(String taskId, String owner, TakeoverPolicy policy) {
    TaskRequest request =
        new TaskRequest(
            "job",
            JSON.createObjectNode(),
            object(FORM),
            TaskFixtures.ALICE,
            TaskFixtures.aliceAttributes(),
            policy,
            T0,
            Duration.ofHours(1));
    return TaskRecord.of(taskId, "exec-" + taskId, request, JSON.createArrayNode())
        .withLease(new Lease(owner, T0.plus(LEASE), TOKEN));
  }

  private TaskRunner runner(String nodeId, int maxJournalBytes) {
    return new TaskRunner(
        store, settings(nodeId, maxJournalBytes), SERVICES, clock, threads, heartbeat, sleeper);
  }

  /** A runner on node A that runs at most {@code maxRunning} executions at once. */
  private TaskRunner capped(int maxRunning) {
    TaskSettings capped =
        new TaskSettings(
            Duration.ofHours(1),
            Duration.ofSeconds(1),
            LEASE,
            HEARTBEAT,
            1_048_576,
            NODE_A,
            new TaskSettings.Limits(maxRunning, STATUS_INTERVAL, MAX_ATTEMPTS, 10_000, 100));
    return new TaskRunner(store, capped, SERVICES, clock, threads, heartbeat, sleeper);
  }

  /** A new working task with no lease, as a handoff gives it to the runner. */
  static TaskRecord unleased(String taskId) {
    return unleased(taskId, TakeoverPolicy.RESUME);
  }

  /** A new working task with no lease and the given takeover policy. */
  static TaskRecord unleased(String taskId, TakeoverPolicy policy) {
    return claimed(taskId, NODE_A, policy).withLease(null);
  }

  private void startTask(TaskRunner on, TaskWork work) {
    TaskRecord task = claimed(ID, NODE_A, TakeoverPolicy.RESUME);
    store.create(task);
    on.start(task, work);
  }

  private TaskRecord stored() {
    return store.get(ID).orElseThrow();
  }

  private List<ILoggingEvent> warnings() {
    return logs.list.stream().filter(e -> e.getLevel() == Level.WARN).toList();
  }

  private static ObjectNode error(int code, String message) {
    ObjectNode error = JSON.createObjectNode();
    error.put("code", code);
    error.put("message", message);
    return error;
  }

  static void awaitQuietly(CountDownLatch latch) {
    try {
      latch.await();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new AssertionError("interrupted", e);
    }
  }

  static void joinQuietly(Thread thread) {
    try {
      thread.join();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new AssertionError("interrupted", e);
    }
  }

  /** Blocks until the thread is interrupted. */
  static void awaitInterrupt() {
    try {
      new CountDownLatch(1).await();
    } catch (InterruptedException _) {
      Thread.currentThread().interrupt();
    }
  }

  /** Waits until the thread is parked, as on a lock; fails if it never is. */
  static void awaitWaiting(Thread thread) throws InterruptedException {
    long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
    while (thread.getState() != Thread.State.WAITING) {
      if (System.nanoTime() > deadline) {
        throw new AssertionError(thread.getName() + " never waited");
      }
      Thread.sleep(1);
    }
  }

  static void awaitEnd(Thread thread) {
    try {
      thread.join();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new AssertionError("interrupted", e);
    }
  }

  private List<ILoggingEvent> errors() {
    return logs.list.stream().filter(e -> e.getLevel() == Level.ERROR).toList();
  }

  /** A log event as an appender would write it: its message, then each throwable's message. */
  static String rendered(ILoggingEvent event) {
    StringBuilder line = new StringBuilder(event.getFormattedMessage());
    for (IThrowableProxy thrown = event.getThrowableProxy();
        thrown != null;
        thrown = thrown.getCause()) {
      line.append(" | ").append(thrown.getClassName()).append(": ").append(thrown.getMessage());
      for (IThrowableProxy suppressed : thrown.getSuppressed()) {
        line.append(" | ").append(suppressed.getMessage());
      }
    }
    return line.toString();
  }

  /** Sends {@code tasks/update} as alice through the wire handlers of {@code on}. */
  private JsonRpcResponse update(
      TaskRunner on, Function<String, TaskWork> workFor, String taskId, ObjectNode responses) {
    MethodRegistry methods = new MethodRegistry();
    new TaskHandlers(store, on, settings(NODE_A, 1_048_576), workFor, JSON, clock)
        .registerWith(methods);
    ObjectNode params = JSON.createObjectNode();
    params.put("taskId", taskId);
    params.set("inputResponses", responses);
    RequestContext ctx =
        RequestContext.of(
                new RequestMeta(
                    ProtocolVersion.CURRENT,
                    object("{\"extensions\":{\"io.modelcontextprotocol/tasks\":{}}}"),
                    null))
            .withIdentity(TaskFixtures.ALICE_IDENTITY);
    RecordingSink sink = new RecordingSink();
    TestEngines.engine(methods)
        .handle(
            new JsonRpcRequest(JSON.getNodeFactory().numberNode(1), "tasks/update", params),
            ctx,
            sink);
    assertThat(sink.responses()).hasSize(1);
    return sink.responses().get(0);
  }

  /** An error a work throws. */
  static final class Boom extends Error {
    private static final long serialVersionUID = 1L;

    Boom(String message) {
      super(message);
    }
  }

  /**
   * A work that waits, ignoring interrupts, until the test releases it, then reports progress and
   * tries one more step.
   */
  private static final class Stale implements TaskWork {

    final CountDownLatch started = new CountDownLatch(1);
    final CountDownLatch release = new CountDownLatch(1);
    final AtomicBoolean lateStepFailed = new AtomicBoolean();
    final AtomicInteger lateStepRuns = new AtomicInteger();
    final AtomicBoolean cancelledSeen = new AtomicBoolean();

    @Override
    public JsonNode run(TaskRecord task, ClewContext ctx) {
      started.countDown();
      boolean interrupted = false;
      while (true) {
        try {
          release.await();
          break;
        } catch (InterruptedException _) {
          interrupted = true;
        }
      }
      cancelledSeen.set(ctx.isCancelled());
      ctx.progress(Progress.of(1).withMessage("late"));
      try {
        ctx.step("late", Integer.class, lateStepRuns::incrementAndGet);
      } catch (IllegalStateException _) {
        lateStepFailed.set(true);
      }
      if (interrupted) {
        Thread.currentThread().interrupt();
      }
      return RESULT;
    }
  }

  /** A work that blocks until interrupted, notes what it saw, and then returns a result anyway. */
  private static final class Blocking implements TaskWork {

    final CountDownLatch started = new CountDownLatch(1);
    final CountDownLatch release = new CountDownLatch(1);
    final AtomicBoolean interrupted = new AtomicBoolean();
    final AtomicBoolean cancelledSeen = new AtomicBoolean();

    @Override
    public JsonNode run(TaskRecord task, ClewContext ctx) {
      started.countDown();
      while (true) {
        try {
          release.await();
          return RESULT;
        } catch (InterruptedException _) {
          // This work ignores interrupts, as a blocking call that swallows them would.
          interrupted.set(true);
          cancelledSeen.set(ctx.isCancelled());
          release.countDown();
        }
      }
    }
  }

  @Nested
  class Over_a_serializing_store {

    private final SerializingTaskStore durable = new SerializingTaskStore();
    private final TaskRunner over =
        new TaskRunner(durable, settings(NODE_A, 1_048_576), SERVICES, clock, threads, heartbeat);

    @AfterEach
    void close_runner() {
      over.close();
    }

    @Test
    void a_settle_through_a_serializing_store_is_seen_as_settled() throws InterruptedException {
      ObjectNode fractional = object("{\"x\":1.5}");
      TaskRecord task = claimed(ID, NODE_A, TakeoverPolicy.RESUME);
      durable.create(task);
      over.start(task, (t, ctx) -> fractional);
      threads.joinAll();

      TaskRecord stored = durable.get(ID).orElseThrow();
      assertThat(stored.phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(stored.phase().outcome().get("x").decimalValue())
          .isEqualByComparingTo(new BigDecimal("1.5"));
      assertThat(warnings()).isEmpty();
    }

    @Test
    void a_failed_settle_through_a_serializing_store_warns_once() throws InterruptedException {
      TaskRecord task = claimed(ID, NODE_A, TakeoverPolicy.RESUME);
      durable.create(task);
      over.start(
          task,
          (t, ctx) -> {
            throw new IllegalStateException(STORE_DOWN);
          });
      threads.joinAll();

      assertThat(durable.get(ID).orElseThrow().phase().state()).isEqualTo(TaskState.FAILED);
      assertThat(warnings()).hasSize(1);
    }

    @Test
    void a_lost_lease_takeover_through_a_serializing_store_is_seen_as_settled() {
      TaskRecord task = claimed(ID, NODE_B, TakeoverPolicy.FAIL);
      durable.create(task);
      clock.advance(LEASE);

      Optional<TaskRecord> taken = over.takeOverIfAbandoned(task, tool -> (t, ctx) -> RESULT);

      assertThat(taken).isPresent();
      assertThat(taken.orElseThrow().phase().state()).isEqualTo(TaskState.FAILED);
    }

    @Test
    void a_gone_tool_through_a_serializing_store_leaves_the_task() {
      TaskRecord task = claimed(ID, NODE_B, TakeoverPolicy.RESUME);
      durable.create(task);
      clock.advance(LEASE);

      Optional<TaskRecord> taken = over.takeOverIfAbandoned(task, tool -> null);

      assertThat(taken).isEmpty();
      assertThat(durable.get(ID).orElseThrow().lease()).isEqualTo(task.lease());
      assertThat(warnings()).isEmpty();
    }
  }

  @Nested
  class Outcomes {

    @Test
    void task_runner_contexts_are_task_runs() throws InterruptedException, NoSuchMethodException {
      RecordingGate gate = new RecordingGate();
      HandlerInvoker invoker =
          new HandlerInvoker(
                  HandlerMethod.of(Gated.class.getMethod("run"), Gated.class, "Handler method"),
                  new Gated(),
                  JSON)
              .withGate(gate);

      startTask(
          runner,
          (task, ctx) -> {
            invoker.invoke(null, ctx);
            return RESULT;
          });
      threads.joinAll();

      assertThat(gate.calls()).extracting(GatedCall::taskRun).containsExactly(true);
    }

    @Test
    void a_returned_value_completes_with_the_tool_result() throws InterruptedException {
      startTask(runner, (task, ctx) -> RESULT);
      threads.joinAll();

      TaskRecord task = stored();
      assertThat(task.phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(task.phase().outcome()).isEqualTo(RESULT);
      assertThat(task.phase().lastUpdatedAt()).isEqualTo(T0);
      assertThat(task.lease()).isNull();
      assertThat(runner.isRunning(ID)).isFalse();
      assertThat(threads.threads()).allMatch(Thread::isVirtual);
    }

    @Test
    void a_tool_error_completes_with_is_error_true() throws InterruptedException {
      ObjectNode toolError =
          object("{\"content\":[{\"type\":\"text\",\"text\":\"nope\"}],\"isError\":true}");
      startTask(runner, (task, ctx) -> toolError);
      threads.joinAll();

      assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(stored().phase().outcome().get("isError").asBoolean()).isTrue();
    }

    @Test
    void a_protocol_error_fails_with_that_error() throws InterruptedException {
      startTask(
          runner,
          (task, ctx) -> {
            throw new JsonRpcException.ProtocolError(-32042, "Nope", object("{\"x\":1}"));
          });
      threads.joinAll();

      ObjectNode expected = error(-32042, "Nope");
      expected.set("data", object("{\"x\":1}"));
      assertThat(stored().phase().state()).isEqualTo(TaskState.FAILED);
      assertThat(stored().phase().outcome()).isEqualTo(expected);
      assertThat(stored().lease()).isNull();
      assertThat(warnings()).isEmpty();
    }

    @Test
    void an_unexpected_exception_fails_with_internal_error_and_one_warn()
        throws InterruptedException {
      startTask(
          runner,
          (task, ctx) -> {
            throw new IllegalStateException("boom");
          });
      threads.joinAll();

      assertThat(stored().phase().state()).isEqualTo(TaskState.FAILED);
      assertThat(stored().phase().outcome()).isEqualTo(error(-32603, INTERNAL_ERROR));
      assertThat(warnings()).hasSize(1);
      ILoggingEvent warning = warnings().getFirst();
      assertThat(warning.getFormattedMessage()).contains(ID).contains("job");
      assertThat(warning.getThrowableProxy().getMessage()).isEqualTo("boom");
    }

    @Test
    void a_journal_over_the_cap_fails_and_warns_naming_the_task_and_tool()
        throws InterruptedException {
      TaskRunner small = runner(NODE_A, 100);
      startTask(
          small,
          (task, ctx) -> {
            try {
              ctx.step("big", String.class, () -> "x".repeat(200));
            } catch (IllegalStateException _) {
              // The round remembers it is over the cap.
            }
            return RESULT;
          });
      threads.joinAll();
      small.close();

      assertThat(stored().phase().state()).isEqualTo(TaskState.FAILED);
      assertThat(stored().phase().outcome())
          .isEqualTo(error(-32603, "The journal is over clew.tasks.max-journal-size"));
      assertThat(warnings()).hasSize(1);
      assertThat(warnings().getFirst().getFormattedMessage())
          .contains(ID)
          .contains("'job'")
          .contains("clew.tasks.max-journal-size");
    }

    @Test
    void a_handler_that_stops_short_of_its_journal_fails_with_invalid_params()
        throws InterruptedException {
      startTask(runner, parkAfterOneStep());
      threads.joinAll();

      Optional<TaskRecord> resumed =
          runner.resume(stored(), TaskFixtures.ALICE, ANSWER, tool -> (task, ctx) -> RESULT);
      threads.joinAll();

      assertThat(resumed).isPresent();
      assertThat(stored().phase().state()).isEqualTo(TaskState.FAILED);
      assertThat(stored().phase().outcome().get("code").asInt()).isEqualTo(-32602);
      assertThat(warnings()).isEmpty();
    }

    @Test
    void an_invalid_answer_fails_with_invalid_params_even_if_the_handler_swallows_it()
        throws InterruptedException {
      startTask(runner, parkAfterOneStep());
      threads.joinAll();

      runner.resume(
          stored(),
          TaskFixtures.ALICE,
          object("{\"name\":{\"action\":\"maybe\"}}"),
          tool ->
              (task, ctx) -> {
                ctx.step("one", String.class, () -> "a");
                try {
                  ctx.elicit("name", "Your name?", Name.class);
                } catch (JsonRpcException _) {
                  // The round remembers its failure.
                }
                return RESULT;
              });
      threads.joinAll();

      assertThat(stored().phase().state()).isEqualTo(TaskState.FAILED);
      assertThat(stored().phase().outcome())
          .isEqualTo(error(-32602, "Invalid input response 'name'"));
    }
  }

  static final ObjectNode ANSWER =
      object("{\"name\":{\"action\":\"accept\",\"content\":{\"name\":\"Ada\"}}}");

  /** Runs step one, then asks for a name; once answered, runs step two and returns. */
  static TaskWork parkAfterOneStep(AtomicInteger stepTwoRuns) {
    return (task, ctx) -> {
      ctx.step("one", String.class, () -> "a");
      Name name = ctx.elicit("name", "Your name?", Name.class).orElseThrow();
      ctx.step(
          "two",
          String.class,
          () -> {
            stepTwoRuns.incrementAndGet();
            return name.name();
          });
      return RESULT;
    };
  }

  static TaskWork parkAfterOneStep() {
    return parkAfterOneStep(new AtomicInteger());
  }

  @Nested
  class Input {

    @Test
    void an_unanswered_elicit_parks_as_input_required_with_its_request()
        throws InterruptedException {
      startTask(runner, parkAfterOneStep());
      threads.joinAll();

      TaskRecord task = stored();
      assertThat(task.phase().state()).isEqualTo(TaskState.INPUT_REQUIRED);
      assertThat(task.lease()).isNull();
      assertThat(task.input().pendingKey()).isEqualTo("name");
      assertThat(task.input().inputResponses()).isNull();
      JsonNode request = task.input().pendingRequest();
      assertThat(request.get("method").asString()).isEqualTo("elicitation/create");
      assertThat(request.at("/params/message").asString()).isEqualTo("Your name?");
      assertThat(request.at("/params/requestedSchema/properties/name/type").asString())
          .isEqualTo("string");
      assertThat(task.journal()).hasSize(2);
      assertThat(runner.isRunning(ID)).isFalse();
    }

    @Test
    void an_answer_resumes_the_task_and_replays_what_ran_before() throws InterruptedException {
      AtomicInteger stepTwoRuns = new AtomicInteger();
      startTask(runner, parkAfterOneStep(stepTwoRuns));
      threads.joinAll();

      Optional<TaskRecord> resumed =
          runner.resume(
              stored(), TaskFixtures.ALICE, ANSWER, tool -> parkAfterOneStep(stepTwoRuns));
      threads.joinAll();

      assertThat(resumed).isPresent();
      assertThat(resumed.get().lease().owner()).isEqualTo(NODE_A);
      assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(stored().journal()).hasSize(3);
      assertThat(stepTwoRuns).hasValue(1);
    }

    @Test
    void responses_without_the_pending_key_change_nothing() throws InterruptedException {
      startTask(runner, parkAfterOneStep());
      threads.joinAll();
      TaskRecord parked = stored();

      Optional<TaskRecord> resumed =
          runner.resume(
              stored(),
              TaskFixtures.ALICE,
              object("{\"other\":{\"action\":\"decline\"}}"),
              tool -> parkAfterOneStep());

      assertThat(resumed).isEmpty();
      assertThat(stored()).isEqualTo(parked);
    }

    @Test
    void a_resume_by_another_principal_changes_nothing() throws InterruptedException {
      startTask(runner, parkAfterOneStep());
      threads.joinAll();
      TaskRecord parked = stored();

      Optional<TaskRecord> resumed =
          runner.resume(stored(), "mallory", ANSWER, tool -> parkAfterOneStep());

      assertThat(resumed).isEmpty();
      assertThat(stored()).isEqualTo(parked);
    }

    @Test
    void concurrent_updates_resume_exactly_once() throws InterruptedException {
      TaskRunner nodeB = runner(NODE_B, 1_048_576);
      AtomicInteger stepTwoRuns = new AtomicInteger();
      startTask(runner, parkAfterOneStep(stepTwoRuns));
      threads.joinAll();

      CountDownLatch firstIn = new CountDownLatch(1);
      CountDownLatch secondIn = new CountDownLatch(1);
      AtomicInteger calls = new AtomicInteger();
      store.beforeUpdate(id -> {
        int call = calls.getAndIncrement();
        if (call == 0) {
          firstIn.countDown();
          awaitQuietly(secondIn);
        } else if (call == 1) {
          secondIn.countDown();
        }
      });
      List<Optional<TaskRecord>> outcomes = new CopyOnWriteArrayList<>();
      Thread first =
          Thread.ofVirtual()
              .start(() ->
                  outcomes.add(
                      runner.resume(
                          stored(),
                          TaskFixtures.ALICE,
                          ANSWER,
                          tool -> parkAfterOneStep(stepTwoRuns))));
      firstIn.await();
      Thread second =
          Thread.ofVirtual()
              .start(() ->
                  outcomes.add(
                      nodeB.resume(
                          stored(),
                          TaskFixtures.ALICE,
                          ANSWER,
                          tool -> parkAfterOneStep(stepTwoRuns))));
      first.join();
      second.join();
      store.beforeUpdate(id -> {});
      threads.joinAll();
      nodeB.close();

      assertThat(outcomes).hasSize(2);
      assertThat(outcomes.stream().filter(Optional::isPresent)).hasSize(1);
      assertThat(stepTwoRuns).hasValue(1);
      assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
    }
  }

  @Nested
  class Progress_and_journal {

    @Test
    void a_status_message_is_stored_without_nul() throws InterruptedException {
      startTask(
          runner,
          (task, ctx) -> {
            ctx.progress(Progress.of(1).withMessage("half\u0000way\u0000"));
            return RESULT;
          });
      threads.joinAll();

      assertThat(stored().phase().statusMessage()).isEqualTo("halfway");
    }

    @Test
    void replayed_progress_does_not_rewrite_the_status() throws InterruptedException {
      TaskWork work =
          (task, ctx) -> {
            ctx.progress(Progress.of(1).withMessage("one"));
            ctx.step("one", String.class, () -> "a");
            ctx.progress(Progress.of(2).withMessage("asking"));
            Name name = ctx.elicit("name", "Your name?", Name.class).orElseThrow();
            ctx.progress(Progress.of(3).withMessage("hello " + name.name()));
            return RESULT;
          };
      startTask(runner, work);
      threads.joinAll();
      int parkedWrites = store.statusWrites();
      clock.advance(STATUS_INTERVAL);

      runner.resume(stored(), TaskFixtures.ALICE, ANSWER, tool -> work);
      threads.joinAll();

      assertThat(store.statusWrites() - parkedWrites).isEqualTo(1);
      assertThat(stored().phase().statusMessage()).isEqualTo("hello Ada");
      assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
    }

    @Test
    void progress_replayed_after_a_takeover_does_not_rewrite_the_status()
        throws InterruptedException {
      AtomicBoolean onA = new AtomicBoolean(true);
      CountDownLatch inThree = new CountDownLatch(1);
      List<String> seenInThree = new CopyOnWriteArrayList<>();
      TaskWork work =
          (task, ctx) -> {
            ctx.progress(Progress.of(1).withMessage("one"));
            ctx.step("one", String.class, () -> "a");
            if (onA.get()) {
              clock.advance(STATUS_INTERVAL);
            }
            ctx.progress(Progress.of(2).withMessage("two"));
            ctx.step("two", String.class, () -> "b");
            if (onA.get()) {
              clock.advance(STATUS_INTERVAL);
            }
            ctx.progress(Progress.of(3).withMessage("three"));
            ctx.step(
                "three",
                String.class,
                () -> {
                  if (onA.getAndSet(false)) {
                    inThree.countDown();
                    awaitInterrupt();
                    throw new IllegalStateException("node A went away");
                  }
                  seenInThree.add(stored().phase().statusMessage());
                  return "c";
                });
            return RESULT;
          };
      startTask(runner, work);
      inThree.await();
      runner.close();
      threads.joinAll();
      assertThat(stored().phase().statusMessage()).isEqualTo("three");
      int writesOnA = store.statusWrites();
      clock.advance(LEASE);
      TaskRunner nodeB = runner(NODE_B, 1_048_576);

      assertThat(nodeB.takeOverIfAbandoned(stored(), tool -> work)).isPresent();
      threads.joinAll();
      nodeB.close();

      // "one" and "two" are replayed and not written; "three" comes after the journal's end.
      assertThat(seenInThree).containsExactly("three");
      assertThat(store.statusWrites() - writesOnA).isEqualTo(1);
      assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(stored().phase().statusMessage()).isEqualTo("three");
    }

    @Test
    void progress_updates_the_status_message_and_sends_nothing() throws InterruptedException {
      List<String> seen = new CopyOnWriteArrayList<>();
      startTask(
          runner,
          (task, ctx) -> {
            ctx.progress(Progress.of(1).withTotal(4));
            seen.add(stored().phase().statusMessage());
            clock.advance(STATUS_INTERVAL);
            ctx.progress(Progress.of(2.5));
            seen.add(stored().phase().statusMessage());
            clock.advance(STATUS_INTERVAL);
            ctx.progress(Progress.of(3).withMessage("Almost there"));
            seen.add(stored().phase().statusMessage());
            return RESULT;
          });
      threads.joinAll();

      assertThat(seen).containsExactly("1/4", "2.5", "Almost there");
      assertThat(stored().phase().statusMessage()).isEqualTo("Almost there");
      assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
    }

    @Test
    void the_task_sink_sends_no_response() {
      TaskSink sink = new TaskSink(message -> {}, () -> false, () -> false);

      assertThatThrownBy(() -> sink.respond(null)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void the_journal_is_persisted_after_each_step_before_the_next_runs()
        throws InterruptedException {
      List<Integer> sizes = new CopyOnWriteArrayList<>();
      startTask(
          runner,
          (task, ctx) -> {
            ctx.step("one", String.class, () -> "a");
            ctx.step(
                "two",
                String.class,
                () -> {
                  sizes.add(stored().journal().size());
                  return "b";
                });
            ctx.step(
                "three",
                String.class,
                () -> {
                  sizes.add(stored().journal().size());
                  return "c";
                });
            return RESULT;
          });
      threads.joinAll();

      assertThat(sizes).containsExactly(1, 2);
      assertThat(stored().journal()).hasSize(3);
    }
  }

  @Nested
  class Heartbeat_and_cancel {

    @Test
    void the_heartbeat_runs_every_interval_and_renews_the_lease() throws InterruptedException {
      Blocking work = new Blocking();
      startTask(runner, work);
      work.started.await();

      clock.advance(HEARTBEAT);
      heartbeat.beat();

      assertThat(heartbeat.delaysNanos()).isNotEmpty().allMatch(d -> d == HEARTBEAT.toNanos());
      assertThat(stored().lease().owner()).isEqualTo(NODE_A);
      assertThat(stored().lease().expiresAt()).isAfterOrEqualTo(T0.plus(HEARTBEAT).plus(LEASE));
      assertThat(work.interrupted).isFalse();
      work.release.countDown();
    }

    @Test
    void cancel_is_seen_on_the_next_heartbeat_and_interrupts() throws InterruptedException {
      Blocking work = new Blocking();
      startTask(runner, work);
      work.started.await();

      store.cancel(ID, TaskFixtures.ALICE, clock.instant());
      assertThat(threads.threads()).allMatch(Thread::isAlive);
      assertThat(work.interrupted).isFalse();
      heartbeat.beat();
      threads.joinAll();

      assertThat(work.interrupted).isTrue();
      assertThat(work.cancelledSeen).isTrue();
      assertThat(stored().phase().state()).isEqualTo(TaskState.CANCELLED);
      assertThat(runner.isRunning(ID)).isFalse();
    }

    @Test
    void a_result_after_cancel_is_discarded_and_the_status_stays_cancelled()
        throws InterruptedException {
      Blocking work = new Blocking();
      startTask(runner, work);
      work.started.await();

      store.cancel(ID, TaskFixtures.ALICE, clock.instant());
      heartbeat.beat();
      threads.joinAll();

      assertThat(work.interrupted).isTrue();
      assertThat(stored().phase().state()).isEqualTo(TaskState.CANCELLED);
      assertThat(stored().phase().outcome()).isNull();
      assertThat(warnings()).isEmpty();
    }

    @Test
    void a_lost_lease_interrupts_the_local_execution() throws InterruptedException {
      Blocking work = new Blocking();
      startTask(runner, work);
      work.started.await();
      Lease other = new Lease(NODE_B, T0.plus(Duration.ofMinutes(5)), TaskIds.newId());

      store.moveLease(ID, other);
      heartbeat.beat();
      threads.joinAll();

      assertThat(work.interrupted).isTrue();
      assertThat(work.cancelledSeen).isTrue();
      assertThat(stored().phase().state()).isEqualTo(TaskState.WORKING);
      assertThat(stored().lease()).isEqualTo(other);
      assertThat(runner.isRunning(ID)).isFalse();
    }

    @Test
    void an_expired_task_is_interrupted() throws InterruptedException {
      Blocking work = new Blocking();
      startTask(runner, work);
      work.started.await();

      clock.advance(Duration.ofHours(1));
      heartbeat.beat();
      threads.joinAll();

      assertThat(work.interrupted).isTrue();
      assertThat(stored().phase().state()).as("not settled").isEqualTo(TaskState.WORKING);
    }

    @Test
    void a_journal_write_after_the_lease_is_lost_stops_without_settling()
        throws InterruptedException {
      Lease other = new Lease(NODE_B, T0.plus(Duration.ofMinutes(5)), TaskIds.newId());
      AtomicInteger stepTwoRuns = new AtomicInteger();
      startTask(
          runner,
          (task, ctx) -> {
            try {
              ctx.step(
                  "one",
                  String.class,
                  () -> {
                    store.moveLease(ID, other);
                    return "a";
                  });
            } catch (IllegalStateException _) {
              // The round latches the recorder's failure.
            }
            try {
              ctx.step("two", Integer.class, stepTwoRuns::incrementAndGet);
            } catch (IllegalStateException _) {
              // Still latched.
            }
            return RESULT;
          });
      threads.joinAll();

      assertThat(stepTwoRuns).hasValue(0);
      assertThat(stored().phase().state()).isEqualTo(TaskState.WORKING);
      assertThat(stored().lease()).isEqualTo(other);
      assertThat(stored().journal()).isEmpty();
      assertThat(warnings()).isEmpty();
    }

    @Test
    void close_interrupts_without_settling() throws InterruptedException {
      Blocking work = new Blocking();
      startTask(runner, work);
      work.started.await();

      runner.close();
      threads.joinAll();

      assertThat(work.interrupted).isTrue();
      assertThat(work.cancelledSeen).isTrue();
      assertThat(stored().phase().state()).isEqualTo(TaskState.WORKING);
      assertThat(stored().phase().outcome()).isNull();
      assertThat(heartbeat.allCancelled()).isTrue();
    }

    @Test
    void a_closed_runner_starts_nothing() {
      runner.close();
      TaskRecord task = claimed(ID, NODE_A, TakeoverPolicy.RESUME);
      store.create(task);
      TaskWork work = (r, ctx) -> RESULT;

      assertThatThrownBy(() -> runner.start(task, work)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void a_record_held_by_another_node_is_not_started() {
      TaskRecord task = claimed(ID, NODE_B, TakeoverPolicy.RESUME);
      store.create(task);
      TaskWork work = (r, ctx) -> RESULT;

      assertThatThrownBy(() -> runner.start(task, work))
          .isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Nested
  class Fencing_and_failures {

    @Test
    void a_same_node_resume_while_a_stale_execution_lives_stops_it_and_runs() throws Exception {
      Stale stale = new Stale();
      startTask(runner, stale);
      stale.started.await();
      clock.advance(LEASE);
      TaskRunner nodeB = runner(NODE_B, 1_048_576);
      AtomicInteger stepTwoRuns = new AtomicInteger();

      Optional<TaskRecord> taken =
          nodeB.takeOverIfAbandoned(stored(), tool -> parkAfterOneStep(stepTwoRuns));
      threads.threads().get(1).join();
      TaskRecord parked = stored();
      // No heartbeat has run on A, so its stale execution was never told to stop.
      Optional<TaskRecord> resumed =
          runner.resume(parked, TaskFixtures.ALICE, ANSWER, tool -> parkAfterOneStep(stepTwoRuns));
      threads.threads().get(2).join();

      assertThat(taken).isPresent();
      assertThat(parked.phase().state()).isEqualTo(TaskState.INPUT_REQUIRED);
      assertThat(resumed).isPresent();
      TaskRecord done = stored();
      assertThat(done.phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(stepTwoRuns).hasValue(1);

      stale.release.countDown();
      threads.joinAll();
      nodeB.close();

      assertThat(stale.cancelledSeen).isTrue();
      assertThat(stale.lateStepFailed).isTrue();
      assertThat(stored()).isEqualTo(done);
      assertThat(warnings()).isEmpty();
    }

    @Test
    void an_update_after_a_stale_local_execution_is_applied() throws Exception {
      String taskId = TaskIds.newId();
      Stale stale = new Stale();
      TaskRecord task = claimed(taskId, NODE_A, TakeoverPolicy.RESUME);
      store.create(task);
      runner.start(task, stale);
      stale.started.await();
      clock.advance(LEASE);
      TaskRunner nodeB = runner(NODE_B, 1_048_576);
      AtomicInteger stepTwoRuns = new AtomicInteger();
      Function<String, TaskWork> workFor = tool -> parkAfterOneStep(stepTwoRuns);
      assertThat(nodeB.takeOverIfAbandoned(store.get(taskId).orElseThrow(), workFor)).isPresent();
      threads.threads().get(1).join();
      // A's heartbeat finds the lease gone and stops its execution, whose thread lives on.
      heartbeat.beat();
      assertThat(runner.isRunning(taskId)).isTrue();

      JsonRpcResponse ack = update(runner, workFor, taskId, ANSWER);
      threads.threads().get(2).join();

      assertThat(ack).isInstanceOf(JsonRpcResult.class);
      TaskRecord done = store.get(taskId).orElseThrow();
      assertThat(done.phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(stepTwoRuns).hasValue(1);

      stale.release.countDown();
      threads.joinAll();
      nodeB.close();

      assertThat(stale.lateStepFailed).isTrue();
      assertThat(store.get(taskId)).contains(done);
      assertThat(warnings()).isEmpty();
    }

    @Test
    void a_stopped_execution_that_ends_after_its_replacement_leaves_the_replacement_running()
        throws Exception {
      Stale stale = new Stale();
      startTask(runner, stale);
      stale.started.await();
      store.moveLease(ID, new Lease(NODE_B, T0.plus(LEASE), TaskIds.newId()));
      heartbeat.beat();
      clock.advance(LEASE);
      Blocking replacement = new Blocking();

      assertThat(runner.takeOverIfAbandoned(stored(), tool -> replacement)).isPresent();
      replacement.started.await();
      stale.release.countDown();
      threads.threads().getFirst().join();

      assertThat(runner.isRunning(ID)).isTrue();
      Lease taken = stored().lease();
      clock.advance(Duration.ofSeconds(1));
      heartbeat.beat();
      assertThat(stored().lease().owner()).isEqualTo(NODE_A);
      assertThat(stored().lease().token()).isEqualTo(taken.token());
      assertThat(stored().lease().expiresAt()).isAfter(taken.expiresAt());
      assertThat(replacement.interrupted).isFalse();

      replacement.release.countDown();
      threads.joinAll();

      assertThat(stale.lateStepFailed).isTrue();
      assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
    }

    @Test
    void a_stale_execution_write_is_rejected_even_from_the_same_node() throws Exception {
      Stale stale = new Stale();
      startTask(runner, stale);
      stale.started.await();
      Lease newer = new Lease(NODE_A, T0.plus(Duration.ofMinutes(5)), TaskIds.newId());
      store.moveLease(ID, newer);

      stale.release.countDown();
      threads.joinAll();

      assertThat(stale.lateStepFailed).isTrue();
      TaskRecord task = stored();
      assertThat(task.phase().state()).isEqualTo(TaskState.WORKING);
      assertThat(task.phase().statusMessage()).isNull();
      assertThat(task.lease()).isEqualTo(newer);
      assertThat(task.journal()).isEmpty();
      assertThat(warnings()).isEmpty();
    }

    @Test
    void a_journal_write_the_store_did_not_apply_stops_the_execution() throws InterruptedException {
      AtomicInteger stepTwoRuns = new AtomicInteger();
      startTask(
          runner,
          (task, ctx) -> {
            try {
              ctx.step(
                  "one",
                  String.class,
                  () -> {
                    store.ignoreMutations(true);
                    return "a";
                  });
            } catch (IllegalStateException _) {
              // The round latches the refused write.
            }
            try {
              ctx.step("two", Integer.class, stepTwoRuns::incrementAndGet);
            } catch (IllegalStateException _) {
              // Still latched.
            }
            return RESULT;
          });
      threads.joinAll();
      store.ignoreMutations(false);

      assertThat(stepTwoRuns).hasValue(0);
      TaskRecord task = stored();
      assertThat(task.phase().state()).isEqualTo(TaskState.WORKING);
      assertThat(task.journal()).isEmpty();
      assertThat(task.lease().owner()).isEqualTo(NODE_A);
      assertThat(warnings()).isEmpty();
    }

    @Test
    void an_error_from_the_work_fails_the_task_and_is_rethrown() throws InterruptedException {
      startTask(
          runner,
          (task, ctx) -> {
            throw new Boom("bad");
          });
      threads.joinAll();

      assertThat(stored().phase().state()).isEqualTo(TaskState.FAILED);
      assertThat(stored().phase().outcome()).isEqualTo(error(-32603, INTERNAL_ERROR));
      assertThat(warnings()).hasSize(1);
      assertThat(warnings().getFirst().getFormattedMessage()).contains(ID).contains("'job'");
      assertThat(errors()).hasSize(1);
      assertThat(errors().getFirst().getThrowableProxy().getClassName())
          .isEqualTo(Boom.class.getName());
    }

    @Test
    void an_error_after_a_latched_failure_keeps_the_failure_and_is_rethrown()
        throws InterruptedException {
      startTask(runner, parkAfterOneStep());
      threads.joinAll();

      runner.resume(
          stored(),
          TaskFixtures.ALICE,
          object("{\"name\":{\"action\":\"maybe\"}}"),
          tool ->
              (task, ctx) -> {
                ctx.step("one", String.class, () -> "a");
                try {
                  ctx.elicit("name", "Your name?", Name.class);
                } catch (JsonRpcException _) {
                  // The round remembers its failure.
                }
                throw new Boom("bad");
              });
      threads.joinAll();

      assertThat(stored().phase().state()).isEqualTo(TaskState.FAILED);
      assertThat(stored().phase().outcome())
          .isEqualTo(error(-32602, "Invalid input response 'name'"));
      assertThat(warnings()).isEmpty();
      assertThat(errors()).hasSize(1);
      assertThat(errors().getFirst().getThrowableProxy().getClassName())
          .isEqualTo(Boom.class.getName());
    }

    @Test
    void an_error_after_an_unanswered_elicit_parks_the_task_and_is_rethrown()
        throws InterruptedException {
      startTask(
          runner,
          (task, ctx) -> {
            try {
              ctx.elicit("name", "Your name?", Name.class);
            } catch (RuntimeException _) {
              // The round remembers it is suspended.
            }
            throw new Boom("bad");
          });
      threads.joinAll();

      assertThat(stored().phase().state()).isEqualTo(TaskState.INPUT_REQUIRED);
      assertThat(stored().input().pendingKey()).isEqualTo("name");
      assertThat(warnings()).isEmpty();
      assertThat(errors()).hasSize(1);
      assertThat(errors().getFirst().getThrowableProxy().getClassName())
          .isEqualTo(Boom.class.getName());
    }

    @Test
    void a_store_that_fails_on_settle_is_logged_and_nothing_escapes() throws InterruptedException {
      AtomicBoolean failing = new AtomicBoolean();
      store.beforeUpdate(id -> {
        if (failing.get()) {
          throw new IllegalStateException(STORE_DOWN);
        }
      });
      startTask(
          runner,
          (task, ctx) -> {
            failing.set(true);
            return RESULT;
          });
      threads.joinAll();
      store.beforeUpdate(id -> {});

      assertThat(stored().phase().state()).isEqualTo(TaskState.WORKING);
      assertThat(warnings()).hasSize(1);
      assertThat(warnings().getFirst().getFormattedMessage()).contains(ID);
      assertThat(warnings().getFirst().getThrowableProxy().getMessage()).isEqualTo(STORE_DOWN);
      assertThat(errors()).isEmpty();
    }

    @Test
    void a_work_that_leaves_its_thread_interrupted_still_settles() throws InterruptedException {
      store.beforeUpdate(id -> {
        if (Thread.currentThread().isInterrupted()) {
          throw new IllegalStateException("interrupted store call");
        }
      });
      startTask(
          runner,
          (task, ctx) -> {
            Thread.currentThread().interrupt();
            return RESULT;
          });
      threads.joinAll();
      store.beforeUpdate(id -> {});

      assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(warnings()).isEmpty();
    }

    @Test
    void an_unexpected_exception_after_the_lease_moved_settles_nothing()
        throws InterruptedException {
      Lease other = new Lease(NODE_B, T0.plus(Duration.ofMinutes(5)), TaskIds.newId());
      startTask(
          runner,
          (task, ctx) -> {
            store.moveLease(ID, other);
            throw new IllegalStateException("boom");
          });
      threads.joinAll();

      assertThat(stored().phase().state()).isEqualTo(TaskState.WORKING);
      assertThat(stored().lease()).isEqualTo(other);
      // The failure's WARN is logged as the settle is built, before the store refuses it.
      assertThat(warnings()).hasSize(1);
    }
  }

  @Nested
  class Guards_and_races {

    @Test
    void two_leases_minted_in_the_same_instant_differ() {
      store.ignoreMutations(true);
      TaskWork work = (t, ctx) -> RESULT;
      TaskRecord read = unleased(ID);

      runner.takeOverIfAbandoned(read, tool -> work);
      runner.takeOverIfAbandoned(read, tool -> work);

      List<Lease> leases = store.claimLeases();
      assertThat(leases)
          .hasSize(2)
          .allSatisfy(lease -> {
            assertThat(lease.owner()).isEqualTo(NODE_A);
            assertThat(lease.expiresAt()).isEqualTo(T0.plus(LEASE));
          });
      assertThat(leases.getFirst()).isNotEqualTo(leases.getLast());
    }

    @Test
    void logs_name_tasks_by_short_id() throws InterruptedException {
      String resumed = TaskIds.newId();
      String failed = TaskIds.newId();
      String gone = TaskIds.newId();
      store.create(claimed(resumed, NODE_B, TakeoverPolicy.RESUME));
      store.create(claimed(failed, NODE_B, TakeoverPolicy.FAIL));
      store.create(claimed(gone, NODE_B, TakeoverPolicy.RESUME));
      clock.advance(LEASE);
      store.failAlways(Write.REPORT_STATUS);

      runner.takeOverIfAbandoned(
          store.get(resumed).orElseThrow(),
          tool ->
              (task, ctx) -> {
                ctx.progress(Progress.of(1).withMessage("working"));
                throw new IllegalStateException("broken");
              });
      threads.joinAll();
      runner.takeOverIfAbandoned(store.get(failed).orElseThrow(), tool -> (t, ctx) -> RESULT);
      runner.takeOverIfAbandoned(store.get(gone).orElseThrow(), tool -> null);

      List<String> ids = List.of(resumed, failed, gone);
      List<String> lines = logs.list.stream().map(TaskRunnerTest::rendered).toList();
      assertThat(lines).isNotEmpty();
      for (String id : ids) {
        assertThat(lines).noneMatch(line -> line.contains(id));
        assertThat(lines).anyMatch(line -> line.contains(id.substring(0, 8)));
      }
    }

    private TaskRecord abandonedBy(String owner, TakeoverPolicy policy) {
      TaskRecord task = claimed(ID, owner, policy);
      store.create(task);
      clock.advance(LEASE);
      return task;
    }

    @Test
    void a_task_that_is_not_working_is_not_started() {
      TaskRecord done =
          claimed(ID, NODE_A, TakeoverPolicy.RESUME).settle(TaskState.COMPLETED, RESULT, T0);
      TaskWork work = (r, ctx) -> RESULT;

      assertThatThrownBy(() -> runner.start(done, work))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining(ID);
    }

    @Test
    void a_task_without_a_lease_is_not_started() {
      TaskRecord unleased = claimed(ID, NODE_A, TakeoverPolicy.RESUME).withLease(null);
      TaskWork work = (r, ctx) -> RESULT;

      assertThatThrownBy(() -> runner.start(unleased, work))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining(ID);
    }

    @Test
    void a_task_already_running_here_is_not_started_again() throws InterruptedException {
      Blocking work = new Blocking();
      startTask(runner, work);
      work.started.await();
      TaskRecord again = stored();

      assertThatThrownBy(() -> runner.start(again, work))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("already running");
      work.release.countDown();
    }

    @Test
    void responses_that_are_not_an_object_are_refused() {
      JsonNode notAnObject = JSON.createArrayNode();

      TaskRecord waiting = claimed(ID, NODE_A, TakeoverPolicy.RESUME);

      assertThatThrownBy(
              () -> runner.resume(waiting, TaskFixtures.ALICE, notAnObject, tool -> null))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("inputResponses");
    }

    @Test
    void a_closed_runner_resumes_nothing() {
      runner.close();
      TaskRecord waiting = claimed(ID, NODE_A, TakeoverPolicy.RESUME);

      assertThatThrownBy(() -> runner.resume(waiting, TaskFixtures.ALICE, ANSWER, tool -> null))
          .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void a_task_past_its_ttl_is_not_resumed() throws InterruptedException {
      startTask(runner, parkAfterOneStep());
      threads.joinAll();
      TaskRecord parked = stored();
      clock.advance(Duration.ofHours(2));

      Optional<TaskRecord> resumed =
          runner.resume(parked, TaskFixtures.ALICE, ANSWER, tool -> (t, ctx) -> RESULT);

      assertThat(resumed).isEmpty();
      clock.advance(Duration.ofHours(-2));
      assertThat(stored().phase().state()).isEqualTo(TaskState.INPUT_REQUIRED);
    }

    @Test
    void a_closed_runner_takes_nothing_over() {
      TaskRecord abandoned = abandonedBy(NODE_B, TakeoverPolicy.RESUME);
      runner.close();

      assertThat(runner.takeOverIfAbandoned(abandoned, tool -> (t, ctx) -> RESULT)).isEmpty();
      assertThat(stored().lease().owner()).isEqualTo(NODE_B);
    }

    @Test
    void a_task_running_here_is_not_taken_over() throws InterruptedException {
      Blocking work = new Blocking();
      startTask(runner, work);
      work.started.await();
      clock.advance(LEASE);

      assertThat(runner.takeOverIfAbandoned(stored(), tool -> (t, ctx) -> RESULT)).isEmpty();
      work.release.countDown();
    }

    @Test
    void a_task_missing_from_the_store_is_not_taken_over() {
      TaskRecord unsaved = claimed(ID, NODE_B, TakeoverPolicy.RESUME);
      clock.advance(LEASE);

      assertThat(runner.takeOverIfAbandoned(unsaved, tool -> (t, ctx) -> RESULT)).isEmpty();
    }

    @Test
    void a_task_renewed_before_a_fail_takeover_lands_is_left_working() {
      TaskRecord abandoned = abandonedBy(NODE_B, TakeoverPolicy.FAIL);
      Lease renewed = new Lease(NODE_B, T0.plus(Duration.ofMinutes(5)), TaskIds.newId());
      AtomicBoolean once = new AtomicBoolean();
      store.beforeUpdate(id -> {
        if (once.compareAndSet(false, true)) {
          store.moveLease(id, renewed);
        }
      });

      assertThat(runner.takeOverIfAbandoned(abandoned, tool -> (t, ctx) -> RESULT)).isEmpty();

      assertThat(stored().phase().state()).isEqualTo(TaskState.WORKING);
      assertThat(stored().lease()).isEqualTo(renewed);
    }

    @Test
    void a_task_renewed_before_a_resume_takeover_lands_is_left_to_its_owner() {
      TaskRecord abandoned = abandonedBy(NODE_B, TakeoverPolicy.RESUME);
      Lease renewed = new Lease(NODE_B, T0.plus(Duration.ofMinutes(5)), TaskIds.newId());
      AtomicBoolean once = new AtomicBoolean();
      store.beforeUpdate(id -> {
        if (once.compareAndSet(false, true)) {
          store.moveLease(id, renewed);
        }
      });

      assertThat(runner.takeOverIfAbandoned(abandoned, tool -> (t, ctx) -> RESULT)).isEmpty();

      assertThat(runner.isRunning(ID)).isFalse();
      assertThat(stored().lease()).isEqualTo(renewed);
    }

    @Test
    void a_gone_tool_is_looked_up_before_any_claim() {
      TaskRecord abandoned = abandonedBy(NODE_B, TakeoverPolicy.RESUME);

      Optional<TaskRecord> taken = runner.takeOverIfAbandoned(abandoned, tool -> null);

      assertThat(taken).isEmpty();
      assertThat(store.attempts(Write.CLAIM)).isZero();
      assertThat(stored()).isEqualTo(abandoned);
      assertThat(warnings()).isEmpty();
    }

    @Test
    void a_resume_without_the_tool_stores_the_answer_and_runs_nothing()
        throws InterruptedException {
      startTask(runner, parkAfterOneStep());
      threads.joinAll();
      TaskRecord parked = stored();

      Optional<TaskRecord> resumed =
          runner.resume(parked, TaskFixtures.ALICE, ANSWER, tool -> null);

      assertThat(resumed).isPresent();
      assertThat(stored()).isEqualTo(resumed.get());
      assertThat(stored().phase().state()).isEqualTo(TaskState.WORKING);
      assertThat(stored().lease()).isNull();
      assertThat(stored().input().inputResponses()).isEqualTo(ANSWER);
      assertThat(threads.threads()).hasSize(1);
      assertThat(warnings()).isEmpty();
    }

    @Test
    void a_renewal_keeps_the_token_of_the_claim() throws InterruptedException {
      Blocking work = new Blocking();
      startTask(runner, work);
      work.started.await();
      Lease claimed = stored().lease();
      clock.advance(Duration.ofSeconds(1));

      heartbeat.beat();
      Lease renewed = stored().lease();

      assertThat(renewed.token()).isEqualTo(claimed.token());
      assertThat(renewed.expiresAt()).isEqualTo(claimed.expiresAt().plusSeconds(1));
      work.release.countDown();
    }

    @Test
    void a_heartbeat_that_fails_to_renew_warns_and_leaves_the_execution_running()
        throws InterruptedException {
      Blocking work = new Blocking();
      startTask(runner, work);
      work.started.await();
      AtomicBoolean failing = new AtomicBoolean(true);
      store.beforeUpdate(id -> {
        if (failing.get()) {
          throw new IllegalStateException(STORE_DOWN);
        }
      });

      heartbeat.beat();
      failing.set(false);

      assertThat(warnings()).hasSize(1);
      assertThat(warnings().getFirst().getFormattedMessage()).contains(ID);
      assertThat(warnings().getFirst().getThrowableProxy().getMessage()).isEqualTo(STORE_DOWN);
      assertThat(work.interrupted).isFalse();
      work.release.countDown();
    }

    @Test
    void a_stopped_execution_is_not_renewed_again() throws InterruptedException {
      Stale stale = new Stale();
      startTask(runner, stale);
      stale.started.await();
      store.cancel(ID, TaskFixtures.ALICE, clock.instant());
      heartbeat.beat();
      AtomicInteger updates = new AtomicInteger();
      store.beforeUpdate(id -> updates.incrementAndGet());

      heartbeat.beat();

      assertThat(updates).hasValue(0);
      stale.release.countDown();
    }

    @Test
    void a_work_that_returns_null_fails_with_internal_error_and_a_warn()
        throws InterruptedException {
      startTask(runner, (task, ctx) -> null);
      threads.joinAll();

      assertThat(stored().phase().state()).isEqualTo(TaskState.FAILED);
      assertThat(stored().phase().outcome()).isEqualTo(error(-32603, INTERNAL_ERROR));
      assertThat(warnings()).hasSize(1);
      assertThat(warnings().getFirst().getThrowableProxy().getMessage()).contains("null");
    }

    @Test
    void a_stopped_execution_reports_no_status_after_it_was_stopped() throws InterruptedException {
      Stale stale = new Stale();
      startTask(runner, stale);
      stale.started.await();
      store.cancel(ID, TaskFixtures.ALICE, clock.instant());
      heartbeat.beat();

      stale.release.countDown();
      threads.joinAll();

      assertThat(stored().phase().state()).isEqualTo(TaskState.CANCELLED);
      assertThat(stored().phase().statusMessage()).isNull();
      assertThat(stale.lateStepFailed).isTrue();
    }

    @Test
    void a_journal_that_cannot_be_read_fails_the_task_with_internal_error_and_a_warn()
        throws InterruptedException {
      TaskRecord task =
          claimed(ID, NODE_A, TakeoverPolicy.RESUME).withJournal(JSON.createArrayNode().add(1));
      store.create(task);

      runner.start(task, (claimedTask, ctx) -> RESULT);
      threads.joinAll();

      assertThat(stored().phase().state()).isEqualTo(TaskState.FAILED);
      assertThat(stored().phase().outcome()).isEqualTo(error(-32603, INTERNAL_ERROR));
      assertThat(warnings()).hasSize(1);
    }
  }

  @Nested
  class Running_cap {

    private final TaskRunner full = capped(1);
    private final Blocking filling = new Blocking();

    /** Fills the one slot of {@link #full} with a blocking execution of {@link #OTHER}. */
    private void fill() throws InterruptedException {
      TaskRecord task = claimed(OTHER, NODE_A, TakeoverPolicy.RESUME);
      store.create(task);
      full.start(task, filling);
      filling.started.await();
    }

    @AfterEach
    void close_full() {
      filling.release.countDown();
      full.close();
    }

    @Test
    void a_handoff_at_the_cap_creates_the_task_with_no_lease_and_runs_nothing()
        throws InterruptedException {
      fill();
      AtomicBoolean ran = new AtomicBoolean();

      TaskRecord handedOff =
          full.handOff(
              unleased(ID),
              (task, ctx) -> {
                ran.set(true);
                return RESULT;
              });

      assertThat(handedOff.phase().state()).isEqualTo(TaskState.WORKING);
      assertThat(stored().phase().state()).isEqualTo(TaskState.WORKING);
      assertThat(stored().lease()).isNull();
      assertThat(full.isRunning(ID)).isFalse();
      assertThat(threads.threads()).hasSize(1);
      assertThat(ran).isFalse();
    }

    @Test
    void a_handoff_with_room_runs_the_task_under_a_live_lease() throws InterruptedException {
      TaskRecord handedOff = full.handOff(unleased(ID), (task, ctx) -> RESULT);
      assertThat(handedOff.lease().expired(clock.instant())).isFalse();
      threads.joinAll();

      assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
    }

    @Test
    void a_takeover_at_the_cap_leaves_the_task_alone() throws InterruptedException {
      fill();
      TaskRecord abandoned = claimed(ID, NODE_B, TakeoverPolicy.RESUME);
      store.create(abandoned);
      clock.advance(LEASE);

      assertThat(full.takeOverIfAbandoned(stored(), tool -> (t, ctx) -> RESULT)).isEmpty();
      assertThat(stored().lease()).isEqualTo(abandoned.lease());
      assertThat(threads.threads()).hasSize(1);
    }

    @Test
    void a_resume_at_the_cap_stores_the_answer_and_runs_nothing() throws InterruptedException {
      AtomicInteger stepTwoRuns = new AtomicInteger();
      TaskRecord task = claimed(ID, NODE_A, TakeoverPolicy.RESUME);
      store.create(task);
      full.start(task, parkAfterOneStep(stepTwoRuns));
      threads.joinAll();
      fill();

      Optional<TaskRecord> resumed =
          full.resume(stored(), TaskFixtures.ALICE, ANSWER, tool -> parkAfterOneStep(stepTwoRuns));

      assertThat(resumed).isPresent();
      assertThat(stored().phase().state()).isEqualTo(TaskState.WORKING);
      assertThat(stored().input().inputResponses()).isEqualTo(ANSWER);
      assertThat(stored().lease()).isNull();
      assertThat(full.isRunning(ID)).isFalse();
      assertThat(stepTwoRuns).hasValue(0);

      filling.release.countDown();
      threads.joinAll();
      Optional<TaskRecord> takenOver =
          full.takeOverIfAbandoned(stored(), tool -> parkAfterOneStep(stepTwoRuns));
      threads.joinAll();

      assertThat(takenOver).isPresent();
      assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(stepTwoRuns).hasValue(1);
    }

    /** Parks a FAIL-policy task for input, then resumes it on the full node. */
    private void resumeFailPolicyTaskAtTheCap(AtomicInteger stepTwoRuns)
        throws InterruptedException {
      TaskRecord task = claimed(ID, NODE_A, TakeoverPolicy.FAIL);
      store.create(task);
      full.start(task, parkAfterOneStep(stepTwoRuns));
      threads.joinAll();
      fill();
      assertThat(
              full.resume(
                  stored(), TaskFixtures.ALICE, ANSWER, tool -> parkAfterOneStep(stepTwoRuns)))
          .isPresent();
    }

    @Test
    void a_fail_policy_handoff_at_the_cap_is_not_failed_by_the_next_get()
        throws InterruptedException {
      fill();
      full.handOff(unleased(ID, TakeoverPolicy.FAIL), (task, ctx) -> RESULT);
      clock.advance(LEASE);

      assertThat(full.takeOverIfAbandoned(stored(), tool -> (t, ctx) -> RESULT)).isEmpty();

      assertThat(stored().phase().state()).isEqualTo(TaskState.WORKING);
      assertThat(stored().lease()).isNull();
    }

    @Test
    void a_fail_policy_resume_at_the_cap_is_not_failed_by_the_next_get()
        throws InterruptedException {
      AtomicInteger stepTwoRuns = new AtomicInteger();
      resumeFailPolicyTaskAtTheCap(stepTwoRuns);
      clock.advance(LEASE);

      assertThat(full.takeOverIfAbandoned(stored(), tool -> parkAfterOneStep(stepTwoRuns)))
          .isEmpty();

      assertThat(stored().phase().state()).isEqualTo(TaskState.WORKING);
      assertThat(stored().input().inputResponses()).isEqualTo(ANSWER);
      assertThat(stepTwoRuns).hasValue(0);
    }

    @Test
    void a_parked_fail_policy_task_is_claimed_and_runs_once_a_slot_frees()
        throws InterruptedException {
      fill();
      full.handOff(unleased(ID, TakeoverPolicy.FAIL), (task, ctx) -> RESULT);
      filling.release.countDown();
      threads.joinAll();

      Optional<TaskRecord> takenOver =
          full.takeOverIfAbandoned(stored(), tool -> (t, ctx) -> RESULT);
      threads.joinAll();

      assertThat(takenOver).isPresent();
      assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
    }

    @Test
    void a_parked_fail_policy_resume_is_claimed_by_another_node_and_replays_the_answer()
        throws InterruptedException {
      AtomicInteger stepTwoRuns = new AtomicInteger();
      resumeFailPolicyTaskAtTheCap(stepTwoRuns);
      TaskRunner nodeB = runner(NODE_B, 1_048_576);

      Optional<TaskRecord> takenOver =
          nodeB.takeOverIfAbandoned(stored(), tool -> parkAfterOneStep(stepTwoRuns));
      filling.release.countDown();
      threads.joinAll();
      nodeB.close();

      assertThat(takenOver).isPresent();
      assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(stepTwoRuns).hasValue(1);
    }

    @Test
    void an_expired_lease_still_fails_a_fail_policy_task_on_a_full_node()
        throws InterruptedException {
      fill();
      store.create(claimed(ID, NODE_B, TakeoverPolicy.FAIL));
      clock.advance(LEASE);

      assertThat(full.takeOverIfAbandoned(stored(), tool -> (t, ctx) -> RESULT)).isPresent();
      // The failure took no slot and freed none: the node is still full.
      TaskRecord parked = full.handOff(unleased("task-3"), (t, ctx) -> RESULT);

      assertThat(stored().phase().state()).isEqualTo(TaskState.FAILED);
      assertThat(stored().phase().statusMessage()).isEqualTo("Task execution was lost");
      assertThat(stored().lease()).isNull();
      assertThat(parked.lease()).isNull();
      assertThat(threads.threads()).hasSize(1);
    }

    /** A handoff after {@code taking} finds a free slot: the new task runs under a live lease. */
    private void assertTheSlotIsFree() throws InterruptedException {
      TaskRecord next = full.handOff(unleased("task-3"), (task, ctx) -> RESULT);
      threads.joinAll();

      assertThat(next.lease()).isNotNull();
      assertThat(store.get("task-3").orElseThrow().phase().state()).isEqualTo(TaskState.COMPLETED);
    }

    @Test
    void a_gone_tool_takes_no_slot() throws InterruptedException {
      store.create(claimed(ID, NODE_B, TakeoverPolicy.RESUME));
      clock.advance(LEASE);
      TaskRecord abandoned = stored();

      assertThat(full.takeOverIfAbandoned(abandoned, tool -> null)).isEmpty();
      assertThat(stored()).isEqualTo(abandoned);

      assertTheSlotIsFree();
    }

    @Test
    void a_lost_claim_race_frees_its_slot() throws InterruptedException {
      TaskRecord abandoned = claimed(ID, NODE_B, TakeoverPolicy.RESUME);
      store.create(abandoned);
      clock.advance(LEASE);
      store.ignoreMutations(true);

      assertThat(full.takeOverIfAbandoned(stored(), tool -> (t, ctx) -> RESULT)).isEmpty();
      store.ignoreMutations(false);

      assertTheSlotIsFree();
    }

    @Test
    void a_resume_that_does_not_apply_frees_its_slot() throws InterruptedException {
      TaskRecord task = claimed(ID, NODE_A, TakeoverPolicy.RESUME);
      store.create(task);
      full.start(task, parkAfterOneStep());
      threads.joinAll();

      assertThat(full.resume(stored(), "mallory", ANSWER, tool -> parkAfterOneStep())).isEmpty();

      assertTheSlotIsFree();
    }

    @Test
    void a_finished_execution_frees_its_slot() throws InterruptedException {
      full.handOff(unleased(ID), (task, ctx) -> RESULT);
      threads.joinAll();

      TaskRecord second = full.handOff(unleased(OTHER), (task, ctx) -> RESULT);
      threads.joinAll();

      assertThat(second.lease().expired(clock.instant())).isFalse();
      assertThat(store.get(OTHER).orElseThrow().phase().state()).isEqualTo(TaskState.COMPLETED);
    }
  }

  @Nested
  class Orphans {

    @Test
    void a_thread_that_fails_to_start_leaves_the_task_free_to_start_again()
        throws InterruptedException {
      AtomicBoolean firstMade = new AtomicBoolean();
      // The first thread it makes has already run and ended, so starting it throws.
      ThreadFactory spent =
          body -> {
            if (firstMade.compareAndSet(false, true)) {
              Thread ended = Thread.ofVirtual().start(() -> {});
              awaitEnd(ended);
              return ended;
            }
            return threads.newThread(body);
          };
      TaskRunner failing =
          new TaskRunner(store, settings(NODE_A, 1_048_576), SERVICES, clock, spent, heartbeat);
      TaskRecord task = claimed(ID, NODE_A, TakeoverPolicy.RESUME);
      store.create(task);
      TaskWork work = (t, ctx) -> RESULT;

      assertThatThrownBy(() -> failing.start(task, work))
          .isInstanceOf(IllegalThreadStateException.class);
      assertThat(failing.isRunning(ID)).isFalse();
      failing.start(task, work);
      threads.joinAll();
      failing.close();

      assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
    }

    @Test
    void a_start_failure_after_create_settles_the_task_failed() {
      store.beforeCreate(id -> runner.close());

      TaskRecord handedOff = runner.handOff(unleased(ID), (task, ctx) -> RESULT);

      assertThat(handedOff.phase().state()).isEqualTo(TaskState.FAILED);
      assertThat(stored().phase().state()).isEqualTo(TaskState.FAILED);
      assertThat(stored().phase().outcome()).isEqualTo(error(-32603, INTERNAL_ERROR));
      assertThat(stored().lease()).isNull();
      assertThat(warnings()).hasSize(1);
      assertThat(warnings().getFirst().getFormattedMessage()).contains(ID);
    }
  }

  @Nested
  class Resilient_heartbeat {

    /** Renews over two ticks; the store throws what {@code failure} throws on the first. */
    private void renewAfterFailingOnce(Runnable failure) throws InterruptedException {
      Blocking work = new Blocking();
      startTask(runner, work);
      work.started.await();
      AtomicBoolean thrown = new AtomicBoolean();
      store.beforeUpdate(id -> {
        if (thrown.compareAndSet(false, true)) {
          failure.run();
        }
      });

      clock.advance(HEARTBEAT);
      heartbeat.beat();
      clock.advance(HEARTBEAT);
      heartbeat.beat();

      assertThat(thrown).isTrue();
      Instant renewedTo = T0.plus(HEARTBEAT.multipliedBy(2)).plus(LEASE);
      assertThat(stored().lease().expiresAt()).isEqualTo(renewedTo);
      assertThat(work.interrupted).isFalse();
      work.release.countDown();
    }

    @Test
    void a_renewal_that_throws_does_not_stop_the_heartbeat() throws InterruptedException {
      renewAfterFailingOnce(() -> {
        throw new IllegalStateException(STORE_DOWN);
      });

      assertThat(warnings())
          .singleElement()
          .extracting(ILoggingEvent::getFormattedMessage)
          .asString()
          .contains("the next heartbeat tries again");
    }

    @Test
    void an_error_in_a_tick_does_not_stop_the_heartbeat() throws InterruptedException {
      renewAfterFailingOnce(() -> {
        throw new Boom(STORE_DOWN);
      });

      assertThat(heartbeat.delaysNanos()).hasSize(3);
      assertThat(warnings()).hasSize(1);
      assertThat(warnings().getFirst().getThrowableProxy().getClassName())
          .isEqualTo(Boom.class.getName());
      assertThat(warnings().getFirst().getThrowableProxy().getMessage()).isEqualTo(STORE_DOWN);
    }

    @Test
    void a_renewal_that_threw_but_landed_is_adopted_by_read_back() throws InterruptedException {
      AtomicBoolean thrown = new AtomicBoolean();
      // The renewal reaches the store, then its reply is lost, as a client timeout would.
      store.afterRenewal(() -> {
        if (thrown.compareAndSet(false, true)) {
          throw new IllegalStateException(STORE_DOWN);
        }
      });
      CountDownLatch started = new CountDownLatch(1);
      CountDownLatch renewed = new CountDownLatch(1);
      startTask(
          runner,
          (task, ctx) -> {
            started.countDown();
            awaitQuietly(renewed);
            ctx.step("one", String.class, () -> "a");
            return RESULT;
          });
      started.await();

      clock.advance(HEARTBEAT);
      heartbeat.beat();
      Lease adopted = stored().lease();
      renewed.countDown();
      threads.joinAll();

      assertThat(thrown).isTrue();
      assertThat(adopted).isEqualTo(new Lease(NODE_A, T0.plus(HEARTBEAT).plus(LEASE), TOKEN));
      // The journal write is made once, under the adopted lease, and applies.
      assertThat(store.attempts(Write.RECORD_JOURNAL)).isOne();
      assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(stored().journal()).hasSize(1);
      assertThat(warnings()).isEmpty();
    }

    @Test
    void a_renewal_that_threw_and_did_not_land_keeps_the_old_lease() throws InterruptedException {
      Blocking work = new Blocking();
      startTask(runner, work);
      work.started.await();
      AtomicBoolean thrown = new AtomicBoolean();
      store.beforeUpdate(id -> {
        if (thrown.compareAndSet(false, true)) {
          throw new IllegalStateException(STORE_DOWN);
        }
      });

      clock.advance(HEARTBEAT);
      heartbeat.beat();

      assertThat(thrown).isTrue();
      assertThat(stored().lease()).isEqualTo(new Lease(NODE_A, T0.plus(LEASE), TOKEN));
      assertThat(warnings())
          .singleElement()
          .extracting(ILoggingEvent::getFormattedMessage)
          .asString()
          .contains(ID);
      assertThat(work.interrupted).isFalse();

      // The next heartbeat renews from the old lease.
      clock.advance(HEARTBEAT);
      heartbeat.beat();

      assertThat(stored().lease())
          .isEqualTo(new Lease(NODE_A, T0.plus(HEARTBEAT.multipliedBy(2)).plus(LEASE), TOKEN));
      work.release.countDown();
      threads.joinAll();
      assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
    }

    @Test
    void a_renewal_whose_read_back_throws_stops_the_execution() throws InterruptedException {
      Blocking work = new Blocking();
      startTask(runner, work);
      work.started.await();
      AtomicBoolean thrown = new AtomicBoolean();
      store.beforeUpdate(id -> {
        if (thrown.compareAndSet(false, true)) {
          throw new IllegalStateException(STORE_DOWN);
        }
      });
      store.failNextReads(1);

      clock.advance(HEARTBEAT);
      heartbeat.beat();
      threads.joinAll();

      assertThat(work.interrupted).isTrue();
      assertThat(runner.isRunning(ID)).isFalse();
      assertThat(store.attempts(Write.SETTLE)).isZero();
      assertThat(stored().phase().state()).isEqualTo(TaskState.WORKING);
      assertThat(stored().lease()).isEqualTo(new Lease(NODE_A, T0.plus(LEASE), TOKEN));
      assertThat(warnings())
          .singleElement()
          .extracting(TaskRunnerTest::rendered)
          .asString()
          .contains("Renewing the lease of task " + TaskIds.shortId(ID))
          .contains("could not be confirmed, so it stops on node " + NODE_A)
          .doesNotContain("tries again")
          .contains(STORE_DOWN);
    }

    @Test
    void a_write_never_races_a_renewal() throws InterruptedException {
      CountDownLatch renewalInStore = new CountDownLatch(1);
      CountDownLatch finishRenewal = new CountDownLatch(1);
      CountDownLatch go = new CountDownLatch(1);
      CountDownLatch writing = new CountDownLatch(1);
      AtomicReference<Thread> worker = new AtomicReference<>();
      startTask(
          runner,
          (task, ctx) -> {
            worker.set(Thread.currentThread());
            awaitQuietly(go);
            writing.countDown();
            ctx.step("one", String.class, () -> "a");
            return RESULT;
          });
      Thread beater = Thread.ofPlatform().unstarted(heartbeat::beat);
      // The renewal stalls in the store until the test lets it finish.
      store.beforeUpdate(id -> {
        if (Thread.currentThread() == beater) {
          renewalInStore.countDown();
          awaitQuietly(finishRenewal);
        }
      });
      clock.advance(HEARTBEAT);
      beater.start();
      renewalInStore.await();

      go.countDown();
      writing.await();
      awaitWaiting(worker.get());

      // The journal write waits for the renewal rather than race it under the lease it replaces.
      assertThat(store.attempts(Write.RECORD_JOURNAL)).isZero();
      finishRenewal.countDown();
      beater.join();
      threads.joinAll();

      assertThat(store.attempts(Write.RECORD_JOURNAL)).isOne();
      assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(stored().journal()).hasSize(1);
      assertThat(warnings()).isEmpty();
    }

    static List<Lease> anotherLease() {
      Instant later = T0.plus(LEASE.multipliedBy(2));
      return List.of(
          new Lease(NODE_B, later, TaskIds.newId()), new Lease(NODE_A, later, "token-2"));
    }

    @ParameterizedTest
    @MethodSource("anotherLease")
    void a_renewal_that_threw_while_another_lease_was_stored_stops_the_execution(Lease other)
        throws InterruptedException {
      Blocking work = new Blocking();
      startTask(runner, work);
      work.started.await();
      AtomicBoolean thrown = new AtomicBoolean();
      // Another lease is stored before the renewal reaches the store, which then throws.
      store.beforeUpdate(id -> {
        if (thrown.compareAndSet(false, true)) {
          store.moveLease(ID, other);
          throw new IllegalStateException(STORE_DOWN);
        }
      });

      clock.advance(HEARTBEAT);
      heartbeat.beat();
      threads.joinAll();

      assertThat(thrown).isTrue();
      assertThat(work.interrupted).isTrue();
      assertThat(runner.isRunning(ID)).isFalse();
      assertThat(store.attempts(Write.SETTLE)).isZero();
      assertThat(stored().phase().state()).isEqualTo(TaskState.WORKING);
      assertThat(stored().lease()).isEqualTo(other);
    }

    /**
     * Starts the task whose journal write stalls in the store until {@code release}, and {@code
     * OTHER}, which blocks; returns once the write is stalled. The stalled task's work waits for
     * {@code finish} once its step is recorded.
     */
    private Blocking stallOneWrite(
        CountDownLatch release, CountDownLatch stepped, CountDownLatch finish)
        throws InterruptedException {
      CountDownLatch stalled = new CountDownLatch(1);
      AtomicReference<Thread> writer = new AtomicReference<>();
      store.beforeUpdate(id -> {
        if (Thread.currentThread() == writer.get()) {
          stalled.countDown();
          awaitQuietly(release);
        }
      });
      startTask(
          runner,
          (task, ctx) -> {
            writer.set(Thread.currentThread());
            ctx.step("one", String.class, () -> "a");
            writer.set(null);
            stepped.countDown();
            awaitQuietly(finish);
            return RESULT;
          });
      Blocking other = new Blocking();
      TaskRecord otherTask = claimed(OTHER, NODE_A, TakeoverPolicy.RESUME);
      store.create(otherTask);
      runner.start(otherTask, other);
      other.started.await();
      stalled.await();
      return other;
    }

    @Test
    void a_write_stalled_in_the_store_does_not_hold_back_another_executions_renewal()
        throws InterruptedException {
      CountDownLatch release = new CountDownLatch(1);
      CountDownLatch finish = new CountDownLatch(1);
      Blocking other = stallOneWrite(release, new CountDownLatch(1), finish);
      try {
        clock.advance(HEARTBEAT);
        Thread beater = Thread.ofPlatform().start(heartbeat::beat);
        boolean beatEnded = beater.join(Duration.ofSeconds(5));
        Lease otherLease = store.get(OTHER).orElseThrow().lease();

        assertThat(beatEnded).isTrue();
        assertThat(otherLease.expiresAt()).isEqualTo(T0.plus(HEARTBEAT).plus(LEASE));
        // The busy execution's renewal is owed: its lease is left as it was while the write stalls.
        assertThat(stored().lease().expiresAt()).isEqualTo(T0.plus(LEASE));
      } finally {
        release.countDown();
        finish.countDown();
        other.release.countDown();
      }
    }

    @Test
    void a_task_whose_writes_hold_the_lock_on_every_tick_keeps_its_lease()
        throws InterruptedException {
      int steps = 10;
      AtomicReference<Thread> worker = new AtomicReference<>();
      AtomicInteger ticked = new AtomicInteger();
      // Every tick lands while a journal write of the task holds its lock: once per journal write,
      // not again for the renewal that write then makes.
      store.beforeUpdate(id -> {
        int writes = store.attempts(Write.RECORD_JOURNAL);
        if (Thread.currentThread() == worker.get() && ticked.getAndSet(writes) < writes) {
          clock.advance(HEARTBEAT);
          Thread beater = Thread.ofPlatform().start(heartbeat::beat);
          joinQuietly(beater);
        }
      });
      List<Lease> leases = new CopyOnWriteArrayList<>();
      List<Instant> times = new CopyOnWriteArrayList<>();
      startTask(
          runner,
          (task, ctx) -> {
            worker.set(Thread.currentThread());
            for (int i = 0; i < steps; i++) {
              ctx.step("step-" + i, String.class, () -> "a");
              leases.add(stored().lease());
              times.add(clock.instant());
            }
            worker.set(null);
            return RESULT;
          });
      threads.joinAll();

      // Ten ticks, more than three lease lengths, and the lease never lapsed.
      assertThat(times.getLast()).isAfter(T0.plus(LEASE.multipliedBy(3)));
      for (int i = 0; i < steps; i++) {
        assertThat(leases.get(i).expiresAt()).isEqualTo(times.get(i).plus(LEASE));
      }
      assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(stored().journal()).hasSize(steps);
      assertThat(warnings()).isEmpty();
    }

    /**
     * Starts a task of one step whose journal write has a tick land on it, so the renewal is owed;
     * {@code onRenewal} runs on the worker's thread as the owed renewal reaches the store.
     */
    private void oweOneRenewal(Runnable onRenewal) throws InterruptedException {
      AtomicReference<Thread> worker = new AtomicReference<>();
      AtomicBoolean ticked = new AtomicBoolean();
      store.beforeUpdate(id -> {
        if (Thread.currentThread() != worker.get()) {
          return;
        }
        if (ticked.compareAndSet(false, true)) {
          clock.advance(HEARTBEAT);
          joinQuietly(Thread.ofPlatform().start(heartbeat::beat));
        } else if (store.attempts(Write.SETTLE) == 0) {
          onRenewal.run();
        }
      });
      startTask(
          runner,
          (task, ctx) -> {
            worker.set(Thread.currentThread());
            ctx.step("one", String.class, () -> "a");
            return RESULT;
          });
      threads.joinAll();
    }

    @Test
    void an_owed_renewal_that_finds_another_lease_stops_the_execution()
        throws InterruptedException {
      Lease other = new Lease(NODE_B, T0.plus(LEASE.multipliedBy(2)), TaskIds.newId());

      oweOneRenewal(() -> store.moveLease(ID, other));

      assertThat(runner.isRunning(ID)).isFalse();
      assertThat(store.attempts(Write.SETTLE)).isZero();
      assertThat(stored().phase().state()).isEqualTo(TaskState.WORKING);
      assertThat(stored().lease()).isEqualTo(other);
      assertThat(stored().journal()).hasSize(1);
    }

    @Test
    void an_owed_renewal_that_threw_but_landed_is_adopted_by_read_back()
        throws InterruptedException {
      AtomicBoolean thrown = new AtomicBoolean();
      List<Lease> settledUnder = new CopyOnWriteArrayList<>();
      store.afterRenewal(() -> {
        if (thrown.compareAndSet(false, true)) {
          throw new IllegalStateException(STORE_DOWN);
        }
      });

      oweOneRenewal(() -> {});
      settledUnder.addAll(store.settleLeases());

      assertThat(thrown).isTrue();
      assertThat(settledUnder)
          .containsExactly(new Lease(NODE_A, T0.plus(HEARTBEAT).plus(LEASE), TOKEN));
      assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(warnings()).isEmpty();
    }

    @Test
    void an_owed_renewal_that_fails_is_logged_and_the_write_stands() throws InterruptedException {
      oweOneRenewal(() -> {
        throw new IllegalStateException(STORE_DOWN);
      });

      assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(stored().journal()).hasSize(1);
      assertThat(warnings())
          .singleElement()
          .extracting(TaskRunnerTest::rendered)
          .asString()
          .contains("Renewing the lease of task " + TaskIds.shortId(ID))
          .contains(STORE_DOWN);
    }

    @Test
    void a_busy_execution_is_renewed_by_its_write_once_the_write_returns_and_on_later_ticks()
        throws InterruptedException {
      CountDownLatch release = new CountDownLatch(1);
      CountDownLatch stepped = new CountDownLatch(1);
      CountDownLatch finish = new CountDownLatch(1);
      Blocking other = stallOneWrite(release, stepped, finish);
      try {
        clock.advance(HEARTBEAT);
        Thread beater = Thread.ofPlatform().start(heartbeat::beat);
        assertThat(beater.join(Duration.ofSeconds(5))).isTrue();
        release.countDown();
        stepped.await();

        // The write's thread made the owed renewal before it released the lock.
        assertThat(stored().lease())
            .isEqualTo(new Lease(NODE_A, T0.plus(HEARTBEAT).plus(LEASE), TOKEN));

        clock.advance(HEARTBEAT);
        heartbeat.beat();

        assertThat(stored().lease())
            .isEqualTo(new Lease(NODE_A, T0.plus(HEARTBEAT.multipliedBy(2)).plus(LEASE), TOKEN));
        assertThat(stored().journal()).hasSize(1);
      } finally {
        release.countDown();
        finish.countDown();
        other.release.countDown();
      }
      threads.joinAll();
      assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
    }
  }

  @Nested
  class Status_throttle {

    @Test
    void progress_writes_at_most_once_per_interval() throws InterruptedException {
      startTask(
          runner,
          (task, ctx) -> {
            for (int i = 1; i <= 10; i++) {
              ctx.progress(Progress.of(i).withMessage("step " + i));
            }
            return RESULT;
          });
      threads.joinAll();

      assertThat(store.statusWrites()).isEqualTo(1);
      assertThat(stored().phase().statusMessage()).isEqualTo("step 1");
    }

    @Test
    void a_report_the_store_refused_does_not_hold_back_the_next() throws InterruptedException {
      startTask(
          runner,
          (task, ctx) -> {
            store.ignoreMutations(true);
            ctx.progress(Progress.of(1).withMessage("refused"));
            store.ignoreMutations(false);
            ctx.progress(Progress.of(2).withMessage("written"));
            return RESULT;
          });
      threads.joinAll();

      assertThat(store.statusWrites()).isEqualTo(2);
      assertThat(stored().phase().statusMessage()).isEqualTo("written");
    }

    @Test
    void a_failed_status_write_is_not_retried_before_the_interval() throws InterruptedException {
      store.failAlways(Write.REPORT_STATUS);
      startTask(
          runner,
          (task, ctx) -> {
            ctx.progress(Progress.of(1).withMessage("failed"));
            ctx.progress(Progress.of(2).withMessage("held back"));
            store.failNext(Write.REPORT_STATUS, 0);
            clock.advance(STATUS_INTERVAL);
            ctx.progress(Progress.of(3).withMessage("written"));
            return RESULT;
          });
      threads.joinAll();

      assertThat(store.attempts(Write.REPORT_STATUS)).isEqualTo(2);
      assertThat(stored().phase().statusMessage()).isEqualTo("written");
      assertThat(warnings()).hasSize(1);
    }

    @Test
    void a_report_after_the_interval_is_written() throws InterruptedException {
      List<String> seen = new CopyOnWriteArrayList<>();
      startTask(
          runner,
          (task, ctx) -> {
            ctx.progress(Progress.of(1).withMessage("first"));
            ctx.progress(Progress.of(2).withMessage("dropped"));
            clock.advance(STATUS_INTERVAL);
            ctx.progress(Progress.of(3).withMessage("second"));
            seen.add(stored().phase().statusMessage());
            return RESULT;
          });
      threads.joinAll();

      assertThat(store.statusWrites()).isEqualTo(2);
      assertThat(seen).containsExactly("second");
    }
  }

  @Nested
  class Failed_status {

    @Test
    void a_failed_task_carries_its_error_message_as_status() throws InterruptedException {
      startTask(
          runner,
          (task, ctx) -> {
            ctx.progress(Progress.of(1).withMessage("halfway"));
            return parkAfterOneStep().run(task, ctx);
          });
      threads.joinAll();

      runner.resume(
          stored(),
          TaskFixtures.ALICE,
          object("{\"name\":{\"action\":\"maybe\"}}"),
          tool ->
              (task, ctx) -> {
                ctx.progress(Progress.of(1).withMessage("halfway"));
                ctx.step("one", String.class, () -> "a");
                ctx.elicit("name", "Your name?", Name.class).orElseThrow();
                return RESULT;
              });
      threads.joinAll();

      assertThat(stored().phase().state()).isEqualTo(TaskState.FAILED);
      assertThat(stored().phase().outcome())
          .isEqualTo(error(-32602, "Invalid input response 'name'"));
      assertThat(stored().phase().statusMessage()).isEqualTo("Invalid input response 'name'");
    }
  }

  @Nested
  class Identity_of_a_task {

    private final AtomicReference<ClewIdentity> seen = new AtomicReference<>();

    /** Stores a task with the given owner and attributes, then runs it as read from the store. */
    private void runOwned(String owner, ObjectNode attributes) throws InterruptedException {
      TaskRecord base = claimed(ID, NODE_A, TakeoverPolicy.RESUME);
      TaskRequest request = base.request().toBuilder().owner(owner).attributes(attributes).build();
      store.create(base.withRequest(request));
      runner.start(
          stored(),
          (task, ctx) -> {
            seen.set(ctx.identity());
            return RESULT;
          });
      threads.joinAll();
    }

    private void runAs(ClewIdentity caller) throws InterruptedException {
      runOwned(caller.key(), TaskIdentity.attributes(caller, JSON));
    }

    private void assertFailedUnrun(String message) {
      assertThat(stored().phase().state()).isEqualTo(TaskState.FAILED);
      assertThat(stored().phase().outcome()).isEqualTo(error(-32603, INTERNAL_ERROR));
      assertThat(seen).hasNullValue();
      assertThat(warnings()).hasSize(1);
      assertThat(warnings().getFirst().getThrowableProxy().getMessage()).isEqualTo(message);
    }

    @Test
    void a_task_sees_the_callers_issuer_and_claims() throws InterruptedException {
      ClewIdentity caller =
          new ClewIdentity(
              "https://kc/realms/a",
              "u\"1\",[x]",
              Map.of("email", "u@x", "level", 3L, "admin", true, "groups", List.of("a", "b")));

      runAs(caller);

      assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(seen.get()).isEqualTo(caller);
      assertThat(seen.get().claims()).isEqualTo(caller.claims());
    }

    @Test
    void a_node_that_takes_over_the_task_sees_the_creators_issuer_and_claims()
        throws InterruptedException {
      ClewIdentity creator =
          new ClewIdentity(
              "https://kc/realms/a",
              "alice",
              Map.of("tenant", 5_000_000_000L, "level", 3L, "score", 0.5, "groups", List.of("a")));
      SerializingTaskStore durable = new SerializingTaskStore();
      TaskRecord base = claimed(ID, NODE_A, TakeoverPolicy.RESUME);
      TaskRequest request =
          base.request().toBuilder()
              .owner(creator.key())
              .attributes(TaskIdentity.attributes(creator, JSON))
              .build();
      durable.create(base.withRequest(request));
      clock.advance(LEASE);
      TaskRunner nodeB =
          new TaskRunner(durable, settings(NODE_B, 1_048_576), SERVICES, clock, threads, heartbeat);

      Optional<TaskRecord> taken =
          nodeB.takeOverIfAbandoned(
              durable.get(ID).orElseThrow(),
              tool ->
                  (task, ctx) -> {
                    seen.set(ctx.identity());
                    return RESULT;
                  });
      threads.joinAll();
      nodeB.close();

      assertThat(taken).isPresent();
      assertThat(durable.get(ID).orElseThrow().phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(seen.get()).isEqualTo(creator);
      assertThat(seen.get().claims()).isEqualTo(creator.claims());
    }

    @Test
    void an_anonymous_task_runs_anonymously() throws InterruptedException {
      runAs(ClewIdentity.ANONYMOUS);

      assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(seen.get()).isSameAs(ClewIdentity.ANONYMOUS);
    }

    @Test
    void a_rebuilt_identity_must_match_the_stored_owner() throws InterruptedException {
      ClewIdentity bob = new ClewIdentity(null, "bob", Map.of());

      runOwned(TaskFixtures.ALICE, TaskIdentity.attributes(bob, JSON));

      assertFailedUnrun("The task's identity does not match its owner");
    }

    @Test
    void malformed_identity_attributes_fail_the_task_without_running_it()
        throws InterruptedException {
      runOwned(TaskFixtures.ALICE, object("{\"identity\":{\"subject\":7}}"));

      assertFailedUnrun("The task's identity attributes are malformed");
    }
  }

  @Nested
  class Store_errors {

    private final Duration first = Duration.ofMillis(50);
    private final Duration second = Duration.ofMillis(200);

    @Test
    void a_journal_write_that_throws_once_is_retried() throws InterruptedException {
      store.failNext(Write.RECORD_JOURNAL, 1);
      AtomicInteger stepRuns = new AtomicInteger();
      startTask(
          runner,
          (task, ctx) -> {
            ctx.step("one", Integer.class, stepRuns::incrementAndGet);
            return RESULT;
          });
      threads.joinAll();

      assertThat(stepRuns).hasValue(1);
      assertThat(store.attempts(Write.RECORD_JOURNAL)).isEqualTo(2);
      assertThat(sleeps).containsExactly(first);
      TaskRecord task = stored();
      assertThat(task.phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(task.phase().outcome()).isEqualTo(RESULT);
      assertThat(task.journal()).hasSize(1);
      assertThat(warnings()).isEmpty();
    }

    @Test
    void a_journal_write_that_keeps_failing_abandons_to_takeover() throws InterruptedException {
      store.failAlways(Write.RECORD_JOURNAL);
      AtomicInteger stepTwoRuns = new AtomicInteger();
      AtomicBoolean cancelSeen = new AtomicBoolean();
      startTask(
          runner,
          (task, ctx) -> {
            try {
              ctx.step("one", String.class, () -> "a");
            } catch (IllegalStateException _) {
              // The round latches the abandoned write.
            }
            cancelSeen.set(ctx.isCancelled());
            try {
              ctx.step("two", Integer.class, stepTwoRuns::incrementAndGet);
            } catch (IllegalStateException _) {
              // Still latched.
            }
            return RESULT;
          });
      threads.joinAll();
      store.failNext(Write.RECORD_JOURNAL, 0);

      assertThat(store.attempts(Write.RECORD_JOURNAL)).isEqualTo(3);
      assertThat(sleeps).containsExactly(first, second);
      assertThat(stepTwoRuns).hasValue(0);
      assertThat(cancelSeen).isTrue();
      assertThat(store.attempts(Write.SETTLE)).isZero();
      assertThat(runner.isRunning(ID)).isFalse();
      TaskRecord task = stored();
      assertThat(task.phase().state()).isEqualTo(TaskState.WORKING);
      assertThat(task.journal()).isEmpty();
      assertThat(task.lease()).isEqualTo(new Lease(NODE_A, T0.plus(LEASE), TOKEN));
      assertThat(warnings()).hasSize(1);
      assertThat(warnings().getFirst().getFormattedMessage()).contains(ID);
      assertThat(warnings().getFirst().getThrowableProxy().getMessage())
          .isEqualTo(HookedStore.STORE_DOWN);

      // Once the lease lapses, a read takes the task over and replays it.
      clock.advance(LEASE);
      Optional<TaskRecord> taken = runner.takeOverIfAbandoned(stored(), tool -> (t, ctx) -> RESULT);
      threads.joinAll();

      assertThat(taken).isPresent();
      assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(stored().phase().outcome()).isEqualTo(RESULT);
    }

    @Test
    void a_status_write_that_throws_is_logged_and_ignored() throws InterruptedException {
      store.failNext(Write.REPORT_STATUS, 1);
      startTask(
          runner,
          (task, ctx) -> {
            ctx.progress(Progress.of(1).withMessage("lost"));
            clock.advance(STATUS_INTERVAL);
            ctx.progress(Progress.of(2).withMessage("written"));
            return RESULT;
          });
      threads.joinAll();

      TaskRecord task = stored();
      assertThat(task.phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(task.phase().outcome()).isEqualTo(RESULT);
      assertThat(task.phase().statusMessage()).isEqualTo("written");
      assertThat(store.attempts(Write.REPORT_STATUS)).isEqualTo(2);
      assertThat(sleeps).isEmpty();
      assertThat(warnings()).hasSize(1);
      assertThat(warnings().getFirst().getFormattedMessage()).contains(ID);
      assertThat(warnings().getFirst().getThrowableProxy().getMessage())
          .isEqualTo(HookedStore.STORE_DOWN);
    }

    @Test
    void a_settle_that_throws_once_is_retried() throws InterruptedException {
      store.failNext(Write.SETTLE, 1);
      startTask(runner, (task, ctx) -> RESULT);
      threads.joinAll();

      assertThat(store.attempts(Write.SETTLE)).isEqualTo(2);
      assertThat(sleeps).containsExactly(first);
      TaskRecord task = stored();
      assertThat(task.phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(task.phase().outcome()).isEqualTo(RESULT);
      assertThat(task.lease()).isNull();
      assertThat(warnings()).isEmpty();
    }

    @Test
    void a_settle_that_keeps_failing_leaves_the_task_for_takeover() throws InterruptedException {
      store.failAlways(Write.SETTLE);
      List<Optional<TaskRecord>> takeoversDuringRetry = new CopyOnWriteArrayList<>();
      TaskWork work = (task, ctx) -> RESULT;
      // A read while the settle is retried finds the lease live, so it fails nothing.
      onSleep.set(
          () -> takeoversDuringRetry.add(runner.takeOverIfAbandoned(stored(), tool -> work)));
      TaskRecord task = claimed(ID, NODE_A, TakeoverPolicy.FAIL);
      store.create(task);
      runner.start(task, work);
      threads.joinAll();
      onSleep.set(() -> {});

      assertThat(store.attempts(Write.SETTLE)).isEqualTo(3);
      assertThat(sleeps).containsExactly(first, second);
      assertThat(takeoversDuringRetry).hasSize(2).allMatch(Optional::isEmpty);
      assertThat(runner.isRunning(ID)).isFalse();
      assertThat(stored().phase().state()).isEqualTo(TaskState.WORKING);
      assertThat(stored().lease()).isEqualTo(new Lease(NODE_A, T0.plus(LEASE), TOKEN));
      assertThat(warnings()).hasSize(1);
      assertThat(warnings().getFirst().getFormattedMessage()).contains(ID);

      // Only once the lease lapses does a read take the task over, under its FAIL policy.
      store.failNext(Write.SETTLE, 0);
      clock.advance(LEASE);
      Optional<TaskRecord> taken = runner.takeOverIfAbandoned(stored(), tool -> work);

      assertThat(taken).isPresent();
      assertThat(stored().phase().state()).isEqualTo(TaskState.FAILED);
      assertThat(stored().phase().outcome()).isEqualTo(error(-32603, "Task execution was lost"));
    }

    @Test
    void a_retry_that_would_outlive_the_lease_gives_up_early() throws InterruptedException {
      store.failAlways(Write.SETTLE);
      // The first pause leaves the lease less than the second pause.
      onSleep.set(() -> clock.advance(LEASE.minus(Duration.ofMillis(100))));
      startTask(runner, (task, ctx) -> RESULT);
      threads.joinAll();
      onSleep.set(() -> {});
      store.failNext(Write.SETTLE, 0);

      assertThat(store.attempts(Write.SETTLE)).isEqualTo(2);
      assertThat(sleeps).containsExactly(first);
      assertThat(stored().phase().state()).isEqualTo(TaskState.WORKING);
      assertThat(warnings()).hasSize(1);
    }

    @Test
    void a_retry_stops_once_the_execution_is_stopped() throws InterruptedException {
      store.failAlways(Write.RECORD_JOURNAL);
      // The heartbeat finds the task cancelled during the first pause.
      onSleep.set(() -> {
        store.cancel(ID, TaskFixtures.ALICE, clock.instant());
        clock.advance(HEARTBEAT);
        heartbeat.beat();
      });
      startTask(
          runner,
          (task, ctx) -> {
            ctx.step("one", String.class, () -> "a");
            return RESULT;
          });
      threads.joinAll();
      onSleep.set(() -> {});
      store.failNext(Write.RECORD_JOURNAL, 0);

      assertThat(store.attempts(Write.RECORD_JOURNAL)).isEqualTo(1);
      assertThat(sleeps).containsExactly(first);
      assertThat(store.attempts(Write.SETTLE)).isZero();
      assertThat(stored().phase().state()).isEqualTo(TaskState.CANCELLED);
      assertThat(warnings()).isEmpty();
    }

    @Test
    void a_journal_write_that_applied_then_threw_is_sent_again_and_the_step_runs_once()
        throws InterruptedException {
      store.applyThenThrowNext(Write.RECORD_JOURNAL, 1);
      AtomicInteger stepRuns = new AtomicInteger();
      startTask(
          runner,
          (task, ctx) -> {
            ctx.step("one", Integer.class, stepRuns::incrementAndGet);
            return RESULT;
          });
      threads.joinAll();

      assertThat(stepRuns).hasValue(1);
      assertThat(store.attempts(Write.RECORD_JOURNAL)).isEqualTo(2);
      assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(stored().journal()).hasSize(1);
      assertThat(warnings()).isEmpty();
    }

    @Test
    void a_settle_that_applied_then_threw_keeps_its_outcome() throws InterruptedException {
      store.applyThenThrowNext(Write.SETTLE, 1);
      startTask(runner, (task, ctx) -> RESULT);
      threads.joinAll();

      assertThat(store.attempts(Write.SETTLE)).isEqualTo(2);
      assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(stored().phase().outcome()).isEqualTo(RESULT);
      assertThat(warnings()).isEmpty();
    }

    @Test
    void a_failing_settle_that_applied_then_threw_still_warns_once() throws InterruptedException {
      store.applyThenThrowNext(Write.SETTLE, 1);
      startTask(
          runner,
          (task, ctx) -> {
            throw new IllegalArgumentException("boom");
          });
      threads.joinAll();

      assertThat(store.attempts(Write.SETTLE)).isEqualTo(2);
      assertThat(stored().phase().state()).isEqualTo(TaskState.FAILED);
      assertThat(stored().phase().outcome()).isEqualTo(error(-32603, INTERNAL_ERROR));
      assertThat(warnings()).hasSize(1);
      assertThat(warnings().getFirst().getFormattedMessage())
          .contains(ID)
          .contains(IllegalArgumentException.class.getName());
    }

    @Test
    void a_failing_settle_refused_after_a_throw_because_of_a_cancel_leaves_the_task_cancelled()
        throws InterruptedException {
      store.failNext(Write.SETTLE, 1);
      onSleep.set(() -> store.cancel(ID, TaskFixtures.ALICE, clock.instant()));
      startTask(
          runner,
          (task, ctx) -> {
            throw new IllegalArgumentException("boom");
          });
      threads.joinAll();
      onSleep.set(() -> {});

      assertThat(store.attempts(Write.SETTLE)).isEqualTo(2);
      assertThat(stored().phase().state()).isEqualTo(TaskState.CANCELLED);
      // The failure's WARN is logged once, as the settle is built, whether or not it applies.
      assertThat(warnings())
          .singleElement()
          .extracting(ILoggingEvent::getFormattedMessage)
          .asString()
          .contains(IllegalArgumentException.class.getName());
    }

    @Test
    void an_await_input_that_throws_once_is_retried() throws InterruptedException {
      store.failNext(Write.AWAIT_INPUT, 1);
      startTask(runner, parkAfterOneStep());
      threads.joinAll();

      assertThat(store.attempts(Write.AWAIT_INPUT)).isEqualTo(2);
      assertThat(sleeps).containsExactly(first);
      assertThat(stored().phase().state()).isEqualTo(TaskState.INPUT_REQUIRED);
      assertThat(stored().input().pendingKey()).isEqualTo("name");
      assertThat(warnings()).isEmpty();
    }

    @Test
    void an_await_input_that_applied_then_threw_leaves_the_task_waiting()
        throws InterruptedException {
      store.applyThenThrowNext(Write.AWAIT_INPUT, 1);
      startTask(runner, parkAfterOneStep());
      threads.joinAll();

      assertThat(store.attempts(Write.AWAIT_INPUT)).isEqualTo(2);
      assertThat(stored().phase().state()).isEqualTo(TaskState.INPUT_REQUIRED);
      assertThat(stored().input().pendingKey()).isEqualTo("name");
      assertThat(warnings()).isEmpty();
    }

    @Test
    void a_claim_that_applied_then_threw_runs_the_task() throws InterruptedException {
      store.create(unleased(ID, TakeoverPolicy.FAIL));
      store.applyThenThrowNext(Write.CLAIM, 1);

      Optional<TaskRecord> taken = runner.takeOverIfAbandoned(stored(), tool -> (t, ctx) -> RESULT);
      threads.joinAll();

      assertThat(taken).isPresent();
      assertThat(taken.get().lease().owner()).isEqualTo(NODE_A);
      assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(stored().phase().outcome()).isEqualTo(RESULT);
    }

    @Test
    void a_resume_that_applied_then_threw_runs_the_task() throws InterruptedException {
      AtomicInteger stepTwoRuns = new AtomicInteger();
      startTask(runner, parkAfterOneStep(stepTwoRuns));
      threads.joinAll();
      store.applyThenThrowNext(Write.RESUME, 1);

      Optional<TaskRecord> resumed =
          runner.resume(
              stored(), TaskFixtures.ALICE, ANSWER, tool -> parkAfterOneStep(stepTwoRuns));
      threads.joinAll();

      assertThat(resumed).isPresent();
      assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(stepTwoRuns).hasValue(1);
    }

    @Test
    void a_claim_that_threw_before_applying_frees_its_slot_and_leaves_the_task()
        throws InterruptedException {
      TaskRunner single = capped(1);
      try {
        store.create(unleased(ID));
        store.failNext(Write.CLAIM, 1);
        TaskWork work = (t, ctx) -> RESULT;
        TaskRecord read = stored();

        assertThatThrownBy(() -> single.takeOverIfAbandoned(read, tool -> work))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage(HookedStore.STORE_DOWN);
        assertThat(stored().phase().state()).isEqualTo(TaskState.WORKING);
        assertThat(stored().lease()).isNull();
        assertThat(single.isRunning(ID)).isFalse();

        // The slot was freed, so the next read claims it.
        assertThat(single.takeOverIfAbandoned(stored(), tool -> work)).isPresent();
        threads.joinAll();
        assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
      } finally {
        single.close();
      }
    }

    @Test
    void a_resume_that_threw_before_applying_leaves_the_task_waiting() throws InterruptedException {
      startTask(runner, parkAfterOneStep());
      threads.joinAll();
      store.failNext(Write.RESUME, 1);

      TaskRecord waiting = stored();

      assertThatThrownBy(
              () -> runner.resume(waiting, TaskFixtures.ALICE, ANSWER, tool -> (t, ctx) -> RESULT))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage(HookedStore.STORE_DOWN);

      assertThat(stored().phase().state()).isEqualTo(TaskState.INPUT_REQUIRED);
      assertThat(runner.isRunning(ID)).isFalse();
    }

    @Test
    void each_failed_status_write_logs_one_warn() throws InterruptedException {
      store.failAlways(Write.REPORT_STATUS);
      startTask(
          runner,
          (task, ctx) -> {
            ctx.progress(Progress.of(1).withMessage("first failure"));
            clock.advance(STATUS_INTERVAL);
            ctx.progress(Progress.of(2).withMessage("second failure"));
            store.failNext(Write.REPORT_STATUS, 0);
            return RESULT;
          });
      threads.joinAll();

      assertThat(store.attempts(Write.REPORT_STATUS)).isEqualTo(2);
      assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(warnings())
          .hasSize(2)
          .allSatisfy(warning -> {
            assertThat(warning.getFormattedMessage()).contains(ID);
            assertThat(warning.getThrowableProxy().getMessage()).isEqualTo(STORE_DOWN);
          });
    }
  }

  @Nested
  class Attempts {

    private static final String EXHAUSTED = "Task exceeded its attempts";

    /** A task node B held, its lease expired, that was taken over {@code attempts} times. */
    private TaskRecord abandoned(int attempts) {
      TaskRecord task = claimed(ID, NODE_B, TakeoverPolicy.RESUME).withAttempts(attempts);
      store.create(task);
      clock.advance(LEASE);
      return stored();
    }

    /** Node B takes the task over from its expired lease, and is lost in turn. */
    private void takenOverAndLostByNodeB() {
      Instant now = clock.instant();
      assertThat(store.claim(ID, new Lease(NODE_B, now.plus(LEASE), TaskIds.newId()), now))
          .isPresent();
      clock.advance(LEASE);
    }

    @Test
    void a_claim_past_max_attempts_fails_the_task() {
      TaskRecord read = abandoned(MAX_ATTEMPTS - 1);
      AtomicBoolean ran = new AtomicBoolean();

      Optional<TaskRecord> after =
          runner.takeOverIfAbandoned(
              read,
              tool ->
                  (task, ctx) -> {
                    ran.set(true);
                    return RESULT;
                  });

      assertThat(after).map(task -> task.phase().state()).contains(TaskState.FAILED);
      TaskRecord failed = stored();
      assertThat(failed.phase().state()).isEqualTo(TaskState.FAILED);
      assertThat(failed.phase().outcome()).isEqualTo(error(-32603, EXHAUSTED));
      assertThat(failed.phase().statusMessage()).isEqualTo(EXHAUSTED);
      assertThat(failed.attempts()).isEqualTo(MAX_ATTEMPTS);
      assertThat(failed.lease()).isNull();
      assertThat(after).contains(failed);
      assertThat(ran).isFalse();
      assertThat(threads.threads()).isEmpty();
      assertThat(runner.isRunning(ID)).isFalse();
      assertThat(warnings())
          .singleElement()
          .extracting(TaskRunnerTest::rendered)
          .asString()
          .contains("Task " + TaskIds.shortId(ID) + " (tool 'job')")
          .contains("start 6, over clew.tasks.max-attempts (5)")
          .contains(EXHAUSTED);
    }

    @Test
    void the_limit_fails_the_task_at_the_takeover_after_its_last_allowed_start() {
      // The first start, on node B; then node B takes it over and is lost, four times.
      store.create(claimed(ID, NODE_B, TakeoverPolicy.RESUME));
      clock.advance(LEASE);
      for (int i = 1; i < MAX_ATTEMPTS; i++) {
        takenOverAndLostByNodeB();
      }
      assertThat(stored().attempts()).isEqualTo(MAX_ATTEMPTS - 1);

      runner.takeOverIfAbandoned(stored(), tool -> (task, ctx) -> RESULT);

      assertThat(stored().phase().state()).isEqualTo(TaskState.FAILED);
      assertThat(stored().attempts()).isEqualTo(MAX_ATTEMPTS);
    }

    @Test
    void the_last_allowed_attempt_runs() throws InterruptedException {
      TaskRecord read = abandoned(MAX_ATTEMPTS - 2);

      assertThat(runner.takeOverIfAbandoned(read, tool -> (task, ctx) -> RESULT)).isPresent();
      threads.joinAll();

      assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(stored().attempts()).isEqualTo(MAX_ATTEMPTS - 1);
      assertThat(warnings()).isEmpty();
    }

    @Test
    void the_slot_of_a_task_past_its_attempts_is_freed() throws InterruptedException {
      TaskRunner single = capped(1);
      try {
        TaskRecord read = abandoned(MAX_ATTEMPTS - 1);

        single.takeOverIfAbandoned(read, tool -> (task, ctx) -> RESULT);
        single.handOff(unleased(OTHER), (task, ctx) -> RESULT);
        threads.joinAll();

        assertThat(store.get(OTHER).orElseThrow().phase().state()).isEqualTo(TaskState.COMPLETED);
      } finally {
        single.close();
      }
    }

    @Test
    void a_handoff_counts_no_attempt() throws InterruptedException {
      runner.handOff(unleased(ID), (task, ctx) -> RESULT);
      threads.joinAll();

      assertThat(stored().attempts()).isZero();
    }

    @Test
    void a_parked_task_is_claimed_without_an_attempt() throws InterruptedException {
      TaskRunner full = capped(1);
      Blocking filling = new Blocking();
      try {
        TaskRecord other = claimed(OTHER, NODE_A, TakeoverPolicy.RESUME);
        store.create(other);
        full.start(other, filling);
        filling.started.await();

        full.handOff(unleased(ID), (task, ctx) -> RESULT);
        assertThat(stored().attempts()).isZero();

        runner.takeOverIfAbandoned(stored(), tool -> (task, ctx) -> RESULT);
        filling.release.countDown();
        threads.joinAll();
      } finally {
        filling.release.countDown();
        full.close();
      }
      assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(stored().attempts()).isZero();
    }

    @Test
    void a_task_with_no_lease_past_a_lowered_limit_still_runs() throws InterruptedException {
      store.create(unleased(ID).withAttempts(MAX_ATTEMPTS + 3));

      assertThat(runner.takeOverIfAbandoned(stored(), tool -> (task, ctx) -> RESULT)).isPresent();
      threads.joinAll();

      assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(stored().attempts()).isEqualTo(MAX_ATTEMPTS + 3);
      assertThat(warnings()).isEmpty();
    }

    @Test
    void a_released_task_counts_an_attempt_when_taken_over() throws InterruptedException {
      TaskRecord task = claimed(ID, NODE_A, TakeoverPolicy.RESUME).withAttempts(1);
      store.create(task);
      Blocking work = new Blocking();
      runner.start(task, work);
      work.started.await();
      runner.close();
      threads.joinAll();
      TaskRunner nodeB = runner(NODE_B, 1_048_576);
      try {
        assertThat(nodeB.takeOverIfAbandoned(stored(), tool -> (t, ctx) -> RESULT)).isPresent();
        threads.joinAll();
      } finally {
        nodeB.close();
      }

      assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(stored().attempts()).isEqualTo(2);
    }

    @Test
    void a_task_released_max_attempts_times_settles_failed() throws InterruptedException {
      // Every node that runs the task shuts down gracefully, as one a poison task kills would.
      store.create(claimed(ID, NODE_A, TakeoverPolicy.RESUME));
      TaskRunner first = runner(NODE_A, 1_048_576);
      Blocking firstWork = new Blocking();
      first.start(stored(), firstWork);
      firstWork.started.await();
      first.close();
      threads.joinAll();
      for (int start = 2; start <= MAX_ATTEMPTS; start++) {
        TaskRunner node = runner("node-" + start, 1_048_576);
        Blocking work = new Blocking();
        assertThat(node.takeOverIfAbandoned(stored(), tool -> work)).isPresent();
        work.started.await();
        node.close();
        threads.joinAll();
      }
      assertThat(stored().attempts()).isEqualTo(MAX_ATTEMPTS - 1);
      AtomicBoolean ran = new AtomicBoolean();

      TaskRunner last = runner(NODE_B, 1_048_576);
      try {
        last.takeOverIfAbandoned(
            stored(),
            tool ->
                (t, ctx) -> {
                  ran.set(true);
                  return RESULT;
                });
      } finally {
        last.close();
      }

      assertThat(stored().phase().state()).isEqualTo(TaskState.FAILED);
      assertThat(stored().phase().statusMessage()).isEqualTo(EXHAUSTED);
      assertThat(stored().attempts()).isEqualTo(MAX_ATTEMPTS);
      assertThat(ran).isFalse();
    }

    @Test
    void a_resume_counts_no_attempt() throws InterruptedException {
      TaskRecord task = claimed(ID, NODE_A, TakeoverPolicy.RESUME).withAttempts(MAX_ATTEMPTS);
      store.create(task);
      runner.start(task, parkAfterOneStep());
      threads.joinAll();

      assertThat(runner.resume(stored(), TaskFixtures.ALICE, ANSWER, tool -> parkAfterOneStep()))
          .isPresent();
      threads.joinAll();

      assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(stored().attempts()).isEqualTo(MAX_ATTEMPTS);
    }

    @Test
    void a_failure_the_store_refuses_leaves_the_task_as_stored() {
      TaskRecord read = abandoned(MAX_ATTEMPTS - 1);
      Lease other = new Lease(NODE_B, clock.instant().plus(LEASE.multipliedBy(2)), TaskIds.newId());
      AtomicInteger writes = new AtomicInteger();
      // The claim applies; before the failure lands, the task moves on under another lease.
      store.beforeUpdate(taskId -> {
        if (writes.incrementAndGet() == 2) {
          store.moveLease(taskId, other);
        }
      });

      Optional<TaskRecord> after = runner.takeOverIfAbandoned(read, tool -> (t, ctx) -> RESULT);

      assertThat(after).map(TaskRecord::lease).contains(other);
      assertThat(stored().phase().state()).isEqualTo(TaskState.WORKING);
      assertThat(stored().lease()).isEqualTo(other);
      assertThat(warnings()).isEmpty();
      assertThat(threads.threads()).isEmpty();
    }

    @Test
    void a_failure_the_store_throws_on_is_logged_and_left_to_the_lease()
        throws InterruptedException {
      TaskRecord read = abandoned(MAX_ATTEMPTS - 1);
      store.failNext(Write.SETTLE, 1);

      Optional<TaskRecord> after = runner.takeOverIfAbandoned(read, tool -> (t, ctx) -> RESULT);

      assertThat(after).map(task -> task.phase().state()).contains(TaskState.WORKING);
      assertThat(stored().phase().state()).isEqualTo(TaskState.WORKING);
      assertThat(stored().lease().owner()).isEqualTo(NODE_A);
      assertThat(warnings())
          .singleElement()
          .extracting(TaskRunnerTest::rendered)
          .asString()
          .contains("Failing task " + TaskIds.shortId(ID) + ", past clew.tasks.max-attempts")
          .contains(STORE_DOWN);
      assertThat(threads.threads()).isEmpty();

      clock.advance(LEASE);
      runner.takeOverIfAbandoned(stored(), tool -> (t, ctx) -> RESULT);
      threads.joinAll();
      assertThat(stored().phase().state()).isEqualTo(TaskState.FAILED);
      assertThat(stored().attempts()).isEqualTo(MAX_ATTEMPTS + 1);
    }

    @Test
    void one_attempt_fails_the_first_takeover() {
      TaskSettings once =
          new TaskSettings(
              Duration.ofHours(1),
              Duration.ofSeconds(1),
              LEASE,
              HEARTBEAT,
              1_048_576,
              NODE_A,
              new TaskSettings.Limits(256, STATUS_INTERVAL, 1, 10_000, 100));
      try (TaskRunner strict =
          new TaskRunner(store, once, SERVICES, clock, threads, heartbeat, sleeper)) {
        TaskRecord read = abandoned(0);

        strict.takeOverIfAbandoned(read, tool -> (task, ctx) -> RESULT);

        assertThat(stored().phase().state()).isEqualTo(TaskState.FAILED);
        assertThat(stored().attempts()).isOne();
      }
    }
  }

  @Nested
  class Fail_policy_takeover {

    private static final String LOST = "Task execution was lost";

    /** A FAIL-policy task node B held, its lease expired: its execution was lost. */
    private TaskRecord lostByNodeB() {
      store.create(claimed(ID, NODE_B, TakeoverPolicy.FAIL));
      clock.advance(LEASE);
      return stored();
    }

    @Test
    void fail_policy_takeover_claims_then_settles_failed() throws InterruptedException {
      TaskRunner single = capped(1);
      Blocking filling = new Blocking();
      try {
        TaskRecord read = lostByNodeB();

        Optional<TaskRecord> after =
            single.takeOverIfAbandoned(read, tool -> (task, ctx) -> RESULT);
        List<Write> calls = store.calls();
        // The takeover took no slot and freed none: the count is still 0, so one execution fills
        // the node.
        TaskRecord running = single.handOff(unleased(OTHER), filling);
        filling.started.await();
        TaskRecord parked = single.handOff(unleased("task-3"), (task, ctx) -> RESULT);

        assertThat(calls).containsExactly(Write.CLAIM, Write.SETTLE);
        assertThat(store.claimLeases()).singleElement().extracting(Lease::owner).isEqualTo(NODE_A);
        assertThat(store.settleLeases()).isEqualTo(store.claimLeases());
        TaskRecord failed = stored();
        assertThat(failed.phase().state()).isEqualTo(TaskState.FAILED);
        assertThat(failed.phase().outcome()).isEqualTo(error(-32603, LOST));
        assertThat(failed.lease()).isNull();
        assertThat(after).contains(failed);
        assertThat(running.lease()).isNotNull();
        assertThat(parked.lease()).isNull();
      } finally {
        filling.release.countDown();
        single.close();
      }
    }

    @Test
    void fail_policy_takeover_on_a_full_node_claims_then_settles_failed()
        throws InterruptedException {
      TaskRunner single = capped(1);
      Blocking filling = new Blocking();
      try {
        single.handOff(unleased(OTHER), filling);
        filling.started.await();
        TaskRecord read = lostByNodeB();

        Optional<TaskRecord> after = single.takeOverIfAbandoned(read, tool -> null);
        List<Write> calls = store.calls();
        // The count is still 1: the node is full, so a handoff runs nothing.
        TaskRecord parked = single.handOff(unleased("task-3"), (task, ctx) -> RESULT);

        assertThat(calls).containsExactly(Write.CLAIM, Write.SETTLE);
        assertThat(store.settleLeases()).isEqualTo(store.claimLeases());
        TaskRecord failed = stored();
        assertThat(failed.phase().outcome()).isEqualTo(error(-32603, LOST));
        assertThat(after).contains(failed);
        assertThat(parked.lease()).isNull();
      } finally {
        filling.release.countDown();
        single.close();
      }
    }

    /**
     * Reads the FAIL-policy task as lost by node B; then, before this node's claim, node B's
     * execution asks for input under its expired lease and the answer resumes it with no lease, so
     * the claim takes over nothing.
     */
    private TaskRecord readLostThenResumedWithNoLease() {
      TaskRecord read = lostByNodeB();
      Instant now = clock.instant();
      Lease nodeB = read.lease();
      assertThat(
              store.awaitInput(
                  ID, nodeB, "name", JSON.createObjectNode(), JSON.createArrayNode(), now))
          .isTrue();
      assertThat(store.resume(ID, TaskFixtures.ALICE, ANSWER, null, now)).isPresent();
      return read;
    }

    @Test
    void a_stale_read_of_a_task_resumed_with_no_lease_runs_it() throws InterruptedException {
      TaskRecord read = readLostThenResumedWithNoLease();

      Optional<TaskRecord> after = runner.takeOverIfAbandoned(read, tool -> (task, ctx) -> RESULT);
      threads.joinAll();

      assertThat(after).isPresent();
      assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(stored().attempts()).isZero();
      assertThat(warnings()).isEmpty();
    }

    @Test
    void a_stale_read_of_a_task_resumed_with_no_lease_without_the_tool_leaves_its_lease_to_lapse() {
      TaskRecord read = readLostThenResumedWithNoLease();

      Optional<TaskRecord> after = runner.takeOverIfAbandoned(read, tool -> null);

      assertThat(after).isPresent();
      assertThat(stored().phase().state()).isEqualTo(TaskState.WORKING);
      assertThat(stored().lease().owner()).isEqualTo(NODE_A);
      assertThat(threads.threads()).isEmpty();
      assertThat(warnings())
          .singleElement()
          .extracting(TaskRunnerTest::rendered)
          .asString()
          .contains("Task " + TaskIds.shortId(ID) + " (tool 'job')")
          .contains("its lease lapses, and the next claim fails it as lost");

      // Once the lease lapses, the next claim fails the task as lost, once.
      clock.advance(LEASE);
      Optional<TaskRecord> failed = runner.takeOverIfAbandoned(stored(), tool -> null);
      Optional<TaskRecord> again = runner.takeOverIfAbandoned(stored(), tool -> null);

      assertThat(failed).contains(stored());
      assertThat(stored().phase().state()).isEqualTo(TaskState.FAILED);
      assertThat(stored().phase().outcome()).isEqualTo(error(-32603, LOST));
      assertThat(again).isEmpty();
      assertThat(store.attempts(Write.SETTLE)).isOne();
    }

    @Test
    void a_lost_task_claimed_and_lost_again_since_the_read_is_not_blamed_on_the_reads_lease() {
      TaskRecord read = lostByNodeB();
      Instant now = clock.instant();
      assertThat(store.claim(ID, new Lease("node-c", now.plus(LEASE), TaskIds.newId()), now))
          .isPresent();
      clock.advance(LEASE);

      runner.takeOverIfAbandoned(read, tool -> (task, ctx) -> RESULT);

      assertThat(stored().phase().state()).isEqualTo(TaskState.FAILED);
      assertThat(warnings())
          .singleElement()
          .extracting(TaskRunnerTest::rendered)
          .asString()
          .contains("took over a lease taken since it was read")
          .doesNotContain(NODE_B);
    }

    @Test
    void a_fail_policy_task_claimed_but_never_settled_is_failed_by_the_next_reader() {
      TaskRecord read = lostByNodeB();
      store.failNext(Write.SETTLE, 1);

      runner.takeOverIfAbandoned(read, tool -> (task, ctx) -> RESULT);
      TaskRecord claimedOnly = stored();
      clock.advance(LEASE);
      Optional<TaskRecord> after =
          runner.takeOverIfAbandoned(stored(), tool -> (task, ctx) -> RESULT);

      assertThat(claimedOnly.phase().state()).isEqualTo(TaskState.WORKING);
      assertThat(claimedOnly.lease().owner()).isEqualTo(NODE_A);
      TaskRecord failed = stored();
      assertThat(failed.phase().state()).isEqualTo(TaskState.FAILED);
      assertThat(failed.phase().outcome()).isEqualTo(error(-32603, LOST));
      assertThat(failed.lease()).isNull();
      assertThat(after).contains(failed);
      assertThat(threads.threads()).isEmpty();
      assertThat(runner.isRunning(ID)).isFalse();
    }
  }

  @Nested
  class Stale_reads {

    private static final String LOST = "Task execution was lost";

    /**
     * Reads the task as parked (working, no lease); then, before this node's claim, node B claims
     * it, starts it and is lost, its lease expiring.
     */
    private TaskRecord readParkedThenLostByNodeB(TaskRecord parked) {
      store.create(parked);
      TaskRecord read = stored();
      Instant now = clock.instant();
      assertThat(store.claim(ID, new Lease(NODE_B, now.plus(LEASE), TaskIds.newId()), now))
          .isPresent();
      clock.advance(LEASE);
      return read;
    }

    @Test
    void a_stale_read_cannot_run_a_fail_task_twice() {
      TaskRecord read = readParkedThenLostByNodeB(unleased(ID, TakeoverPolicy.FAIL));
      AtomicBoolean ran = new AtomicBoolean();

      Optional<TaskRecord> after =
          runner.takeOverIfAbandoned(
              read,
              tool ->
                  (task, ctx) -> {
                    ran.set(true);
                    return RESULT;
                  });

      TaskRecord failed = stored();
      assertThat(failed.phase().state()).isEqualTo(TaskState.FAILED);
      assertThat(failed.phase().outcome()).isEqualTo(error(-32603, LOST));
      assertThat(failed.lease()).isNull();
      assertThat(after).contains(failed);
      assertThat(ran).isFalse();
      assertThat(threads.threads()).isEmpty();
      assertThat(runner.isRunning(ID)).isFalse();
      assertThat(warnings())
          .singleElement()
          .extracting(TaskRunnerTest::rendered)
          .asString()
          .contains("Task " + TaskIds.shortId(ID) + " (tool 'job') was lost")
          .contains("FAIL")
          .contains(LOST);
    }

    @Test
    void a_stale_read_cannot_start_a_task_past_max_attempts() {
      TaskRecord read = readParkedThenLostByNodeB(unleased(ID).withAttempts(MAX_ATTEMPTS - 1));
      AtomicBoolean ran = new AtomicBoolean();

      Optional<TaskRecord> after =
          runner.takeOverIfAbandoned(
              read,
              tool ->
                  (task, ctx) -> {
                    ran.set(true);
                    return RESULT;
                  });

      TaskRecord failed = stored();
      assertThat(failed.phase().state()).isEqualTo(TaskState.FAILED);
      assertThat(failed.phase().outcome()).isEqualTo(error(-32603, "Task exceeded its attempts"));
      assertThat(failed.attempts()).isEqualTo(MAX_ATTEMPTS);
      assertThat(after).contains(failed);
      assertThat(ran).isFalse();
      assertThat(threads.threads()).isEmpty();
    }

    @Test
    void a_stale_read_of_a_parked_task_logs_the_claim_as_a_takeover() throws InterruptedException {
      TaskRecord read = readParkedThenLostByNodeB(unleased(ID));

      assertThat(runner.takeOverIfAbandoned(read, tool -> (task, ctx) -> RESULT)).isPresent();
      threads.joinAll();

      assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(stored().attempts()).isOne();
      assertThat(logs.list)
          .filteredOn(e -> e.getLevel() == Level.INFO)
          .singleElement()
          .extracting(ILoggingEvent::getFormattedMessage)
          .asString()
          .contains("Task " + TaskIds.shortId(ID) + " (tool 'job') is taken over by node node-a");
    }

    @Test
    void a_fail_task_lost_on_claim_whose_failure_the_store_refuses_is_left_as_stored() {
      TaskRecord read = readParkedThenLostByNodeB(unleased(ID, TakeoverPolicy.FAIL));
      Lease other = new Lease(NODE_B, clock.instant().plus(LEASE.multipliedBy(2)), TaskIds.newId());
      AtomicInteger writes = new AtomicInteger();
      store.beforeUpdate(taskId -> {
        if (writes.incrementAndGet() == 2) {
          store.moveLease(taskId, other);
        }
      });

      Optional<TaskRecord> after = runner.takeOverIfAbandoned(read, tool -> (t, ctx) -> RESULT);

      assertThat(after).map(TaskRecord::lease).contains(other);
      assertThat(stored().phase().state()).isEqualTo(TaskState.WORKING);
      assertThat(warnings()).isEmpty();
      assertThat(threads.threads()).isEmpty();
    }

    @Test
    void a_fail_task_lost_on_claim_whose_failure_the_store_throws_on_is_left_to_the_lease() {
      TaskRecord read = readParkedThenLostByNodeB(unleased(ID, TakeoverPolicy.FAIL));
      store.failNext(Write.SETTLE, 1);

      Optional<TaskRecord> after = runner.takeOverIfAbandoned(read, tool -> (t, ctx) -> RESULT);

      assertThat(after).map(task -> task.phase().state()).contains(TaskState.WORKING);
      assertThat(stored().lease().owner()).isEqualTo(NODE_A);
      assertThat(warnings())
          .singleElement()
          .extracting(TaskRunnerTest::rendered)
          .asString()
          .contains("Failing task " + TaskIds.shortId(ID) + ", lost")
          .contains(STORE_DOWN);
      assertThat(threads.threads()).isEmpty();

      clock.advance(LEASE);
      runner.takeOverIfAbandoned(stored(), tool -> (t, ctx) -> RESULT);
      assertThat(stored().phase().state()).isEqualTo(TaskState.FAILED);
      assertThat(stored().phase().statusMessage()).isEqualTo(LOST);
    }
  }

  @Nested
  class Closing {

    /** The task's lease, released: node A's, expired now, with the token it ran under. */
    private void assertReleased() {
      assertThat(stored().lease()).isEqualTo(new Lease(NODE_A, clock.instant(), TOKEN));
      assertThat(stored().lease().expired(clock.instant())).isTrue();
    }

    @Test
    void close_releases_held_leases() throws InterruptedException {
      Blocking work = new Blocking();
      startTask(runner, work);
      work.started.await();
      TaskRunner nodeB = runner(NODE_B, 1_048_576);
      try {
        runner.close();
        threads.joinAll();

        assertThat(stored().phase().state()).isEqualTo(TaskState.WORKING);
        assertReleased();
        // Long before the released lease would have expired, another node takes the task over.
        assertThat(nodeB.takeOverIfAbandoned(stored(), tool -> (task, ctx) -> RESULT)).isPresent();
        threads.joinAll();
        assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
      } finally {
        nodeB.close();
      }
    }

    @Test
    void close_keeps_the_lease_of_a_fail_policy_task() throws InterruptedException {
      Blocking work = new Blocking();
      TaskRecord task = claimed(ID, NODE_A, TakeoverPolicy.FAIL);
      store.create(task);
      runner.start(task, work);
      work.started.await();

      runner.close();
      threads.joinAll();

      assertThat(stored().lease()).isEqualTo(task.lease());
      assertThat(store.attempts(Write.RELEASE_LEASE)).isZero();
    }

    @Test
    void close_releases_the_lease_a_lost_reply_stored() throws InterruptedException {
      Blocking work = new Blocking();
      startTask(runner, work);
      work.started.await();
      store.afterRenewal(() -> {
        throw new IllegalStateException(STORE_DOWN);
      });
      clock.advance(HEARTBEAT);
      heartbeat.beat();

      runner.close();
      threads.joinAll();

      assertReleased();
      assertThat(store.attempts(Write.RELEASE_LEASE)).isOne();
      assertThat(warnings()).isEmpty();
    }

    @Test
    void close_releases_nothing_another_node_holds() throws InterruptedException {
      Blocking work = new Blocking();
      startTask(runner, work);
      work.started.await();
      Lease other = new Lease(NODE_B, T0.plus(LEASE.multipliedBy(2)), TaskIds.newId());
      store.moveLease(ID, other);

      runner.close();
      threads.joinAll();

      assertThat(stored().lease()).isEqualTo(other);
      assertThat(warnings()).isEmpty();
    }

    @Test
    void a_second_close_releases_nothing_more() throws InterruptedException {
      // Stale ignores the interrupt until released, so its execution is still mapped.
      Stale work = new Stale();
      startTask(runner, work);
      work.started.await();
      runner.close();

      runner.close();
      work.release.countDown();
      threads.joinAll();

      assertThat(store.attempts(Write.RELEASE_LEASE)).isOne();
      assertReleased();
    }

    @Test
    void a_release_the_store_throws_on_is_tried_again() throws InterruptedException {
      Blocking work = new Blocking();
      startTask(runner, work);
      work.started.await();
      store.failNext(Write.RELEASE_LEASE, 1);

      runner.close();
      threads.joinAll();

      assertReleased();
      assertThat(store.attempts(Write.RELEASE_LEASE)).isEqualTo(2);
      assertThat(warnings()).isEmpty();
    }

    @Test
    void a_release_that_keeps_failing_is_logged_and_the_lease_expires_instead()
        throws InterruptedException {
      Blocking work = new Blocking();
      startTask(runner, work);
      work.started.await();
      store.failNext(Write.RELEASE_LEASE, 3);

      runner.close();
      threads.joinAll();

      assertThat(stored().lease().owner()).isEqualTo(NODE_A);
      assertThat(store.attempts(Write.RELEASE_LEASE)).isEqualTo(3);
      assertThat(warnings())
          .singleElement()
          .extracting(TaskRunnerTest::rendered)
          .asString()
          .contains("Releasing the lease of task " + TaskIds.shortId(ID))
          .contains(STORE_DOWN);
    }
  }
}
