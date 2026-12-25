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

package org.jwcarman.clew.autoconfigure.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import java.io.Serial;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.tool.ClewTask;
import org.jwcarman.clew.api.tool.ClewTool;
import org.jwcarman.clew.api.tool.TakeoverPolicy;
import org.jwcarman.clew.autoconfigure.ClewEngineAutoConfiguration;
import org.jwcarman.clew.autoconfigure.ClewProperties;
import org.jwcarman.clew.autoconfigure.ClewTestRunners;
import org.jwcarman.clew.autoconfigure.LogCapture;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.ResponseSink;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcNotification;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import org.jwcarman.clew.engine.task.ActiveCounts;
import org.jwcarman.clew.engine.task.Heartbeat;
import org.jwcarman.clew.engine.task.InMemoryTaskStore;
import org.jwcarman.clew.engine.task.Lease;
import org.jwcarman.clew.engine.task.TaskRecord;
import org.jwcarman.clew.engine.task.TaskRequest;
import org.jwcarman.clew.engine.task.TaskRunner;
import org.jwcarman.clew.engine.task.TaskSettings;
import org.jwcarman.clew.engine.task.TaskState;
import org.jwcarman.clew.engine.task.TaskStore;
import org.jwcarman.clew.engine.tool.ToolHandlers;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.util.unit.DataSize;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class TaskConfigurationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final ObjectNode RESULT = JSON.createObjectNode();

  private final ApplicationContextRunner runner =
      ClewTestRunners.applicationContext()
          .withConfiguration(AutoConfigurations.of(ClewEngineAutoConfiguration.class));

  /** A task tool that takes no context, so it becomes a task before it runs. */
  public static class Slow {
    @ClewTool(description = "Slow")
    @ClewTask
    public String slow() {
      return "done";
    }
  }

  /** A tool that is not a task tool. */
  public static class Plain {
    @ClewTool(description = "Plain")
    public String plain() {
      return "plain";
    }
  }

  /** Discards notifications and responses: the handlers under test only return their result. */
  private static final class NoSink implements ResponseSink {
    @Override
    public void notify(JsonRpcNotification n) {
      // nothing is sent in these tests
    }

    @Override
    public void respond(JsonRpcResponse r) {
      // nothing is sent in these tests
    }
  }

  /** A store that counts creations, so a test can tell it was the one used. */
  public static class CountingStore implements TaskStore {
    private final InMemoryTaskStore delegate = new InMemoryTaskStore();
    final AtomicReference<Integer> created = new AtomicReference<>(0);

    @Override
    public TaskRecord create(TaskRecord initial) {
      created.updateAndGet(n -> n + 1);
      return delegate.create(initial);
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
    public boolean renewLease(String taskId, Lease held, Lease next) {
      return delegate.renewLease(taskId, held, next);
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
      return delegate.countActive(owner, now);
    }

    @Override
    public List<String> abandoned(Instant now, int limit) {
      return delegate.abandoned(now, limit);
    }
  }

  /**
   * Stands in for a store's connection factory: a lifecycle bean that stops in phase 0, as Spring
   * Data Redis's Lettuce connection factory does.
   */
  public static class Connection implements SmartLifecycle {
    private volatile boolean running;

    @Override
    public void start() {
      running = true;
    }

    @Override
    public void stop() {
      running = false;
    }

    @Override
    public boolean isRunning() {
      return running;
    }

    @Override
    public int getPhase() {
      return 0;
    }
  }

  /** A store whose lease renewals, releases included, fail once its {@link Connection} stops. */
  public static class ConnectedStore extends CountingStore {
    private final Connection connection;

    public ConnectedStore(Connection connection) {
      this.connection = connection;
    }

    @Override
    public boolean renewLease(String taskId, Lease held, Lease next) {
      if (!connection.isRunning()) {
        throw new IllegalStateException("The connection has stopped");
      }
      return super.renewLease(taskId, held, next);
    }
  }

  /** A store that signals the first search for lost tasks. */
  public static class SearchSignalStore extends CountingStore {
    final CountDownLatch searched = new CountDownLatch(1);

    @Override
    public List<String> abandoned(Instant now, int limit) {
      searched.countDown();
      return super.abandoned(now, limit);
    }
  }

  /**
   * Starts in the last phase and takes many heartbeat intervals over it, noting whether the store
   * was searched by then.
   */
  public static class SlowStart implements SmartLifecycle {
    private final SearchSignalStore store;
    private final Runnable startupWork;
    private volatile boolean running;
    volatile boolean searchedTooEarly;

    SlowStart(SearchSignalStore store, Runnable startupWork) {
      this.store = store;
      this.startupWork = startupWork;
    }

    @Override
    public void start() {
      startupWork.run();
      try {
        searchedTooEarly = store.searched.await(500, TimeUnit.MILLISECONDS);
      } catch (InterruptedException _) {
        Thread.currentThread().interrupt();
      }
      running = true;
    }

    @Override
    public void stop() {
      running = false;
    }

    @Override
    public boolean isRunning() {
      return running;
    }
  }

  /** A store that signals once a task it holds has settled as completed. */
  public static class CompletionSignalStore implements TaskStore {
    private final InMemoryTaskStore delegate = new InMemoryTaskStore();
    final CountDownLatch completed = new CountDownLatch(1);

    @Override
    public TaskRecord create(TaskRecord initial) {
      return delegate.create(initial);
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
    public boolean renewLease(String taskId, Lease held, Lease next) {
      return delegate.renewLease(taskId, held, next);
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
      boolean settled = delegate.settle(taskId, held, state, outcome, now);
      if (settled && state == TaskState.COMPLETED) {
        completed.countDown();
      }
      return settled;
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
      return delegate.countActive(owner, now);
    }

    @Override
    public List<String> abandoned(Instant now, int limit) {
      return delegate.abandoned(now, limit);
    }
  }

  private static Throwable rootCause(Throwable failure) {
    Throwable current = failure;
    while (current.getCause() != null) {
      current = current.getCause();
    }
    return current;
  }

  private static RequestContext tasksClient() {
    ObjectNode capabilities = JSON.createObjectNode();
    capabilities.putObject("extensions").putObject("io.modelcontextprotocol/tasks");
    return RequestContext.of(new RequestMeta(ProtocolVersion.CURRENT, capabilities, null));
  }

  private static JsonNode call(AssertableApplicationContext context, String method, String params) {
    return context
        .getBean(MethodRegistry.class)
        .find(method)
        .orElseThrow(() -> new AssertionError("No " + method))
        .handle(JSON.readTree(params), tasksClient(), new NoSink());
  }

  /** A clock a test moves by hand. */
  private static final class MutableClock extends Clock {
    private final AtomicReference<Instant> now;

    MutableClock(Instant start) {
      this.now = new AtomicReference<>(start);
    }

    void advance(Duration by) {
      now.updateAndGet(t -> t.plus(by));
    }

    @Override
    public ZoneOffset getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now.get();
    }
  }

  @Nested
  class Clocks {

    private static final Instant FIXED = Instant.parse("2030-01-02T03:04:05Z");

    private Instant createdAt(AssertableApplicationContext context) {
      JsonNode created = call(context, "tools/call", "{\"name\":\"slow\",\"arguments\":{}}");
      return Instant.parse(created.get("createdAt").asString());
    }

    @Test
    void a_unique_application_clock_is_used() {
      runner
          .withBean(Slow.class)
          .withBean(Clock.class, () -> Clock.fixed(FIXED, ZoneOffset.UTC))
          .run(context -> assertThat(createdAt(context)).isEqualTo(FIXED));
    }

    @Test
    void the_handlers_judge_expiry_by_the_application_clock() {
      MutableClock clock = new MutableClock(FIXED);
      runner
          .withBean(Slow.class)
          .withBean(Clock.class, () -> clock)
          .run(context -> {
            JsonNode created = call(context, "tools/call", "{\"name\":\"slow\",\"arguments\":{}}");
            String get = "{\"taskId\":\"" + created.get("taskId").asString() + "\"}";
            assertThat(call(context, "tasks/get", get).get("taskId")).isNotNull();

            clock.advance(context.getBean(TaskSettings.class).ttl().plusSeconds(1));

            assertThatThrownBy(() -> call(context, "tasks/get", get))
                .hasMessageContaining("Task not found");
          });
    }

    @Test
    void no_clock_bean_falls_back_to_the_system_clock() {
      runner
          .withBean(Slow.class)
          .run(context ->
              assertThat(createdAt(context))
                  .isBetween(Instant.now().minusSeconds(60), Instant.now().plusSeconds(60)));
    }
  }

  @Nested
  class Properties {

    @Test
    void defaults_match_the_documented_values() {
      runner.run(context -> {
        ClewProperties.Tasks tasks = context.getBean(ClewProperties.class).tasks();
        assertThat(tasks.ttl()).isEqualTo(Duration.ofHours(1));
        assertThat(tasks.pollInterval()).isEqualTo(Duration.ofSeconds(1));
        assertThat(tasks.leaseDuration()).isEqualTo(Duration.ofSeconds(30));
        assertThat(tasks.heartbeatInterval()).isEqualTo(Duration.ofSeconds(10));
        assertThat(tasks.maxJournalSize()).isEqualTo(DataSize.ofMegabytes(1));
        assertThat(tasks.nodeId()).isNull();
        assertThat(tasks.maxRunning()).isEqualTo(256);
        assertThat(tasks.statusInterval()).isEqualTo(Duration.ofSeconds(1));
        assertThat(tasks.maxAttempts()).isEqualTo(5);
        assertThat(tasks.maxActive()).isEqualTo(10_000);
        assertThat(tasks.maxActivePerOwner()).isEqualTo(100);
        TaskSettings settings = context.getBean(TaskSettings.class);
        assertThat(settings.ttl()).isEqualTo(Duration.ofHours(1));
        assertThat(settings.maxJournalBytes()).isEqualTo(1_048_576);
        assertThat(settings.nodeId()).matches("[0-9a-f]{16}");
        assertThat(settings.maxRunning()).isEqualTo(256);
        assertThat(settings.statusInterval()).isEqualTo(Duration.ofSeconds(1));
        assertThat(settings.maxAttempts()).isEqualTo(5);
        assertThat(settings.maxActive()).isEqualTo(10_000);
        assertThat(settings.maxActivePerOwner()).isEqualTo(100);
      });
    }

    @Test
    void configured_values_reach_the_settings() {
      runner
          .withPropertyValues(
              "clew.tasks.ttl=2h",
              "clew.tasks.poll-interval=500ms",
              "clew.tasks.lease-duration=20s",
              "clew.tasks.heartbeat-interval=5s",
              "clew.tasks.max-journal-size=2KB",
              "clew.tasks.node-id=node-a",
              "clew.tasks.max-running=8",
              "clew.tasks.status-interval=250ms",
              "clew.tasks.max-attempts=3",
              "clew.tasks.max-active=50",
              "clew.tasks.max-active-per-owner=7")
          .run(context -> {
            TaskSettings settings = context.getBean(TaskSettings.class);
            assertThat(settings)
                .isEqualTo(
                    new TaskSettings(
                        Duration.ofHours(2),
                        Duration.ofMillis(500),
                        Duration.ofSeconds(20),
                        Duration.ofSeconds(5),
                        2048,
                        "node-a",
                        new TaskSettings.Limits(8, Duration.ofMillis(250), 3, 50, 7)));
          });
    }

    @Test
    void heartbeat_above_half_the_lease_fails_startup() {
      runner
          .withPropertyValues("clew.tasks.lease-duration=30s", "clew.tasks.heartbeat-interval=16s")
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(
                    "clew.tasks.heartbeat-interval (PT16S) must be at most half of"
                        + " clew.tasks.lease-duration (PT30S)");
          });
    }

    @Test
    void heartbeat_at_half_the_lease_starts() {
      runner
          .withPropertyValues("clew.tasks.lease-duration=30s", "clew.tasks.heartbeat-interval=15s")
          .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void an_active_cap_below_one_fails_startup() {
      runner
          .withPropertyValues("clew.tasks.max-active-per-owner=0")
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("clew.tasks.max-active-per-owner must be at least 1, but was 0");
          });
    }

    @Test
    void an_attempt_limit_below_one_fails_startup() {
      runner
          .withPropertyValues("clew.tasks.max-attempts=0")
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("clew.tasks.max-attempts must be at least 1, but was 0");
          });
    }

    @Test
    void a_blank_node_id_fails_startup() {
      runner
          .withPropertyValues("clew.tasks.node-id= ")
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("clew.tasks.node-id must not be blank");
          });
    }

    @Test
    void a_node_id_longer_than_255_characters_fails_startup() {
      runner
          .withPropertyValues("clew.tasks.node-id=" + "n".repeat(256))
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("clew.tasks.node-id must be at most 255 characters, but is 256");
          });
    }

    @Test
    void a_journal_size_over_an_int_fails_startup() {
      runner
          .withPropertyValues("clew.tasks.max-journal-size=3GB")
          .run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()).getMessage())
                .contains("clew.tasks.max-journal-size");
          });
    }
  }

  @Nested
  class Wiring {

    @Test
    void a_custom_task_store_bean_replaces_the_in_memory_one() {
      CountingStore custom = new CountingStore();
      runner
          .withBean(Slow.class)
          .withBean(TaskStore.class, () -> custom)
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).getBean(TaskStore.class).isSameAs(custom);
            assertThat(context.getBean(ToolHandlers.Tasks.class).store()).isSameAs(custom);
            call(context, "tools/call", "{\"name\":\"slow\",\"arguments\":{}}");
            assertThat(custom.created.get()).isEqualTo(1);
          });
    }

    @Test
    void the_default_store_is_the_in_memory_one() {
      runner.run(context ->
          assertThat(context.getBean(TaskStore.class)).isInstanceOf(InMemoryTaskStore.class));
    }

    @Test
    void the_runner_and_the_tool_handlers_share_one_settings_bean() {
      runner
          .withBean(Slow.class)
          .run(context -> {
            TaskSettings settings = context.getBean(TaskSettings.class);
            ToolHandlers.Tasks tasks = context.getBean(ToolHandlers.Tasks.class);
            assertThat(context).getBeans(TaskSettings.class).hasSize(1);
            assertThat(tasks.settings()).isSameAs(settings);
            assertThat(tasks.runner()).isSameAs(context.getBean(TaskRunner.class));
            // The runner accepts a task only under a lease held by its own node ID.
            tasks.runner().start(leasedTo(settings.nodeId(), "mine"), (task, ctx) -> RESULT);
            TaskRecord foreign = leasedTo(settings.nodeId() + "-other", "theirs");
            TaskRunner taskRunner = tasks.runner();
            assertThatThrownBy(() -> taskRunner.start(foreign, (task, ctx) -> RESULT))
                .isInstanceOf(IllegalArgumentException.class);
          });
    }

    @Test
    void a_task_tool_runs_end_to_end_with_the_configured_node_id() {
      CompletionSignalStore store = new CompletionSignalStore();
      runner
          .withBean(Slow.class)
          .withBean(TaskStore.class, () -> store)
          .withPropertyValues("clew.tasks.node-id=node-a", "clew.tasks.poll-interval=50ms")
          .run(context -> {
            JsonNode created = call(context, "tools/call", "{\"name\":\"slow\",\"arguments\":{}}");
            String taskId = created.get("taskId").asString();
            assertThat(store.completed.await(10, TimeUnit.SECONDS)).isTrue();
            JsonNode finished = call(context, "tasks/get", "{\"taskId\":\"" + taskId + "\"}");
            assertThat(finished.get("status").asString()).isEqualTo("completed");
            assertThat(context.getBean(TaskSettings.class).nodeId()).isEqualTo("node-a");
          });
    }

    @Test
    void no_task_tools_means_no_task_methods_and_no_extension() {
      runner
          .withBean(Plain.class)
          .run(context -> {
            MethodRegistry methods = context.getBean(MethodRegistry.class);
            assertThat(methods.find("tasks/get")).isEmpty();
            assertThat(methods.find("tasks/update")).isEmpty();
            assertThat(methods.find("tasks/cancel")).isEmpty();
            JsonNode discovered = call(context, "server/discover", "{}");
            assertThat(discovered.toString()).doesNotContain("io.modelcontextprotocol/tasks");
            assertThat(context.getBeanFactory().containsSingleton("clewTaskRunner")).isFalse();
          });
    }

    @Test
    void a_task_tool_registers_the_task_methods_and_the_extension() {
      runner
          .withBean(Slow.class)
          .run(context -> {
            MethodRegistry methods = context.getBean(MethodRegistry.class);
            assertThat(methods.find("tasks/get")).isPresent();
            assertThat(methods.find("tasks/update")).isPresent();
            assertThat(methods.find("tasks/cancel")).isPresent();
            JsonNode discovered = call(context, "server/discover", "{}");
            assertThat(
                    discovered.at("/capabilities/extensions").has("io.modelcontextprotocol/tasks"))
                .isTrue();
          });
    }

    @Test
    void closing_the_context_closes_the_runner() {
      AtomicReference<TaskRunner> seen = new AtomicReference<>();
      AtomicReference<TaskRecord> task = new AtomicReference<>();
      runner
          .withBean(Slow.class)
          .run(context -> {
            seen.set(context.getBean(TaskRunner.class));
            task.set(leasedTo(context.getBean(TaskSettings.class).nodeId(), "late"));
          });

      TaskRunner started = seen.get();
      TaskRecord late = task.get();

      assertThatThrownBy(() -> started.start(late, (r, ctx) -> RESULT))
          .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void the_runner_releases_its_leases_before_the_stores_connection_stops() {
      CountDownLatch started = new CountDownLatch(1);
      CountDownLatch never = new CountDownLatch(1);
      AtomicReference<TaskStore> store = new AtomicReference<>();
      runner
          .withBean(Slow.class)
          .withBean(Connection.class)
          .withBean(ConnectedStore.class)
          .run(context -> {
            TaskRecord task = leasedTo(context.getBean(TaskSettings.class).nodeId(), "held");
            store.set(context.getBean(TaskStore.class));
            store.get().create(task);
            context
                .getBean(TaskRunner.class)
                .start(
                    task,
                    (r, ctx) -> {
                      started.countDown();
                      try {
                        never.await();
                      } catch (InterruptedException _) {
                        Thread.currentThread().interrupt();
                      }
                      return RESULT;
                    });
            assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();
          });

      // Released: the lease expired as the runner closed, so another node claims the task at once.
      assertThat(store.get().get("held"))
          .map(TaskRecord::lease)
          .hasValueSatisfying(lease -> assertThat(lease.expired(Instant.now())).isTrue());
    }

    @Test
    void a_context_without_task_tools_stops_without_creating_a_runner() {
      runner
          .withBean(Plain.class)
          .run(context -> {
            context.stop();
            assertThat(context.getBeanFactory().containsSingleton("clewTaskRunner")).isFalse();
            assertThat(context.getBeanFactory().containsSingleton("clewTaskHeartbeat")).isFalse();
          });
    }

    @Test
    void a_task_left_by_a_lost_node_is_run_though_nothing_calls_this_one() {
      InMemoryTaskStore store = new InMemoryTaskStore();
      store.create(leasedTo("gone", "left").withLease(null));
      runner
          .withBean(Slow.class)
          .withBean(TaskStore.class, () -> store)
          .withPropertyValues("clew.tasks.heartbeat-interval=10ms")
          .run(context ->
              await()
                  .atMost(Duration.ofSeconds(10))
                  .until(
                      () -> store.get("left").orElseThrow().phase().state(),
                      TaskState.COMPLETED::equals));
    }

    private void assertSearchesOnlyOnceStarted(
        SearchSignalStore store, ApplicationContextRunner application) {
      application
          .withBean(Slow.class)
          .withBean(TaskStore.class, () -> store)
          .withPropertyValues("clew.tasks.heartbeat-interval=10ms")
          .run(context -> {
            assertThat(context.getBean(SlowStart.class).searchedTooEarly).isFalse();
            assertThat(store.searched.await(10, TimeUnit.SECONDS)).isTrue();
          });
    }

    @Test
    void lost_tasks_are_not_looked_for_until_every_lifecycle_bean_has_started() {
      SearchSignalStore store = new SearchSignalStore();
      Runnable nothing = () -> {};
      assertSearchesOnlyOnceStarted(
          store, runner.withBean(SlowStart.class, () -> new SlowStart(store, nothing)));
    }

    @Test
    void a_child_context_that_starts_first_does_not_start_the_search() {
      SearchSignalStore store = new SearchSignalStore();
      try (var child = new GenericApplicationContext()) {
        assertSearchesOnlyOnceStarted(
            store,
            runner
                .withInitializer(child::setParent)
                .withBean(SlowStart.class, () -> new SlowStart(store, child::refresh)));
      }
    }

    private TaskRecord leasedTo(String nodeId, String taskId) {
      Instant now = Instant.now();
      TaskRequest request =
          new TaskRequest(
              "slow",
              JSON.createObjectNode(),
              null,
              null,
              JsonNodeFactory.instance.objectNode(),
              TakeoverPolicy.RESUME,
              now,
              Duration.ofHours(1));
      return TaskRecord.of(taskId, "exec-" + taskId, request, JSON.createArrayNode())
          .withLease(new Lease(nodeId, now.plusSeconds(30), "token-1"));
    }
  }

  @Nested
  class Heartbeat_scheduler {

    /** What the first tick throws; Spring's scheduler logs it and runs the next tick. */
    private static final class TickError extends Error {
      @Serial private static final long serialVersionUID = 1L;

      TickError() {
        super("the first tick failed");
      }
    }

    @Test
    void a_slow_tick_does_not_hold_up_another_schedules() {
      runner
          .withBean(Slow.class)
          .run(context -> {
            Heartbeat heartbeat = context.getBean(Heartbeat.class);
            CountDownLatch stuck = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            CountDownLatch others = new CountDownLatch(3);
            Duration interval = Duration.ofMillis(10);
            Runnable slow =
                () -> {
                  stuck.countDown();
                  try {
                    release.await();
                  } catch (InterruptedException _) {
                    Thread.currentThread().interrupt();
                  }
                };
            try (var _ = heartbeat.every(interval, slow)) {
              assertThat(stuck.await(10, TimeUnit.SECONDS)).isTrue();
              try (var _ = heartbeat.every(interval, others::countDown)) {
                assertThat(others.await(10, TimeUnit.SECONDS)).isTrue();
              }
            } finally {
              release.countDown();
            }
          });
    }

    @Test
    void each_schedule_has_a_thread_name_of_its_own() {
      runner
          .withBean(Slow.class)
          .run(context -> {
            Heartbeat heartbeat = context.getBean(Heartbeat.class);
            Set<String> names = ConcurrentHashMap.newKeySet();
            for (int i = 0; i < 2; i++) {
              CountDownLatch first = new CountDownLatch(1);
              Heartbeat.Handle ticks =
                  heartbeat.every(
                      Duration.ofMillis(10),
                      () -> {
                        names.add(Thread.currentThread().getName());
                        first.countDown();
                      });
              assertThat(first.await(10, TimeUnit.SECONDS)).isTrue();
              ticks.close();
            }

            assertThat(names).hasSize(2).allMatch(name -> name.startsWith("clew-heartbeat-"));
          });
    }

    @Test
    void a_tick_that_throws_an_error_is_logged_and_later_ticks_still_run() {
      AtomicInteger ticks = new AtomicInteger();
      CountDownLatch later = new CountDownLatch(2);
      List<String> threadNames = new CopyOnWriteArrayList<>();
      List<ILoggingEvent> logged =
          LogCapture.capture(
              "org.springframework.scheduling",
              Level.ERROR,
              () ->
                  runner
                      .withBean(Slow.class)
                      .run(context -> {
                        Heartbeat heartbeat = context.getBean(Heartbeat.class);
                        try (var _ =
                            heartbeat.every(
                                Duration.ofMillis(10),
                                () -> {
                                  threadNames.add(Thread.currentThread().getName());
                                  if (ticks.incrementAndGet() == 1) {
                                    throw new TickError();
                                  }
                                  later.countDown();
                                })) {
                          assertThat(later.await(10, TimeUnit.SECONDS)).isTrue();
                        }
                      }));

      assertThat(logged)
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.ERROR);
            assertThat(event.getThrowableProxy().getClassName())
                .isEqualTo(TickError.class.getName());
          });
      assertThat(threadNames).isNotEmpty().allMatch(name -> name.startsWith("clew-heartbeat-"));
    }
  }
}
