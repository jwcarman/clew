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

package org.jwcarman.clew.engine.task.wire;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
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
import org.jwcarman.clew.api.ClewClaims;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.tool.ClewToolContext;
import org.jwcarman.clew.api.tool.TakeoverPolicy;
import org.jwcarman.clew.engine.ClewEngine;
import org.jwcarman.clew.engine.RecordingSink;
import org.jwcarman.clew.engine.RequestContext;
import org.jwcarman.clew.engine.RequestMeta;
import org.jwcarman.clew.engine.TestEngines;
import org.jwcarman.clew.engine.dispatch.MethodRegistry;
import org.jwcarman.clew.engine.jsonrpc.ErrorCodes;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcError;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcRequest;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResponse;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcResult;
import org.jwcarman.clew.engine.replay.ElicitationShapes;
import org.jwcarman.clew.engine.replay.ReplaySettings;
import org.jwcarman.clew.engine.replay.Round;
import org.jwcarman.clew.engine.task.Heartbeat;
import org.jwcarman.clew.engine.task.InMemoryTaskStore;
import org.jwcarman.clew.engine.task.Lease;
import org.jwcarman.clew.engine.task.TaskIdentity;
import org.jwcarman.clew.engine.task.TaskRecord;
import org.jwcarman.clew.engine.task.TaskRequest;
import org.jwcarman.clew.engine.task.TaskRunner;
import org.jwcarman.clew.engine.task.TaskSettings;
import org.jwcarman.clew.engine.task.TaskState;
import org.jwcarman.clew.engine.task.TaskWork;
import org.jwcarman.clew.model.server.ProtocolVersion;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class TaskHandlersTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Instant T0 = Instant.parse("2026-12-18T10:00:00Z");
  private static final Duration TTL = Duration.ofHours(1);
  private static final String ID = "task-1-000000000000000";
  private static final String OTHER = "task-2-000000000000000";
  private static final String THIRD = "task-3-000000000000000";
  private static final String ACK = "{\"resultType\":\"complete\"}";
  private static final String ELICIT =
      "{\"method\":\"elicitation/create\",\"params\":{\"mode\":\"form\",\"message\":\"Name?\","
          + "\"requestedSchema\":{\"type\":\"object\",\"properties\":{\"name\":"
          + "{\"type\":\"string\"}},\"required\":[\"name\"]}}}";
  private static final String DECLARED = "{\"extensions\":{\"io.modelcontextprotocol/tasks\":{}}}";
  private static final ObjectNode RESULT =
      (ObjectNode) JSON.readTree("{\"content\":[{\"type\":\"text\",\"text\":\"done\"}]}");

  private static final class MutableClock extends Clock {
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

  private final MutableClock clock = new MutableClock();
  private final CountingTaskStore store = new CountingTaskStore(new InMemoryTaskStore());
  private final List<Thread> threads = new CopyOnWriteArrayList<>();
  private final ThreadFactory virtualThreads = Thread.ofVirtual().factory();
  private final CountDownLatch release = new CountDownLatch(1);

  /** A heartbeat that never ticks: nothing here runs as long as its ten-second interval. */
  private final Heartbeat heartbeat = (interval, tick) -> () -> {};

  private final TaskSettings settings =
      new TaskSettings(
          TTL,
          Duration.ofSeconds(1),
          Duration.ofSeconds(30),
          Duration.ofSeconds(10),
          1_048_576,
          "node-a",
          TaskSettings.Limits.defaults());
  private final TaskRunner runner =
      new TaskRunner(
          store,
          settings,
          new Round.Services(new ElicitationShapes(JSON), JSON, JSON, ReplaySettings.DEFAULTS),
          clock,
          task -> {
            Thread thread = virtualThreads.newThread(task);
            threads.add(thread);
            return thread;
          },
          heartbeat);
  private final Function<String, TaskWork> workFor =
      tool ->
          (task, ctx) -> {
            try {
              release.await();
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
              throw new IllegalStateException("interrupted", e);
            }
            return RESULT;
          };
  private final ClewEngine engine = engine();

  private final Logger rootLogger = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

  private ClewEngine engine() {
    return engine(workFor);
  }

  private ClewEngine engine(Function<String, TaskWork> work) {
    MethodRegistry methods = new MethodRegistry();
    new TaskHandlers(store, runner, settings, work, JSON, clock).registerWith(methods);
    return TestEngines.engine(methods);
  }

  @BeforeEach
  void capture_logs() {
    logs.start();
    rootLogger.addAppender(logs);
  }

  @AfterEach
  void stop_everything() throws InterruptedException {
    release.countDown();
    runner.close();
    for (Thread thread : threads) {
      thread.join(Duration.ofSeconds(10));
    }
    rootLogger.detachAppender(logs);
    logs.stop();
  }

  /** The identity of the caller named {@code name}, or anonymous for null. */
  private static ClewIdentity identity(String name) {
    return name == null ? ClewIdentity.ANONYMOUS : new ClewIdentity(null, name, ClewClaims.NONE);
  }

  private static RequestContext ctx(String capabilities, String principal) {
    return ctxAs(capabilities, identity(principal));
  }

  private static RequestContext ctxAs(String capabilities, ClewIdentity identity) {
    return RequestContext.of(
            new RequestMeta(
                ProtocolVersion.CURRENT, (ObjectNode) JSON.readTree(capabilities), null))
        .withIdentity(identity);
  }

  private JsonRpcResponse send(String method, String params, RequestContext ctx) {
    return send(engine, method, params, ctx);
  }

  private static JsonRpcResponse send(
      ClewEngine on, String method, String params, RequestContext ctx) {
    RecordingSink sink = new RecordingSink();
    on.handle(
        new JsonRpcRequest(JSON.getNodeFactory().numberNode(7), method, JSON.readTree(params)),
        ctx,
        sink);
    assertThat(sink.responses()).hasSize(1);
    return sink.responses().get(0);
  }

  private JsonRpcResponse asAlice(String method, String params) {
    return send(method, params, ctx(DECLARED, "alice"));
  }

  private static JsonNode resultOf(JsonRpcResponse response) {
    assertThat(response).isInstanceOf(JsonRpcResult.class);
    return ((JsonRpcResult) response).result();
  }

  private static JsonRpcError errorOf(JsonRpcResponse response) {
    assertThat(response).isInstanceOf(JsonRpcError.class);
    return (JsonRpcError) response;
  }

  private static String params(String taskId) {
    return "{\"taskId\":\"" + taskId + "\"}";
  }

  private static TaskRecord taskRecord(String taskId, String principal) {
    return ownedBy(taskId, identity(principal));
  }

  private static TaskRecord ownedBy(String taskId, ClewIdentity identity) {
    TaskRequest request =
        new TaskRequest(
            "slow",
            JSON.createObjectNode(),
            JSON.createObjectNode(),
            identity.key(),
            TaskIdentity.attributes(identity, JSON),
            TakeoverPolicy.RESUME,
            T0,
            TTL);
    return TaskRecord.of(taskId, "exec-" + taskId, request, JSON.createArrayNode());
  }

  private static TaskRecord newRecord(String taskId, String principal) {
    TaskRecord base = taskRecord(taskId, principal);
    TaskRequest old = base.request();
    TaskRequest request =
        new TaskRequest(
            old.toolName(),
            old.arguments(),
            old.clientCapabilities(),
            old.owner(),
            old.attributes(),
            old.onTakeover(),
            T0.plus(TTL),
            TTL);
    return new TaskRecord(
        taskId, base.executionId(), request, base.phase(), base.journal(), null, null, 0);
  }

  private TaskRecord waitingForName() {
    TaskRecord waiting =
        taskRecord(ID, "alice")
            .awaitInput("name", JSON.readTree(ELICIT), JSON.createArrayNode(), T0);
    return store.create(waiting);
  }

  private TaskRecord stored() {
    return store.get(ID).orElseThrow();
  }

  private List<String> warnings() {
    return logs.list.stream()
        .filter(e -> e.getLevel().isGreaterOrEqual(Level.WARN))
        .map(ILoggingEvent::getFormattedMessage)
        .toList();
  }

  @Nested
  class The_extension_gate {

    @Test
    void each_task_method_needs_the_extension_and_answers_32021() {
      store.create(taskRecord(ID, "alice"));

      for (String method : List.of("tasks/get", "tasks/update", "tasks/cancel")) {
        JsonRpcError error =
            errorOf(
                send(
                    method,
                    "{\"taskId\":\"" + ID + "\",\"inputResponses\":{}}",
                    ctx("{}", "alice")));

        assertThat(error.code())
            .as(method)
            .isEqualTo(ErrorCodes.MISSING_REQUIRED_CLIENT_CAPABILITY);
        assertThat(error.data()).as(method).isEqualTo(TasksExtension.missing().data());
      }
      assertThat(stored().phase().state()).isEqualTo(TaskState.WORKING);
    }

    @Test
    void the_gate_comes_before_the_task_lookup() {
      JsonRpcError error = errorOf(send("tasks/get", params("nope"), ctx("{}", "alice")));

      assertThat(error.code()).isEqualTo(ErrorCodes.MISSING_REQUIRED_CLIENT_CAPABILITY);
    }

    @Test
    void tasks_result_and_tasks_list_are_method_not_found() {
      store.create(taskRecord(ID, "alice"));

      assertThat(errorOf(asAlice("tasks/result", params(ID))).code())
          .isEqualTo(ErrorCodes.METHOD_NOT_FOUND);
      assertThat(errorOf(asAlice("tasks/list", "{}")).code())
          .isEqualTo(ErrorCodes.METHOD_NOT_FOUND);
    }
  }

  @Nested
  class Finding_the_task {

    @Test
    void unknown_expired_and_foreign_tasks_are_indistinguishable() {
      // Both are abandoned (working, no lease), so any takeover would change them. Bob's outlives
      // the other, and is created first: the store sweeps on create, by the created task's time.
      TaskRecord bobs = store.create(newRecord("bobs-00000000000000000", "bob"));
      TaskRecord expiredOne = store.create(taskRecord("expired-00000000000000", "alice"));
      clock.advance(TTL);

      for (String method : List.of("tasks/get", "tasks/update", "tasks/cancel")) {
        String body = "{\"inputResponses\":{\"name\":{}},\"taskId\":\"%s\"}";
        JsonRpcResponse unknown = asAlice(method, body.formatted("unknown-00000000000000"));
        JsonRpcResponse expired = asAlice(method, body.formatted("expired-00000000000000"));
        JsonRpcResponse foreign = asAlice(method, body.formatted("bobs-00000000000000000"));
        JsonRpcResponse foreignAgain =
            send(method, body.formatted("bobs-00000000000000000"), ctx(DECLARED, "mallory"));

        JsonRpcError error = errorOf(unknown);
        assertThat(error.code()).as(method).isEqualTo(ErrorCodes.INVALID_PARAMS);
        assertThat(error.message()).as(method).isEqualTo("Task not found");
        assertThat(error.data()).as(method).isNull();
        assertThat(expired).as(method).isEqualTo(unknown);
        assertThat(foreign).as(method).isEqualTo(unknown);
        assertThat(foreignAgain).as(method).isEqualTo(unknown);
      }
      assertThat(warnings()).isEmpty();
      assertThat(store.get("bobs-00000000000000000")).contains(bobs);
      assertThat(store.get("expired-00000000000000")).as("unchanged").contains(expiredOne);
      assertThat(bobs.lease()).isNull();
      assertThat(threads).isEmpty();
    }

    @Test
    void an_expired_task_is_not_found() {
      store.create(taskRecord(ID, "alice"));
      clock.advance(TTL);

      JsonRpcResponse expired = asAlice("tasks/get", params(ID));

      assertThat(store.get(ID)).as("still stored").isPresent();
      assertThat(errorOf(expired).message()).isEqualTo("Task not found");
      JsonRpcResponse unknown = asAlice("tasks/get", params("unknown-00000000000000"));
      JsonRpcResponse foreign = send("tasks/get", params(ID), ctx(DECLARED, "mallory"));
      assertThat(expired).isEqualTo(unknown).isEqualTo(foreign);
    }

    @Test
    void a_foreign_update_or_cancel_changes_nothing() {
      TaskRecord waiting = waitingForName();

      JsonRpcResponse update =
          send(
              "tasks/update",
              "{\"taskId\":\"" + ID + "\",\"inputResponses\":{\"name\":{}}}",
              ctx(DECLARED, "mallory"));
      JsonRpcResponse cancel = send("tasks/cancel", params(ID), ctx(DECLARED, "mallory"));

      assertThat(errorOf(update).message()).isEqualTo("Task not found");
      assertThat(errorOf(cancel).message()).isEqualTo("Task not found");
      assertThat(stored()).isEqualTo(waiting);
    }

    @Test
    void same_subject_other_issuer_is_a_stranger() {
      ClewIdentity atA = new ClewIdentity("https://a.example", "alice", ClewClaims.NONE);
      ClewIdentity atB = new ClewIdentity("https://b.example", "alice", ClewClaims.NONE);
      TaskRecord waiting =
          store.create(
              ownedBy(ID, atA)
                  .awaitInput("name", JSON.readTree(ELICIT), JSON.createArrayNode(), T0));
      String update = "{\"taskId\":\"" + ID + "\",\"inputResponses\":{\"name\":{}}}";

      JsonRpcResponse get = send("tasks/get", params(ID), ctxAs(DECLARED, atB));
      JsonRpcResponse updated = send("tasks/update", update, ctxAs(DECLARED, atB));
      JsonRpcResponse cancel = send("tasks/cancel", params(ID), ctxAs(DECLARED, atB));
      JsonRpcResponse unknown =
          send("tasks/get", params("unknown-00000000000000"), ctxAs(DECLARED, atB));

      assertThat(get).isEqualTo(unknown);
      assertThat(errorOf(updated).message()).isEqualTo("Task not found");
      assertThat(errorOf(cancel).message()).isEqualTo("Task not found");
      assertThat(stored()).isEqualTo(waiting);
      assertThat(
              resultOf(send("tasks/get", params(ID), ctxAs(DECLARED, atA)))
                  .get("taskId")
                  .asString())
          .isEqualTo(ID);
    }

    @Test
    void an_anonymous_caller_owns_only_anonymous_tasks() {
      store.create(taskRecord(ID, null));

      JsonRpcResponse anonymous = send("tasks/get", params(ID), ctx(DECLARED, null));
      JsonRpcResponse alice = asAlice("tasks/get", params(ID));

      assertThat(resultOf(anonymous).get("taskId").asString()).isEqualTo(ID);
      assertThat(errorOf(alice).message()).isEqualTo("Task not found");
    }

    @Test
    void an_anonymous_caller_cannot_read_alices_task() {
      store.create(taskRecord(ID, "alice"));

      JsonRpcResponse anonymous = send("tasks/get", params(ID), ctx(DECLARED, null));

      assertThat(errorOf(anonymous).message()).isEqualTo("Task not found");
    }

    @Test
    void a_missing_or_empty_task_id_is_invalid_params() {
      assertThat(errorOf(asAlice("tasks/get", "{}")).code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(errorOf(asAlice("tasks/get", params(""))).code())
          .isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(errorOf(asAlice("tasks/get", "{\"taskId\":7}")).code())
          .isEqualTo(ErrorCodes.INVALID_PARAMS);
    }

    @Test
    void task_ids_are_validated() {
      store.create(taskRecord(ID, "alice"));
      String body = "{\"inputResponses\":{\"name\":{}},\"taskId\":\"%s\"}";
      String prefix = ID.substring(0, 21);
      List<String> malformed =
          List.of(
              "task-1",
              ID + "0",
              prefix + "+",
              prefix + "/",
              prefix + ".",
              prefix + "=",
              prefix + "\\u00e9",
              prefix + "\\n");

      for (String method : List.of("tasks/get", "tasks/update", "tasks/cancel")) {
        JsonRpcResponse unknown = asAlice(method, body.formatted(OTHER));
        int calls = store.calls();
        for (String taskId : malformed) {
          JsonRpcResponse response = asAlice(method, body.formatted(taskId));

          assertThat(response).as(method + " " + taskId).isEqualTo(unknown);
        }
        assertThat(store.calls()).as(method).isEqualTo(calls);
      }
      assertThat(errorOf(asAlice("tasks/get", params(OTHER))).message())
          .isEqualTo("Task not found");
      assertThat(resultOf(asAlice("tasks/get", params(ID))).get("taskId").asString()).isEqualTo(ID);
    }

    @Test
    void a_task_stays_readable_for_its_whole_ttl() {
      store.create(taskRecord(ID, "alice"));

      clock.advance(TTL.minusMillis(1));
      assertThat(resultOf(asAlice("tasks/get", params(ID))).get("status").asString())
          .isEqualTo("working");

      clock.advance(Duration.ofMillis(1));
      assertThat(errorOf(asAlice("tasks/get", params(ID))).message()).isEqualTo("Task not found");
    }
  }

  @Nested
  class Get {

    @Test
    void get_is_complete_typed_and_never_carries_request_state() {
      store.create(taskRecord(ID, "alice"));

      JsonNode result = resultOf(asAlice("tasks/get", params(ID)));

      assertThat(result.get("resultType").asString()).isEqualTo("complete");
      assertThat(result.get("taskId").asString()).isEqualTo(ID);
      assertThat(result.get("status").asString()).isEqualTo("working");
      assertThat(result.has("requestState")).isFalse();
      assertThat(result.has("inputRequests")).isFalse();
    }

    @Test
    void an_input_required_task_carries_its_pending_request() {
      waitingForName();

      JsonNode result = resultOf(asAlice("tasks/get", params(ID)));

      assertThat(result.get("status").asString()).isEqualTo("input_required");
      assertThat(result.get("inputRequests").has("name")).isTrue();
      assertThat(result.has("requestState")).isFalse();
    }

    @Test
    void a_failed_task_shows_its_errors_message_as_status() {
      ObjectNode error = JSON.createObjectNode();
      error.put("code", -32602);
      error.put("message", "Invalid input response 'name'");
      store.create(taskRecord(ID, "alice").settle(TaskState.FAILED, error, T0));

      JsonNode result = resultOf(asAlice("tasks/get", params(ID)));

      assertThat(result.get("status").asString()).isEqualTo("failed");
      assertThat(result.get("statusMessage").asString()).isEqualTo("Invalid input response 'name'");
    }

    @Test
    void get_answers_with_the_state_it_read_even_when_it_takes_the_task_over() {
      TaskRecord abandoned =
          taskRecord(ID, "alice")
              .withLease(new Lease("node-gone", T0.plus(Duration.ofSeconds(30)), "token"));
      store.create(abandoned);
      clock.advance(Duration.ofSeconds(31));

      JsonNode result = resultOf(asAlice("tasks/get", params(ID)));

      assertThat(result.get("status").asString()).isEqualTo("working");
      assertThat(stored().lease().owner()).isEqualTo("node-a");
    }
  }

  @Nested
  class Update {

    @Test
    void a_node_without_the_tool_leaves_the_task() {
      AtomicInteger asked = new AtomicInteger();
      ClewEngine without =
          engine(tool -> {
            asked.incrementAndGet();
            return null;
          });
      waitingForName();
      TaskRecord abandoned =
          store.create(
              taskRecord(OTHER, "alice")
                  .withLease(new Lease("node-gone", T0.plus(Duration.ofSeconds(30)), "token")));
      TaskRecord parked = store.create(taskRecord(THIRD, "alice"));
      clock.advance(Duration.ofSeconds(31));
      int writes = store.writes();

      JsonRpcResponse update =
          send(
              without,
              "tasks/update",
              "{\"taskId\":\""
                  + ID
                  + "\",\"inputResponses\":{\"name\":{\"action\":\"accept\","
                  + "\"content\":{\"name\":\"Ada\"}}}}",
              ctx(DECLARED, "alice"));
      TaskRecord answered = stored();
      JsonRpcResponse getAnswered = send(without, "tasks/get", params(ID), ctx(DECLARED, "alice"));
      JsonRpcResponse getAbandoned =
          send(without, "tasks/get", params(OTHER), ctx(DECLARED, "alice"));
      JsonRpcResponse getParked = send(without, "tasks/get", params(THIRD), ctx(DECLARED, "alice"));

      // The answer is kept, with no lease, as a full node keeps it; nothing else is written.
      assertThat(resultOf(update)).isEqualTo(JSON.readTree(ACK));
      assertThat(answered.phase().state()).isEqualTo(TaskState.WORKING);
      assertThat(answered.lease()).isNull();
      assertThat(answered.input().inputResponses().has("name")).isTrue();
      assertThat(store.writes()).isEqualTo(writes + 1);
      assertThat(resultOf(getAnswered).get("status").asString()).isEqualTo("working");
      assertThat(resultOf(getAbandoned).get("status").asString()).isEqualTo("working");
      assertThat(resultOf(getParked).get("status").asString()).isEqualTo("working");
      assertThat(asked).hasValue(4);
      assertThat(stored()).isEqualTo(answered);
      assertThat(store.get(OTHER)).contains(abandoned);
      assertThat(store.get(THIRD)).contains(parked);
      assertThat(threads).isEmpty();
      assertThat(warnings()).isEmpty();
    }

    @Test
    void a_node_that_has_the_tool_claims_the_answered_task_on_its_next_read() {
      ClewEngine without = engine(tool -> null);
      waitingForName();
      send(
          without,
          "tasks/update",
          "{\"taskId\":\""
              + ID
              + "\",\"inputResponses\":{\"name\":{\"action\":\"accept\","
              + "\"content\":{\"name\":\"Ada\"}}}}",
          ctx(DECLARED, "alice"));

      asAlice("tasks/get", params(ID));

      assertThat(stored().lease().owner()).isEqualTo("node-a");
      assertThat(stored().input().inputResponses().has("name")).isTrue();
      assertThat(threads).hasSize(1);
    }

    @Test
    void update_with_the_pending_key_acks_and_resumes() {
      waitingForName();

      JsonNode ack =
          resultOf(
              asAlice(
                  "tasks/update",
                  "{\"taskId\":\""
                      + ID
                      + "\",\"inputResponses\":{\"name\":{\"action\":\"accept\","
                      + "\"content\":{\"name\":\"Ada\"}}}}"));

      assertThat(ack).isEqualTo(JSON.readTree("{\"resultType\":\"complete\"}"));
      assertThat(stored().phase().state()).isEqualTo(TaskState.WORKING);
      assertThat(stored().lease().owner()).isEqualTo("node-a");
      assertThat(stored().input().inputResponses().has("name")).isTrue();
    }

    @Test
    void update_stores_only_the_pending_keys_response() {
      waitingForName();

      asAlice(
          "tasks/update",
          "{\"taskId\":\""
              + ID
              + "\",\"inputResponses\":{\"name\":{\"action\":\"accept\"},"
              + "\"extra\":{\"action\":\"accept\"}}}");

      assertThat(stored().input().inputResponses().propertyNames()).containsExactly("name");
    }

    @Test
    void update_with_other_keys_acks_and_changes_nothing() {
      TaskRecord waiting = waitingForName();

      JsonNode ack =
          resultOf(
              asAlice(
                  "tasks/update",
                  "{\"taskId\":\""
                      + ID
                      + "\",\"inputResponses\":"
                      + "{\"other\":{\"action\":\"accept\"}}}"));

      assertThat(ack).isEqualTo(JSON.readTree("{\"resultType\":\"complete\"}"));
      assertThat(stored()).isEqualTo(waiting);
    }

    @Test
    void update_of_a_working_task_acks_and_changes_nothing() {
      TaskRecord working =
          store.create(
              taskRecord(ID, "alice")
                  .withLease(new Lease("node-b", T0.plus(Duration.ofSeconds(30)), "token")));

      JsonNode ack =
          resultOf(asAlice("tasks/update", "{\"taskId\":\"" + ID + "\",\"inputResponses\":{}}"));

      assertThat(ack).isEqualTo(JSON.readTree("{\"resultType\":\"complete\"}"));
      assertThat(stored()).isEqualTo(working);
    }

    @Test
    void input_responses_must_be_an_object() {
      waitingForName();

      JsonRpcError missing = errorOf(asAlice("tasks/update", params(ID)));
      JsonRpcError wrong =
          errorOf(asAlice("tasks/update", "{\"taskId\":\"" + ID + "\",\"inputResponses\":[]}"));

      assertThat(missing.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
      assertThat(wrong.code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
    }
  }

  @Nested
  class Cancel {

    @Test
    void a_cancel_on_the_holding_node_stops_at_once() throws InterruptedException {
      CountDownLatch started = new CountDownLatch(1);
      AtomicReference<ClewToolContext> context = new AtomicReference<>();
      AtomicBoolean interrupted = new AtomicBoolean();
      TaskRecord task =
          store.create(
              taskRecord(ID, "alice")
                  .withLease(new Lease("node-a", T0.plus(Duration.ofSeconds(30)), "token")));
      runner.start(
          task,
          (t, ctx) -> {
            context.set(ctx);
            started.countDown();
            try {
              release.await();
            } catch (InterruptedException _) {
              interrupted.set(true);
            }
            return RESULT;
          });
      started.await();

      JsonRpcResponse ack = asAlice("tasks/cancel", params(ID));

      // No heartbeat has run: the cancel itself stopped the execution here.
      assertThat(context.get().isCancelled()).isTrue();
      threads.getFirst().join();
      assertThat(interrupted).isTrue();
      assertThat(resultOf(ack)).isEqualTo(JSON.readTree(ACK));
      assertThat(stored().phase().state()).isEqualTo(TaskState.CANCELLED);
      assertThat(stored().phase().outcome()).isNull();
    }

    @Test
    void cancel_acks_and_get_shows_cancelled() {
      store.create(taskRecord(ID, "alice"));

      JsonNode ack = resultOf(asAlice("tasks/cancel", params(ID)));

      assertThat(ack).isEqualTo(JSON.readTree("{\"resultType\":\"complete\"}"));
      assertThat(resultOf(asAlice("tasks/get", params(ID))).get("status").asString())
          .isEqualTo("cancelled");
    }

    @Test
    void cancel_of_a_terminal_task_is_the_same_ack() {
      store.create(taskRecord(ID, "alice").settle(TaskState.COMPLETED, RESULT, T0));

      JsonNode ack = resultOf(asAlice("tasks/cancel", params(ID)));

      assertThat(ack).isEqualTo(JSON.readTree("{\"resultType\":\"complete\"}"));
      JsonNode got = resultOf(asAlice("tasks/get", params(ID)));
      assertThat(got.get("status").asString()).isEqualTo("completed");
      assertThat(got.get("result")).isEqualTo(RESULT);
    }
  }
}
