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

package org.jwcarman.clew.multinode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.redis.testcontainers.RedisContainer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.engine.task.TaskRunner;
import org.jwcarman.clew.engine.task.TaskState;
import org.jwcarman.clew.engine.task.TaskStore;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.jwcarman.clew.multinode.Probe.Gate;
import org.slf4j.LoggerFactory;
import org.slf4j.bridge.SLF4JBridgeHandler;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Two clew nodes in one JVM, on random ports, sharing one task store: Redis or PostgreSQL. Each
 * scenario starts its own nodes A and B, and runs once over each store. The leases are short (one
 * second, renewed every 200 milliseconds), so a lost node's task is taken over quickly.
 */
@Testcontainers
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class MultiNodeIT {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final HttpClient HTTP =
      HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

  private static final String HOST = "127.0.0.1";
  private static final String REDIS = "redis";
  private static final String JDBC = "jdbc";
  private static final String TASKS = "io.modelcontextprotocol/tasks";
  private static final String KEY = newKey();

  private static final Duration LEASE = Duration.ofSeconds(1);
  private static final Duration HEARTBEAT = Duration.ofMillis(200);

  /** Only reached when a test fails: every wait ends as soon as what it waits for happens. */
  private static final Duration DEADLINE = LEASE.multipliedBy(15);

  private static final Duration POLL = HEARTBEAT.dividedBy(4);

  private static final String ALICE = "alice";
  private static final String BOB = "bob";
  private static final String NODE_A = "a";
  private static final String NODE_B = "b";

  private static final String THREE = "three";
  private static final String HOLD = "hold";
  private static final String SECURED = "secured";
  private static final String QUICK = "quick";
  private static final String ZOMBIE = "zombie";
  private static final String UNREPEATABLE = "unrepeatable";
  private static final String NAME = "name";
  private static final String AFTER = "after";
  private static final String RESULT_TYPE = "resultType";

  private static final String TASKS_GET = "tasks/get";
  private static final String STATUS = "status";
  private static final String RESULT = "result";
  private static final String COMPLETED = "completed";
  private static final String CANCELLED = "cancelled";
  private static final String FAILED = "failed";
  private static final String WORKING = "working";
  private static final String INPUT_REQUIRED = "input_required";
  private static final Set<String> TERMINAL = Set.of(COMPLETED, FAILED, CANCELLED);

  @Container
  private static final RedisContainer REDIS_SERVER =
      new RedisContainer(DockerImageName.parse("redis:8-alpine"));

  @Container
  private static final PostgreSQLContainer POSTGRES =
      new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"))
          .withInitScript("org/jwcarman/clew/task/jdbc/schema-postgresql.sql");

  private final List<Node> nodes = new ArrayList<>();

  /** Runs a scenario once over each store. */
  @Target(ElementType.METHOD)
  @Retention(RetentionPolicy.RUNTIME)
  @ParameterizedTest(name = "over {0}")
  @ValueSource(strings = {REDIS, JDBC})
  @interface OverEachStore {}

  /** A started node: its port and its application context. */
  private record Node(int port, ConfigurableApplicationContext context) {

    void close() {
      context.close();
    }
  }

  @BeforeAll
  static void prepare() {
    // Tomcat logs through java.util.logging; route it to logback, where the test config mutes it.
    SLF4JBridgeHandler.removeHandlersForRootLogger();
    SLF4JBridgeHandler.install();
  }

  @AfterAll
  static void release() {
    HTTP.close();
    SLF4JBridgeHandler.uninstall();
  }

  @BeforeEach
  void resetProbe() {
    Probe.reset();
  }

  /** Closes every node, even when one fails to close, then rethrows the first failure. */
  @AfterEach
  void stopNodes() {
    RuntimeException failure = null;
    for (Node node : nodes) {
      try {
        node.close();
      } catch (RuntimeException e) {
        if (failure == null) {
          failure = e;
        } else {
          failure.addSuppressed(e);
        }
      }
    }
    nodes.clear();
    if (failure != null) {
      throw failure;
    }
  }

  private static String newKey() {
    byte[] bytes = new byte[32];
    new SecureRandom().nextBytes(bytes);
    return Base64.getEncoder().encodeToString(bytes);
  }

  /** The PostgreSQL URL, reached at {@link #HOST}. */
  private static String jdbcUrl() {
    return POSTGRES.getJdbcUrl().replace("//" + POSTGRES.getHost() + ":", "//" + HOST + ":");
  }

  /** What every node needs to reach both backends, whichever store it uses. */
  private static List<String> connections() {
    return List.of(
        "spring.data.redis.host=" + HOST,
        "spring.data.redis.port=" + REDIS_SERVER.getMappedPort(6379),
        "spring.datasource.url=" + jdbcUrl(),
        "spring.datasource.username=" + POSTGRES.getUsername(),
        "spring.datasource.password=" + POSTGRES.getPassword(),
        "clew.encryption.active-key=" + KEY);
  }

  /** Starts a node that keeps its tasks in {@code store}, with any extra properties. */
  private Node start(String store, String id, String... extra) {
    List<String> properties =
        new ArrayList<>(
            List.of(
                "spring.main.banner-mode=off",
                "spring.main.log-startup-info=false",
                "server.address=" + HOST,
                "server.port=0",
                "clew.tasks.store=" + store,
                MultiNodeApp.NODE_ID + "=" + id,
                "clew.tasks.lease-duration=" + LEASE.toMillis() + "ms",
                "clew.tasks.heartbeat-interval=" + HEARTBEAT.toMillis() + "ms"));
    properties.addAll(connections());
    properties.addAll(List.of(extra));
    ConfigurableApplicationContext context =
        new SpringApplicationBuilder(MultiNodeApp.class)
            .web(WebApplicationType.SERVLET)
            .properties(properties.toArray(String[]::new))
            .run();
    Node node = new Node(((WebServerApplicationContext) context).getWebServer().getPort(), context);
    nodes.add(node);
    return node;
  }

  /**
   * One JSON-RPC request from {@code user} to {@code node}, with {@code Mcp-Method} set to {@code
   * method} and {@code Mcp-Name} to {@code name}. The client declares elicitation and the tasks
   * extension.
   */
  private static HttpRequest request(
      Node node, String user, String method, String name, ObjectNode params) {
    ObjectNode capabilities = JSON.createObjectNode();
    capabilities.putObject("elicitation");
    capabilities.putObject("extensions").putObject(TASKS);
    ObjectNode meta = params.putObject("_meta");
    meta.put("io.modelcontextprotocol/protocolVersion", ProtocolVersion.CURRENT);
    meta.set("io.modelcontextprotocol/clientCapabilities", capabilities);
    ObjectNode body = JSON.createObjectNode();
    body.put("jsonrpc", "2.0");
    body.put("id", 1);
    body.put("method", method);
    body.set("params", params);
    return HttpRequest.newBuilder(URI.create("http://" + HOST + ":" + node.port() + "/mcp"))
        .header("Content-Type", "application/json")
        .header("Accept", "application/json, text/event-stream")
        .header("MCP-Protocol-Version", ProtocolVersion.CURRENT)
        .header("Mcp-Method", method)
        .header("Mcp-Name", name)
        .header(MultiNodeApp.USER_HEADER, user)
        .POST(BodyPublishers.ofString(JSON.writeValueAsString(body)))
        .build();
  }

  private static HttpResponse<String> send(HttpRequest request) {
    try {
      return HTTP.send(request, BodyHandlers.ofString());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  /** A {@code tools/call} of {@code tool} from Alice. */
  private static HttpResponse<String> call(Node node, String tool) {
    ObjectNode params = JSON.createObjectNode();
    params.put(NAME, tool);
    return send(request(node, ALICE, "tools/call", tool, params));
  }

  /** A {@code tasks/*} request for {@code taskId} from {@code user}. */
  private static HttpRequest taskRequest(
      Node node, String user, String method, String taskId, ObjectNode extra) {
    ObjectNode params = extra.deepCopy();
    params.put("taskId", taskId);
    return request(node, user, method, taskId, params);
  }

  private static HttpResponse<String> task(Node node, String user, String method, String taskId) {
    return send(taskRequest(node, user, method, taskId, JSON.createObjectNode()));
  }

  /** Alice's {@code tasks/get}. */
  private static JsonNode get(Node node, String taskId) {
    return result(task(node, ALICE, TASKS_GET, taskId));
  }

  /** Polls {@code tasks/get} on {@code node} until the task reaches {@code status} or ends. */
  private static JsonNode awaitStatus(Node node, String taskId, String status) {
    JsonNode task =
        await()
            .atMost(DEADLINE)
            .pollInterval(POLL)
            .until(
                () -> get(node, taskId),
                read -> status.equals(status(read)) || TERMINAL.contains(status(read)));
    assertThat(status(task)).as(task.toString()).isEqualTo(status);
    return task;
  }

  /** Waits for the stored task to reach {@code state}, with no request to any node. */
  private static void awaitUnread(Node node, String taskId, TaskState state) {
    TaskStore store = node.context().getBean(TaskStore.class);
    await()
        .atMost(DEADLINE)
        .pollInterval(POLL)
        .until(() -> store.get(taskId).orElseThrow().phase().state(), state::equals);
  }

  private static String status(JsonNode task) {
    return task.get(STATUS).asString();
  }

  private static JsonNode result(HttpResponse<String> response) {
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode message = JSON.readTree(response.body());
    assertThat(message.has("error")).as(response.body()).isFalse();
    return message.get(RESULT);
  }

  /** Asserts {@code response} creates a task and returns its ID. */
  private static String created(HttpResponse<String> response) {
    JsonNode creation = result(response);
    assertThat(creation.get(RESULT_TYPE).asString()).isEqualTo("task");
    assertThat(status(creation)).isEqualTo(WORKING);
    return creation.get("taskId").asString();
  }

  private static String text(JsonNode task) {
    return task.get(RESULT).get("content").get(0).get("text").asString();
  }

  private static boolean entered(Gate gate) {
    return gate.awaitEntered(DEADLINE);
  }

  /**
   * Holds what the task runner logs at WARN or above, off the console, until closed: the WARN a
   * lost FAIL-policy task logs is expected, so it is asserted rather than printed.
   */
  private static final class RunnerLog implements AutoCloseable {

    private final Logger logger = (Logger) LoggerFactory.getLogger(TaskRunner.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private final boolean additive = logger.isAdditive();

    RunnerLog() {
      appender.start();
      logger.addAppender(appender);
      logger.setAdditive(false);
    }

    List<ILoggingEvent> events() {
      return List.copyOf(appender.list);
    }

    @Override
    public void close() {
      logger.setAdditive(additive);
      logger.detachAppender(appender);
      appender.stop();
    }
  }

  @Nested
  class Takeover {

    @OverEachStore
    void takeover_resumes_at_the_first_unfinished_step(String store) {
      Node a = start(store, NODE_A);
      Node b = start(store, NODE_B);
      Gate three = Probe.gate(THREE);

      String taskId = created(call(a, "steps"));
      assertThat(entered(three)).isTrue();
      a.close();
      assertThat(three.awaitInterrupted(DEADLINE)).isTrue();
      three.open();
      JsonNode task = awaitStatus(b, taskId, COMPLETED);

      assertThat(Probe.runs("one")).isEqualTo(1);
      assertThat(Probe.runs("two")).isEqualTo(1);
      assertThat(Probe.runs(THREE)).isEqualTo(2);
      assertThat(Probe.runs(NODE_B, THREE)).isEqualTo(1);
      assertThat(text(task)).isEqualTo("one two three");
    }

    /** Nothing reads the task between A's loss and the end of B's run. */
    @OverEachStore
    void a_lost_task_is_finished_though_no_client_reads_it(String store) {
      Node a = start(store, NODE_A);
      Gate three = Probe.gate(THREE);
      String taskId = created(call(a, "steps"));
      assertThat(entered(three)).isTrue();
      a.close();
      assertThat(three.awaitInterrupted(DEADLINE)).isTrue();
      three.open();

      // B starts only now, as a server does that restarts.
      Node b = start(store, NODE_B);
      awaitUnread(b, taskId, TaskState.COMPLETED);

      assertThat(Probe.runs("one")).isEqualTo(1);
      assertThat(Probe.runs("two")).isEqualTo(1);
      assertThat(Probe.runs(NODE_B, THREE)).isEqualTo(1);
      assertThat(text(get(b, taskId))).isEqualTo("one two three");
    }

    /** The task waits on the only node, which is full, and starts there once there is room. */
    @OverEachStore
    void a_task_waiting_for_room_starts_though_no_client_reads_it(String store) {
      Node a = start(store, NODE_A, "clew.tasks.max-running=1");
      Gate hold = Probe.gate(HOLD);
      created(call(a, HOLD));
      assertThat(entered(hold)).isTrue();
      String taskId = created(call(a, QUICK));
      assertThat(Probe.runs(QUICK)).isZero();

      hold.open();
      awaitUnread(a, taskId, TaskState.COMPLETED);

      assertThat(Probe.runs(QUICK)).isEqualTo(1);
    }

    @OverEachStore
    void a_full_node_leaves_the_task_to_another(String store) {
      Node a = start(store, NODE_A, "clew.tasks.max-running=1");
      Node b = start(store, NODE_B);
      Gate hold = Probe.gate(HOLD);
      String held = created(call(a, HOLD));
      assertThat(entered(hold)).isTrue();

      String taskId = created(call(a, QUICK));
      JsonNode task = awaitStatus(b, taskId, COMPLETED);

      assertThat(Probe.runs(NODE_A, QUICK)).isZero();
      assertThat(Probe.runs(NODE_B, QUICK)).isEqualTo(1);
      assertThat(text(task)).isEqualTo(QUICK);
      hold.open();
      assertThat(text(awaitStatus(a, held, COMPLETED))).isEqualTo(HOLD);
    }
  }

  @Nested
  class Fencing {

    /**
     * A's journal write stalls inside the store, as a long pause or a network stall would stall it.
     * The write holds A's execution lock, so A's heartbeat can only owe it a renewal, which the
     * write would make once it returned; A's lease lapses meanwhile, and a read through B takes the
     * task over. The write then reaches the store, which refuses it under A's lapsed lease: the
     * zombie neither records nor settles anything, and B's run completes the task. No local lock
     * protects against such a writer; the store's fence does.
     */
    @OverEachStore
    void a_zombie_writer_cannot_overwrite_the_new_holder(String store) {
      Node a = start(store, NODE_A, MultiNodeApp.STALLED_JOURNAL + "=true");
      Node b = start(store, NODE_B);
      Gate onA = Probe.gate(NODE_A, ZOMBIE);
      Gate onB = Probe.gate(NODE_B, ZOMBIE);
      Gate journalOnA = Probe.gate(NODE_A, Probe.JOURNAL);

      String taskId = created(call(a, ZOMBIE));
      assertThat(entered(onA)).isTrue();
      onA.open();
      assertThat(entered(journalOnA)).isTrue();
      await()
          .atMost(DEADLINE)
          .pollInterval(POLL)
          .until(() -> status(get(b, taskId)), _ -> Probe.runs(NODE_B, ZOMBIE) == 1);
      assertThat(entered(onB)).isTrue();
      journalOnA.open();
      await()
          .atMost(DEADLINE)
          .pollInterval(POLL)
          .until(() -> Probe.runs(NODE_A, Probe.REFUSED_JOURNAL), refused -> refused > 0);
      String afterZombie = status(get(b, taskId));
      onB.open();
      JsonNode task = awaitStatus(b, taskId, COMPLETED);

      assertThat(afterZombie).isEqualTo(WORKING);
      assertThat(Probe.runs(NODE_A, ZOMBIE)).isEqualTo(1);
      assertThat(text(task)).isEqualTo(NODE_B);
    }

    /**
     * A FAIL-policy task whose node is lost is failed by the node that next reads it, which runs
     * none of it.
     */
    @OverEachStore
    void fail_policy_fails_the_task_on_takeover_across_nodes(String store) {
      Node a = start(store, NODE_A);
      Node b = start(store, NODE_B);
      Gate unrepeatable = Probe.gate(UNREPEATABLE);

      String taskId = created(call(a, UNREPEATABLE));
      assertThat(entered(unrepeatable)).isTrue();
      a.close();
      assertThat(unrepeatable.awaitInterrupted(DEADLINE)).isTrue();
      unrepeatable.open();
      JsonNode task;
      List<ILoggingEvent> warnings;
      try (RunnerLog log = new RunnerLog()) {
        task = awaitStatus(b, taskId, FAILED);
        warnings = log.events();
      }

      assertThat(task.get("statusMessage").asString()).isEqualTo("Task execution was lost");
      assertThat(warnings)
          .singleElement()
          .satisfies(warning -> {
            assertThat(warning.getLevel()).isEqualTo(Level.WARN);
            assertThat(warning.getFormattedMessage())
                .contains("tool 'unrepeatable'", "its takeover policy is FAIL");
          });
      assertThat(Probe.runs(NODE_A, UNREPEATABLE)).isEqualTo(1);
      assertThat(Probe.runs(NODE_B, UNREPEATABLE)).isZero();
    }
  }

  @Nested
  class Method_security {

    /**
     * Both nodes read an empty context as bob's, so a run that took its caller from the holder
     * would see bob. Node A's death leaves the task to B once its lease lapses, and only B can
     * finish it.
     */
    @OverEachStore
    void takeover_runs_with_the_rebuilt_owner(String store) {
      String stale = MultiNodeApp.STALE_CONTEXT + "=true";
      Node a = start(store, NODE_A, stale);
      Node b = start(store, NODE_B, stale);
      Gate secured = Probe.gate(SECURED);

      String taskId = created(call(a, SECURED));
      assertThat(entered(secured)).isTrue();
      a.close();
      assertThat(secured.awaitInterrupted(DEADLINE)).isTrue();
      secured.open();
      JsonNode task = awaitStatus(b, taskId, COMPLETED);

      assertThat(Probe.owner(NODE_A, SECURED)).isEqualTo(ALICE);
      assertThat(Probe.owner(NODE_B, SECURED)).isEqualTo(ALICE);
      assertThat(Probe.runs(NODE_B, SECURED)).isEqualTo(1);
      assertThat(text(task)).isEqualTo(SECURED);
    }
  }

  @Nested
  class Cancellation {

    @OverEachStore
    void cancel_on_one_node_stops_the_execution_on_the_other(String store) {
      Node a = start(store, NODE_A);
      Node b = start(store, NODE_B);
      Gate hold = Probe.gate(HOLD);
      String taskId = created(call(a, HOLD));
      assertThat(entered(hold)).isTrue();

      JsonNode ack = result(task(b, ALICE, "tasks/cancel", taskId));

      assertThat(ack.propertyNames()).containsOnly(RESULT_TYPE, "_meta");
      // How soon is pinned by TaskRunnerTest.Heartbeat_and_cancel
      // .cancel_is_seen_on_the_next_heartbeat_and_interrupts; here, that A's execution stops.
      assertThat(hold.awaitInterrupted(DEADLINE)).isTrue();
      awaitStatus(a, taskId, CANCELLED);
      awaitStatus(b, taskId, CANCELLED);
      assertThat(Probe.runs(NODE_B, HOLD)).isZero();
    }
  }

  @Nested
  class Resume {

    @OverEachStore
    void concurrent_resumes_on_two_nodes_run_once(String store) {
      Node a = start(store, NODE_A);
      Node b = start(store, NODE_B);
      String taskId = created(call(a, "ask"));
      awaitStatus(a, taskId, INPUT_REQUIRED);
      ObjectNode update = JSON.createObjectNode();
      update
          .putObject("inputResponses")
          .putObject(NAME)
          .put("action", "accept")
          .putObject("content")
          .put(NAME, "Ada");
      HttpRequest toA = taskRequest(a, ALICE, "tasks/update", taskId, update);
      HttpRequest toB = taskRequest(b, ALICE, "tasks/update", taskId, update);

      CompletableFuture<HttpResponse<String>> fromA = HTTP.sendAsync(toA, BodyHandlers.ofString());
      CompletableFuture<HttpResponse<String>> fromB = HTTP.sendAsync(toB, BodyHandlers.ofString());
      HttpResponse<String> responseA = fromA.join();
      HttpResponse<String> responseB = fromB.join();
      JsonNode task = awaitStatus(b, taskId, COMPLETED);

      assertThat(result(responseA).propertyNames()).containsOnly(RESULT_TYPE, "_meta");
      assertThat(result(responseB).propertyNames()).containsOnly(RESULT_TYPE, "_meta");
      assertThat(Probe.runs("before")).isEqualTo(1);
      // A losing resume that ran late would add a run after the task completed.
      await()
          .during(HEARTBEAT.multipliedBy(2))
          .atMost(DEADLINE)
          .pollInterval(POLL)
          .until(() -> Probe.runs(AFTER), runs -> runs == 1);
      assertThat(text(task)).isEqualTo("Hello, Ada!");
    }
  }

  @Nested
  class Ownership {

    @OverEachStore
    void another_principals_task_is_not_found_on_either_node(String store) {
      Node a = start(store, NODE_A);
      Node b = start(store, NODE_B);
      String taskId = created(call(a, QUICK));

      HttpResponse<String> onA = task(a, BOB, TASKS_GET, taskId);
      HttpResponse<String> onB = task(b, BOB, TASKS_GET, taskId);

      JsonNode error = JSON.readTree(onA.body()).get("error");
      assertThat(error.get("code").asInt()).as(onA.body()).isEqualTo(-32602);
      assertThat(onB.statusCode()).isEqualTo(onA.statusCode());
      assertThat(onB.body()).isEqualTo(onA.body());
      assertThat(status(get(b, taskId))).isIn(WORKING, COMPLETED);
    }
  }

  @Nested
  class StoreSelection {

    @Test
    void both_stores_on_the_classpath_without_a_choice_choose_redis() {
      List<String> properties = new ArrayList<>(connections());
      properties.add(MultiNodeApp.NODE_ID + "=" + NODE_A);

      new ApplicationContextRunner()
          .withUserConfiguration(MultiNodeApp.class)
          .withPropertyValues(properties.toArray(String[]::new))
          .run(context ->
              assertThat(context.getBean(TaskStore.class).getClass().getName())
                  .isEqualTo("org.jwcarman.clew.task.redis.RedisTaskStore"));
    }
  }
}
