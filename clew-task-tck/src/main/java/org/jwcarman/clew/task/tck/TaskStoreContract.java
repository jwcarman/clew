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
package org.jwcarman.clew.task.tck;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.ClewIdentity;
import org.jwcarman.clew.api.TakeoverPolicy;
import org.jwcarman.clew.engine.jsonrpc.JsonRpcCodec;
import org.jwcarman.clew.engine.task.ActiveCounts;
import org.jwcarman.clew.engine.task.Lease;
import org.jwcarman.clew.engine.task.TaskIdentity;
import org.jwcarman.clew.engine.task.TaskInput;
import org.jwcarman.clew.engine.task.TaskJson;
import org.jwcarman.clew.engine.task.TaskPhase;
import org.jwcarman.clew.engine.task.TaskRecord;
import org.jwcarman.clew.engine.task.TaskRequest;
import org.jwcarman.clew.engine.task.TaskState;
import org.jwcarman.clew.engine.task.TaskStore;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * The contract every {@link TaskStore} must pass. A test class extends it and supplies a fresh,
 * empty store; JUnit runs the nested groups below against that store.
 *
 * <p>Each guarded operation is checked three ways: with its guard holding, the effect is applied
 * and read back; with each condition of its guard failing on its own, nothing changes; and on an
 * unknown task, nothing happens. The expected effect is the matching {@link TaskRecord} transition.
 *
 * <p>Records are compared by content: scalars with {@code equals}, trees through {@link
 * TaskJson#write}, because a durable store hands back decoded trees whose node kinds may differ
 * from the ones that went in.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
public abstract class TaskStoreContract {

  private static final String TASK_ID = "task-1";
  private static final JsonMapper WIRE = JsonRpcCodec.wireMapper();

  /** An integral claim beyond {@code Long}'s range. */
  private static final BigInteger HUGE = new BigInteger("123456789012345678901234567890");

  private static final String UNKNOWN = "nobody";
  private static final String TASK_ID_MESSAGE_PREFIX = "Task already exists: ";
  private static final String ALICE = "alice";
  private static final String BOB = "bob";
  private static final String NODE_A = "node-a";
  private static final String NODE_B = "node-b";
  private static final String KEY = "name";
  private static final String OTHER_KEY = "other";
  private static final String ANSWER = "answer";
  private static final String STATUS = "halfway";
  private static final String LOST = "lost";
  private static final String STEP = "step";
  private static final String ASKED = "asked";
  private static final String TWO = "two";
  private static final String NODE_PREFIX = "node-";
  private static final String EMPTY = "";
  private static final String ANONYMOUS_TASK_ID = "task-anonymous";
  private static final Duration TTL = Duration.ofHours(1);
  private static final long EXPIRY_SECONDS = TTL.toSeconds();
  private static final Duration TIMEOUT = Duration.ofSeconds(30);

  private Instant start;

  /**
   * Returns the store under test: fresh and empty for every test, and the same instance on every
   * call within one test.
   */
  protected abstract TaskStore store();

  /**
   * Returns the clock the contract builds its records from; the system UTC clock by default. An
   * override must return the very clock the store under test uses: a store may judge expiry on
   * reads by its own clock (the JDBC store does), so tasks built from another clock may read as
   * expired, or not, when the contract expects otherwise.
   */
  protected Clock clock() {
    return Clock.systemUTC();
  }

  /**
   * Runs the store's sweep of expired tasks now, as it runs on its own: a store that deletes
   * expired tasks in the background, or on some later operation, triggers that here; one whose
   * backend expires them by itself (Redis key expiry) has nothing to do. {@code
   * the_sweep_keeps_live_tasks} calls it after storing an expired task and live ones.
   */
  protected abstract void sweep();

  /** When the test's tasks were created, read once from {@link #clock()}. */
  private Instant start() {
    if (start == null) {
      start = clock().instant().truncatedTo(ChronoUnit.MILLIS);
    }
    return start;
  }

  /** The instant {@code seconds} after the tasks were created. */
  private Instant at(long seconds) {
    return start().plusSeconds(seconds);
  }

  /** A lease, built as a store builds one. */
  private static Lease lease(String owner, Instant expiresAt) {
    return Lease.builder().owner(owner).expiresAt(expiresAt).build();
  }

  /** A phase, built as a store builds one. */
  private static TaskPhase phase(
      TaskState state, String statusMessage, Instant lastUpdatedAt, JsonNode outcome) {
    return TaskPhase.builder()
        .state(state)
        .statusMessage(statusMessage)
        .lastUpdatedAt(lastUpdatedAt)
        .outcome(outcome)
        .build();
  }

  /** Active counts, built as a store builds them. */
  private static ActiveCounts counts(long owner, long total) {
    return ActiveCounts.builder().owner(owner).total(total).build();
  }

  private Lease own() {
    return lease(NODE_A, at(30));
  }

  private Lease other() {
    return lease(NODE_B, at(30));
  }

  private Lease next() {
    return lease(NODE_A, at(40));
  }

  /** A working task with no lease, started once, whose attributes hold {@link #attributes()}. */
  private TaskRecord working(String taskId, String owner) {
    ObjectNode arguments = JsonNodeFactory.instance.objectNode();
    arguments.putObject("nested").putArray("items").add(1).add(TWO).add(1.10);
    ObjectNode capabilities = JsonNodeFactory.instance.objectNode();
    capabilities.putObject("elicitation");
    TaskRequest request =
        TaskRequest.builder()
            .toolName("slow")
            .arguments(arguments)
            .clientCapabilities(capabilities)
            .owner(owner)
            .attributes(attributes())
            .onTakeover(TakeoverPolicy.RESUME)
            .createdAt(start())
            .ttl(TTL)
            .build();
    ArrayNode journal = JsonNodeFactory.instance.arrayNode();
    journal.addObject().put(STEP, "one");
    return TaskRecord.builder()
        .taskId(taskId)
        .executionId("exec-" + taskId)
        .request(request)
        .phase(phase(TaskState.WORKING, null, request.createdAt(), null))
        .journal(journal)
        .attempts(1)
        .build();
  }

  /** Attributes with nested objects, arrays, numbers, booleans, null, and text beyond ASCII. */
  private static ObjectNode attributes() {
    ObjectNode attributes = JsonNodeFactory.instance.objectNode();
    ObjectNode identity = attributes.putObject("identity");
    identity.put("issuer", "https://issuer.example");
    identity.put("subject", "Zoë 李 \uD83D\uDE80");
    identity.putArray("scopes").add("tasks:read").add("tasks:write");
    ObjectNode claims = identity.putObject("claims");
    claims.put("level", 3).put("ratio", 0.250).putNull("none").put("admin", false);
    claims.putArray("nested").addArray().add(1).addObject().put("ключ", "значение");
    attributes.put("", "empty key");
    return attributes;
  }

  private TaskRecord working(String taskId) {
    return working(taskId, ALICE);
  }

  /** A working task with a status message and the given lease. */
  private TaskRecord leased(Lease lease) {
    TaskRecord task = working(TASK_ID).withLease(lease);
    return task.withPhase(phase(TaskState.WORKING, STATUS, at(1), null));
  }

  /** A task waiting for input under {@code key}, with no lease. */
  private TaskRecord waiting(String taskId, String owner, String key) {
    return working(taskId, owner).awaitInput(key, pendingRequest(), journal(ASKED), at(2));
  }

  /** A task waiting for input under {@code key}, with no lease. */
  private TaskRecord waiting(String owner, String key) {
    return waiting(TASK_ID, owner, key);
  }

  private TaskRecord waiting() {
    return waiting(ALICE, KEY);
  }

  /**
   * A task resumed with the answer to its pending key, under {@code lease}, or with none: parked,
   * waiting for a node with room to claim it.
   */
  private TaskRecord resumed(Lease lease) {
    return waiting().resume(responses(KEY), lease, at(3));
  }

  private static ObjectNode pendingRequest() {
    ObjectNode request = JsonNodeFactory.instance.objectNode();
    request.put("method", "elicitation/create");
    request.putObject("params").put("message", "Your name?");
    return request;
  }

  private static ArrayNode journal(String step) {
    ArrayNode journal = JsonNodeFactory.instance.arrayNode();
    journal.addObject().put(STEP, "one");
    journal.addObject().put(STEP, step).put("value", 2.50);
    return journal;
  }

  private static ObjectNode responses(String key) {
    ObjectNode responses = JsonNodeFactory.instance.objectNode();
    responses.putObject(key).put("action", "accept").putObject("content").put(KEY, "Ada");
    return responses;
  }

  private static JsonNode result() {
    ObjectNode result = JsonNodeFactory.instance.objectNode();
    result.putArray("content").addObject().put("type", "text").put("text", "done");
    result.put(ANSWER, 1.50);
    return result;
  }

  private static JsonNode error() {
    return JsonNodeFactory.instance.objectNode().put("code", -32603).put("message", LOST);
  }

  /**
   * The content of a record: its scalar parts as they are, which compare with {@code equals}, and
   * its trees as {@link TaskJson} text, which does not depend on the node kinds.
   */
  private static List<Object> content(TaskRecord task) {
    TaskRequest request = task.request();
    TaskPhase phase = task.phase();
    TaskInput input = task.input();
    List<Object> content = new ArrayList<>();
    content.add(task.taskId());
    content.add(task.executionId());
    content.add(request.toolName());
    content.add(tree(request.arguments()));
    content.add(tree(request.clientCapabilities()));
    content.add(request.owner());
    content.add(tree(request.attributes()));
    content.add(request.onTakeover());
    content.add(request.createdAt());
    content.add(request.ttl());
    content.add(phase.state());
    content.add(phase.statusMessage());
    content.add(phase.lastUpdatedAt());
    content.add(tree(phase.outcome()));
    content.add(tree(task.journal()));
    content.add(input == null ? null : input.pendingKey());
    content.add(input == null ? null : tree(input.pendingRequest()));
    content.add(input == null ? null : tree(input.inputResponses()));
    content.add(task.lease());
    content.add(task.attempts());
    return content;
  }

  private static String tree(JsonNode tree) {
    return tree == null ? null : TaskJson.write(tree);
  }

  /** Stores the task and returns it. */
  private TaskRecord stored(TaskRecord task) {
    return store().create(task);
  }

  /** Asserts the store holds a task with the content of {@code expected}. */
  private void assertStored(TaskRecord expected) {
    assertThat(store().get(expected.taskId()))
        .map(TaskStoreContract::content)
        .contains(content(expected));
  }

  /** Asserts that {@code result} is present with the content of {@code expected}, as stored. */
  private void assertApplied(Optional<TaskRecord> result, TaskRecord expected) {
    assertThat(result).map(TaskStoreContract::content).contains(content(expected));
    assertStored(expected);
  }

  private static <T> List<T> runConcurrently(int threads, Callable<T> work) {
    ExecutorService executor = Executors.newFixedThreadPool(threads);
    try {
      CountDownLatch go = new CountDownLatch(1);
      List<Future<T>> futures = new ArrayList<>();
      for (int i = 0; i < threads; i++) {
        futures.add(
            executor.submit(() -> {
              go.await();
              return work.call();
            }));
      }
      go.countDown();
      List<T> results = new ArrayList<>();
      for (Future<T> future : futures) {
        results.add(future.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS));
      }
      return results;
    } catch (ExecutionException | TimeoutException e) {
      throw new AssertionError("A concurrent task failed", e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new AssertionError("Interrupted while waiting for concurrent tasks", e);
    } finally {
      executor.shutdownNow();
    }
  }

  /** The behaviour of {@link TaskStore#create}. */
  @Nested
  class Create {

    /** A created task is returned by the very next read. */
    @Test
    void a_created_task_is_readable_at_once() {
      TaskRecord task = working(TASK_ID);

      store().create(task);

      assertStored(task);
    }

    /** Creating an ID that exists fails and names the task by its short ID, never the whole ID. */
    @Test
    void creating_an_existing_id_fails() {
      TaskStore store = store();
      String taskId = "abcdefgh_IJKLMNOP-0123";
      store.create(working(taskId));
      TaskRecord again = working(taskId);

      assertThatThrownBy(() -> store.create(again))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage(TASK_ID_MESSAGE_PREFIX + "abcdefgh");
    }

    /** A failed create leaves the first task in place. */
    @Test
    void a_failed_create_leaves_the_first_task_in_place() {
      TaskStore store = store();
      TaskRecord first = store.create(working(TASK_ID));
      TaskRecord again = leased(own());

      assertThatThrownBy(() -> store.create(again)).isInstanceOf(IllegalStateException.class);

      assertStored(first);
    }

    /** Create returns the record it was given. */
    @Test
    void create_returns_the_record_given() {
      TaskRecord task = waiting();

      TaskRecord created = store().create(task);

      assertThat(content(created)).isEqualTo(content(task));
    }

    /** An empty owner is an owner, stored as itself and never as anonymous. */
    @Test
    void an_empty_owner_is_stored_as_itself() {
      TaskRecord task = working(TASK_ID, EMPTY);

      store().create(task);

      assertStored(task);
      assertThat(store().get(TASK_ID)).map(read -> read.request().owner()).contains(EMPTY);
    }

    /** An empty status message is stored as itself, not as none. */
    @Test
    void an_empty_status_message_is_stored_as_itself() {
      TaskRecord task = working(TASK_ID).withPhase(phase(TaskState.WORKING, EMPTY, at(1), null));

      store().create(task);

      assertStored(task);
      assertThat(store().get(TASK_ID)).map(read -> read.phase().statusMessage()).contains(EMPTY);
    }

    /** Every part of a record survives, the input and the lease included. */
    @Test
    void every_part_of_a_record_is_stored() {
      TaskRecord task = waiting(null, KEY).resume(responses(KEY), own(), at(3)).withAttempts(4);

      store().create(task);

      assertStored(task);
    }
  }

  /** The request's attributes are stored and handed back untouched. */
  @Nested
  class Attributes {

    /**
     * Nested objects, arrays, integers and fractions, booleans, null, an empty key, and text beyond
     * ASCII (accents, CJK, Cyrillic, an emoji outside the Basic Multilingual Plane) come back as
     * they went in.
     */
    @Test
    void attributes_round_trip() {
      TaskRecord task = working(TASK_ID);

      store().create(task);

      TaskRecord read = store().get(TASK_ID).orElseThrow();
      assertThat(tree(read.request().attributes())).isEqualTo(tree(attributes()));
      assertThat(read.request().attributes().get("identity").get("subject").asString())
          .isEqualTo("Zoë 李 \uD83D\uDE80");
      assertStored(task);
    }

    /**
     * A task created by a caller with an issuer and claims gives that caller back, claims and all,
     * as the runner rebuilds it from the stored owner and attributes, each claim in its kind: an
     * integer beyond {@code Long} stays a {@code BigInteger} and a whole {@code Double} such as
     * {@code 2.0} stays a {@code Double}. An anonymous task gives back the anonymous caller.
     */
    @Test
    void a_task_sees_the_callers_issuer_and_claims() {
      ClewIdentity caller =
          new ClewIdentity(
              "https://issuer.example",
              "Zoë 李 \"1\",[x]",
              Map.of(
                  "email",
                  "z@example.com",
                  "level",
                  3L,
                  "big",
                  5_000_000_000L,
                  "score",
                  0.25,
                  "admin",
                  true,
                  "groups",
                  List.of("a"),
                  "huge",
                  HUGE,
                  "whole",
                  2.0));
      TaskRecord working = working(TASK_ID, caller.key());
      TaskRequest request =
          working.request().toBuilder().attributes(TaskIdentity.attributes(caller, WIRE)).build();
      TaskRecord anonymous = working(ANONYMOUS_TASK_ID, null);
      TaskRequest anonymousRequest =
          anonymous.request().toBuilder()
              .attributes(TaskIdentity.attributes(ClewIdentity.ANONYMOUS, WIRE))
              .build();

      store().create(working.toBuilder().request(request).build());
      store().create(anonymous.toBuilder().request(anonymousRequest).build());

      TaskRequest read = store().get(TASK_ID).orElseThrow().request();
      assertThat(read.owner()).isEqualTo(caller.key());
      assertThat(TaskIdentity.of(read)).isEqualTo(caller);
      assertThat(TaskIdentity.of(read).claims()).isEqualTo(caller.claims());
      assertThat(TaskIdentity.of(read).claims().get("big")).isInstanceOf(Long.class);
      assertThat(TaskIdentity.of(read).claims().get("score")).isInstanceOf(Double.class);
      assertThat(TaskIdentity.of(read).claims().get("huge")).isEqualTo(HUGE);
      assertThat(TaskIdentity.of(read).claims().get("whole")).isInstanceOf(Double.class);
      assertThat(TaskIdentity.of(read).claims().get("whole")).isEqualTo(2.0);
      assertThat(TaskIdentity.of(store().get(ANONYMOUS_TASK_ID).orElseThrow().request()))
          .isSameAs(ClewIdentity.ANONYMOUS);
    }

    /** Empty attributes come back empty, never as none. */
    @Test
    void empty_attributes_come_back_empty() {
      TaskRecord working = working(TASK_ID);
      TaskRequest request = working.request();
      TaskRequest bare =
          request.toBuilder().attributes(JsonNodeFactory.instance.objectNode()).build();
      TaskRecord task = working.toBuilder().request(bare).attempts(0).build();

      store().create(task);

      assertStored(task);
      assertThat(store().get(TASK_ID).orElseThrow().request().attributes()).isEmpty();
    }

    /** Every operation that changes a task leaves its attributes as they were. */
    @Test
    void no_operation_changes_the_attributes() {
      TaskStore store = store();
      store.create(waiting());
      store.resume(TASK_ID, ALICE, responses(KEY), own(), at(10));
      store.recordJournal(TASK_ID, own(), journal(TWO));
      store.renewLease(TASK_ID, own(), next());
      store.releaseLease(TASK_ID, next(), at(11));
      store.claim(TASK_ID, own(), at(11));
      store.settle(TASK_ID, own(), TaskState.COMPLETED, result(), at(12));

      TaskRecord read = store.get(TASK_ID).orElseThrow();
      assertThat(read.phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(tree(read.request().attributes())).isEqualTo(tree(attributes()));
    }
  }

  /** The behaviour of {@link TaskStore#get}. */
  @Nested
  class Get {

    /** An ID nobody created reads as empty. */
    @Test
    void an_unknown_id_is_empty() {
      assertThat(store().get(UNKNOWN)).isEmpty();
    }

    /** A read returns the record that was stored. */
    @Test
    void a_read_returns_the_stored_record() {
      TaskRecord task = stored(leased(own()));

      Optional<TaskRecord> read = store().get(TASK_ID);

      assertThat(read).map(TaskStoreContract::content).contains(content(task));
    }
  }

  /** The behaviour of {@link TaskStore#claim}. */
  @Nested
  class Claim {

    private final Lease claim = lease(NODE_B, at(60));

    /** A working task with no lease is claimed, and its phase is touched. */
    @Test
    void a_working_task_with_no_lease_is_claimed() {
      TaskRecord before = stored(working(TASK_ID));

      Optional<TaskRecord> after = store().claim(TASK_ID, claim, at(5));

      assertApplied(after, before.claim(claim, at(5)));
    }

    /**
     * Each claim that replaces an expired lease counts one more attempt, and the count survives
     * every other operation.
     */
    @Test
    void claim_increments_attempts() {
      TaskStore store = store();
      store.create(working(TASK_ID).withAttempts(0).withLease(other()));

      TaskRecord first = store.claim(TASK_ID, own(), at(30)).orElseThrow();
      assertThat(first.attempts()).isEqualTo(1);
      assertThat(store.recordJournal(TASK_ID, own(), journal(TWO))).isTrue();
      assertThat(store.reportStatus(TASK_ID, own(), STATUS, at(6))).isTrue();
      TaskRecord second = store.claim(TASK_ID, claim, at(30)).orElseThrow();

      assertThat(second.attempts()).isEqualTo(2);
      assertThat(store.get(TASK_ID)).map(TaskRecord::attempts).contains(2);
    }

    /** Taking over a lease that has expired counts one more attempt: its execution was lost. */
    @Test
    void taking_over_an_expired_lease_counts_an_attempt() {
      TaskRecord before = stored(leased(own()));

      TaskRecord after = store().claim(TASK_ID, claim, at(30)).orElseThrow();

      assertThat(after.attempts()).isEqualTo(before.attempts() + 1);
      assertStored(before.claim(claim, at(30)));
    }

    /** A task parked on a full node before it ever ran has no lease; claiming it counts nothing. */
    @Test
    void a_parked_task_that_never_ran_does_not_count_an_attempt() {
      TaskRecord parked = stored(working(TASK_ID));

      TaskRecord after = store().claim(TASK_ID, claim, at(5)).orElseThrow();

      assertThat(after.attempts()).isEqualTo(parked.attempts());
      assertStored(parked.claim(claim, at(5)));
    }

    /**
     * A task the client answered after an input round, resumed with no lease on a full node, is
     * ordinary progress: claiming it counts nothing.
     */
    @Test
    void resuming_after_input_does_not_count_an_attempt() {
      TaskRecord waiting = stored(waiting());
      TaskRecord resumed =
          store().resume(TASK_ID, ALICE, responses(KEY), null, at(3)).orElseThrow();

      TaskRecord after = store().claim(TASK_ID, claim, at(5)).orElseThrow();

      assertThat(resumed.attempts()).isEqualTo(waiting.attempts());
      assertThat(after.attempts()).isEqualTo(waiting.attempts());
      assertThat(store().get(TASK_ID)).map(TaskRecord::attempts).contains(waiting.attempts());
    }

    /** A claim that does not apply counts no attempt. */
    @Test
    void a_refused_claim_counts_no_attempt() {
      TaskRecord before = stored(leased(own()));

      assertThat(store().claim(TASK_ID, claim, at(29))).isEmpty();

      assertStored(before);
      assertThat(store().get(TASK_ID)).map(TaskRecord::attempts).contains(before.attempts());
    }

    /** A lease that ends at {@code now} has expired, so the task is claimed. */
    @Test
    void a_working_task_whose_lease_has_expired_is_claimed() {
      TaskRecord before = stored(leased(own()));

      Optional<TaskRecord> after = store().claim(TASK_ID, claim, at(30));

      assertApplied(after, before.claim(claim, at(30)));
    }

    /** A parked task that was resumed with an answer is claimed, and keeps its answer. */
    @Test
    void a_parked_resumed_task_is_claimed_with_its_answer() {
      TaskRecord before = stored(resumed(null));

      Optional<TaskRecord> after = store().claim(TASK_ID, claim, at(5));

      TaskRecord expected = before.claim(claim, at(5));
      assertApplied(after, expected);
      assertThat(expected.input().inputResponses().has(KEY)).isTrue();
    }

    /** A resumed task whose lease has expired is claimed, and keeps its answer. */
    @Test
    void a_resumed_task_whose_lease_has_expired_is_claimed_with_its_answer() {
      TaskRecord before = stored(resumed(own()));

      Optional<TaskRecord> after = store().claim(TASK_ID, claim, at(30));

      TaskRecord expected = before.claim(claim, at(30));
      assertApplied(after, expected);
      assertThat(expected.input().inputResponses().has(KEY)).isTrue();
    }

    /** A live lease keeps the task where it is. */
    @Test
    void a_live_lease_is_not_claimed() {
      TaskRecord before = stored(leased(own()));

      assertThat(store().claim(TASK_ID, claim, at(29))).isEmpty();

      assertStored(before);
    }

    /** Only a working task is claimed. */
    @Test
    void a_task_that_is_not_working_is_not_claimed() {
      TaskRecord before = stored(waiting());

      assertThat(store().claim(TASK_ID, claim, at(5))).isEmpty();

      assertStored(before);
    }

    /** An expired task is not claimed. */
    @Test
    void an_expired_task_is_not_claimed() {
      TaskRecord before = stored(working(TASK_ID));

      assertThat(store().claim(TASK_ID, claim, at(EXPIRY_SECONDS))).isEmpty();

      assertStored(before);
    }

    /** Claiming an unknown task changes nothing. */
    @Test
    void an_unknown_task_is_not_claimed() {
      assertThat(store().claim(UNKNOWN, claim, at(5))).isEmpty();
      assertThat(store().get(UNKNOWN)).isEmpty();
    }
  }

  /** The behaviour of {@link TaskStore#failAbandoned}. */
  @Nested
  class Fail_abandoned {

    /**
     * A working task with no lease is waiting for a node with room: no execution ran under a lease,
     * so none was lost, and it does not fail.
     */
    @Test
    void a_working_task_with_no_lease_is_not_failed() {
      TaskRecord before = stored(leased(own()).withLease(null));

      Optional<TaskRecord> after = store().failAbandoned(TASK_ID, error(), at(5));

      assertThat(after).isEmpty();
      assertStored(before);
    }

    /** A parked task that was resumed with an answer is not failed, and keeps its answer. */
    @Test
    void a_parked_resumed_task_is_not_failed_and_keeps_its_answer() {
      TaskRecord before = stored(resumed(null));

      assertThat(store().failAbandoned(TASK_ID, error(), at(5))).isEmpty();

      assertStored(before);
    }

    /** A resumed task whose lease has expired fails, and its input is cleared. */
    @Test
    void a_resumed_task_whose_lease_has_expired_fails_and_its_input_is_cleared() {
      TaskRecord before = stored(resumed(own()));

      Optional<TaskRecord> after = store().failAbandoned(TASK_ID, error(), at(30));

      TaskRecord expected = before.settle(TaskState.FAILED, error(), at(30));
      assertApplied(after, expected);
      assertThat(expected.input()).isNull();
    }

    /** The failed task's status message becomes its error's message. */
    @Test
    void the_failed_task_takes_its_errors_message_as_status() {
      stored(leased(own()));

      Optional<TaskRecord> after = store().failAbandoned(TASK_ID, error(), at(30));

      assertThat(after).map(task -> task.phase().statusMessage()).contains(LOST);
      assertThat(store().get(TASK_ID)).map(task -> task.phase().statusMessage()).contains(LOST);
    }

    /** A working task whose lease has expired fails, and the lease is cleared. */
    @Test
    void a_working_task_whose_lease_has_expired_fails() {
      TaskRecord before = stored(leased(own()));

      Optional<TaskRecord> after = store().failAbandoned(TASK_ID, error(), at(30));

      assertApplied(after, before.settle(TaskState.FAILED, error(), at(30)));
    }

    /** A live lease keeps the task working. */
    @Test
    void a_live_lease_is_not_failed() {
      TaskRecord before = stored(leased(own()));

      assertThat(store().failAbandoned(TASK_ID, error(), at(29))).isEmpty();

      assertStored(before);
    }

    /** Only a working task is failed. */
    @Test
    void a_task_that_is_not_working_is_not_failed() {
      TaskRecord before = stored(waiting());

      assertThat(store().failAbandoned(TASK_ID, error(), at(5))).isEmpty();

      assertStored(before);
    }

    /** An expired task is not failed. */
    @Test
    void an_expired_task_is_not_failed() {
      TaskRecord before = stored(working(TASK_ID));

      assertThat(store().failAbandoned(TASK_ID, error(), at(EXPIRY_SECONDS))).isEmpty();

      assertStored(before);
    }

    /** Failing an unknown task changes nothing. */
    @Test
    void an_unknown_task_is_not_failed() {
      assertThat(store().failAbandoned(UNKNOWN, error(), at(5))).isEmpty();
      assertThat(store().get(UNKNOWN)).isEmpty();
    }
  }

  /** The behaviour of {@link TaskStore#renewLease}. */
  @Nested
  class Renew_lease {

    /** Under the held lease, only the lease changes. */
    @Test
    void the_held_lease_is_renewed() {
      TaskRecord before = stored(leased(own()));

      assertThat(store().renewLease(TASK_ID, own(), next())).isTrue();

      assertStored(before.withLease(next()));
    }

    /** Another node's lease is not renewed. */
    @Test
    void another_lease_is_not_renewed() {
      TaskRecord before = stored(leased(other()));

      assertThat(store().renewLease(TASK_ID, own(), next())).isFalse();

      assertStored(before);
    }

    /** The owner's lease with another deadline is not renewed. */
    @Test
    void the_owners_lease_with_another_deadline_is_not_renewed() {
      TaskRecord before = stored(leased(next()));

      assertThat(store().renewLease(TASK_ID, own(), lease(NODE_A, at(50)))).isFalse();

      assertStored(before);
    }

    /** A task with no lease is not renewed. */
    @Test
    void a_task_with_no_lease_is_not_renewed() {
      TaskRecord before = stored(working(TASK_ID));

      assertThat(store().renewLease(TASK_ID, own(), next())).isFalse();

      assertStored(before);
    }

    /** A task that is not working is not renewed, even under the held lease. */
    @Test
    void a_task_that_is_not_working_is_not_renewed() {
      TaskRecord before = stored(waiting().withLease(own()));

      assertThat(store().renewLease(TASK_ID, own(), next())).isFalse();

      assertStored(before);
    }

    /** Renewing an unknown task changes nothing. */
    @Test
    void an_unknown_task_is_not_renewed() {
      assertThat(store().renewLease(UNKNOWN, own(), next())).isFalse();
      assertThat(store().get(UNKNOWN)).isEmpty();
    }
  }

  /** The behaviour of {@link TaskStore#releaseLease}. */
  @Nested
  class Release_lease {

    private final Lease claim = lease(NODE_B, at(60));

    /**
     * Under the held lease, only the lease's deadline changes, to {@code now}: the lease has
     * expired, so another node claims the task at once, long before the lease would have ended.
     */
    @Test
    void release_lease_frees_the_task_for_an_immediate_claim() {
      TaskRecord before = stored(leased(own()));

      assertThat(store().releaseLease(TASK_ID, own(), at(5))).isTrue();

      TaskRecord released = before.withLease(lease(NODE_A, at(5)));
      assertStored(released);
      assertApplied(store().claim(TASK_ID, claim, at(5)), released.claim(claim, at(5)));
    }

    /**
     * A released task had run, so claiming it counts an attempt, as a takeover after a crash does:
     * a task that ends its node gracefully, time after time, is capped too.
     */
    @Test
    void a_released_task_counts_an_attempt_when_claimed() {
      TaskRecord before = stored(leased(own()));
      assertThat(store().releaseLease(TASK_ID, own(), at(5))).isTrue();

      TaskRecord after = store().claim(TASK_ID, claim, at(5)).orElseThrow();

      assertThat(after.attempts()).isEqualTo(before.attempts() + 1);
      assertStored(before.withLease(lease(NODE_A, at(5))).claim(claim, at(5)));
    }

    /** The lease's deadline is not checked: a held lease that has already expired is released. */
    @Test
    void a_held_lease_that_has_expired_is_still_released() {
      Lease expired = lease(NODE_A, start().minusSeconds(1));
      TaskRecord before = stored(leased(expired));

      assertThat(store().releaseLease(TASK_ID, expired, at(5))).isTrue();

      assertStored(before.withLease(lease(NODE_A, at(5))));
    }

    /**
     * The task's ttl is not checked: a task past its ttl that the store still holds is released
     * like any other, and the release never extends its life. A store may already have dropped it.
     */
    @Test
    void a_release_on_a_task_past_its_ttl_never_extends_it() {
      TaskRequest request = working(TASK_ID).request();
      TaskRequest old = request.toBuilder().createdAt(start().minus(TTL).minusSeconds(1)).build();
      Lease held = lease(NODE_A, start().minusSeconds(1));
      store()
          .create(
              TaskRecord.builder()
                  .taskId(TASK_ID)
                  .executionId("exec-old")
                  .request(old)
                  .phase(phase(TaskState.WORKING, null, old.createdAt(), null))
                  .journal(journal(TWO))
                  .lease(held)
                  .build());

      store().releaseLease(TASK_ID, held, start());

      Optional<TaskRecord> after = store().get(TASK_ID);
      assertThat(after.map(TaskRecord::lease))
          .isIn(Optional.empty(), Optional.of(held), Optional.of(lease(NODE_A, start())));
      assertThat(after.map(task -> task.request().createdAt()))
          .isIn(Optional.empty(), Optional.of(old.createdAt()));
    }

    /** The owner's earlier lease, renewed since, releases nothing. */
    @Test
    void release_with_a_stale_lease_is_refused() {
      TaskRecord before = stored(leased(next()));

      assertThat(store().releaseLease(TASK_ID, own(), at(5))).isFalse();

      assertStored(before);
    }

    /** Another node's lease releases nothing. */
    @Test
    void another_lease_releases_nothing() {
      TaskRecord before = stored(leased(other()));

      assertThat(store().releaseLease(TASK_ID, own(), at(5))).isFalse();

      assertStored(before);
    }

    /** A task with no lease has nothing to release. */
    @Test
    void a_task_with_no_lease_releases_nothing() {
      TaskRecord before = stored(working(TASK_ID));

      assertThat(store().releaseLease(TASK_ID, own(), at(5))).isFalse();

      assertStored(before);
    }

    /** A task that is not working keeps its lease, even under the held lease. */
    @Test
    void a_task_that_is_not_working_releases_nothing() {
      TaskRecord before = stored(waiting().withLease(own()));

      assertThat(store().releaseLease(TASK_ID, own(), at(5))).isFalse();

      assertStored(before);
    }

    /** Releasing a lease on an unknown task changes nothing. */
    @Test
    void an_unknown_task_releases_nothing() {
      assertThat(store().releaseLease(UNKNOWN, own(), at(5))).isFalse();
      assertThat(store().get(UNKNOWN)).isEmpty();
    }
  }

  /** The behaviour of {@link TaskStore#recordJournal}. */
  @Nested
  class Record_journal {

    /** Under the held lease, only the journal changes. */
    @Test
    void the_journal_is_recorded() {
      TaskRecord before = stored(leased(own()));

      assertThat(store().recordJournal(TASK_ID, own(), journal(TWO))).isTrue();

      assertStored(before.withJournal(journal(TWO)));
    }

    /** Under another node's lease, nothing is recorded. */
    @Test
    void another_lease_records_nothing() {
      TaskRecord before = stored(leased(other()));

      assertThat(store().recordJournal(TASK_ID, own(), journal(TWO))).isFalse();

      assertStored(before);
    }

    /** Under the owner's lease with another deadline, nothing is recorded. */
    @Test
    void the_owners_lease_with_another_deadline_records_nothing() {
      TaskRecord before = stored(leased(next()));

      assertThat(store().recordJournal(TASK_ID, own(), journal(TWO))).isFalse();

      assertStored(before);
    }

    /** A task with no lease records nothing. */
    @Test
    void a_task_with_no_lease_records_nothing() {
      TaskRecord before = stored(working(TASK_ID));

      assertThat(store().recordJournal(TASK_ID, own(), journal(TWO))).isFalse();

      assertStored(before);
    }

    /** A task that is not working records nothing, even under the held lease. */
    @Test
    void a_task_that_is_not_working_records_nothing() {
      TaskRecord before = stored(waiting().withLease(own()));

      assertThat(store().recordJournal(TASK_ID, own(), journal(TWO))).isFalse();

      assertStored(before);
    }

    /** Recording into an unknown task changes nothing. */
    @Test
    void an_unknown_task_records_nothing() {
      assertThat(store().recordJournal(UNKNOWN, own(), journal(TWO))).isFalse();
      assertThat(store().get(UNKNOWN)).isEmpty();
    }
  }

  /** The behaviour of {@link TaskStore#reportStatus}. */
  @Nested
  class Report_status {

    private static final String REPORTED = "three quarters";

    /** Under the held lease, the status message and its time change. */
    @Test
    void the_status_is_reported() {
      TaskRecord before = stored(leased(own()));

      assertThat(store().reportStatus(TASK_ID, own(), REPORTED, at(7))).isTrue();

      assertStored(before.withPhase(phase(TaskState.WORKING, REPORTED, at(7), null)));
    }

    /** An empty message is stored as an empty message, not as none. */
    @Test
    void an_empty_message_is_kept_apart_from_none() {
      TaskRecord before = stored(leased(own()));

      assertThat(store().reportStatus(TASK_ID, own(), "", at(7))).isTrue();

      assertStored(before.withPhase(phase(TaskState.WORKING, "", at(7), null)));
      assertThat(store().get(TASK_ID)).map(task -> task.phase().statusMessage()).contains("");
    }

    /** A null message clears the status message. */
    @Test
    void a_null_message_clears_the_status_message() {
      TaskRecord before = stored(leased(own()));

      assertThat(store().reportStatus(TASK_ID, own(), null, at(7))).isTrue();

      assertStored(before.withPhase(phase(TaskState.WORKING, null, at(7), null)));
    }

    /** The task's ttl is not checked. */
    @Test
    void an_expired_task_still_takes_the_status() {
      TaskRecord before = stored(leased(own()));
      Instant late = at(EXPIRY_SECONDS);

      assertThat(store().reportStatus(TASK_ID, own(), REPORTED, late)).isTrue();

      assertStored(before.withPhase(phase(TaskState.WORKING, REPORTED, late, null)));
    }

    /** Under another node's lease, nothing is reported. */
    @Test
    void another_lease_reports_nothing() {
      TaskRecord before = stored(leased(other()));

      assertThat(store().reportStatus(TASK_ID, own(), REPORTED, at(7))).isFalse();

      assertStored(before);
    }

    /** Under the owner's lease with another deadline, nothing is reported. */
    @Test
    void the_owners_lease_with_another_deadline_reports_nothing() {
      TaskRecord before = stored(leased(next()));

      assertThat(store().reportStatus(TASK_ID, own(), REPORTED, at(7))).isFalse();

      assertStored(before);
    }

    /** A task with no lease reports nothing. */
    @Test
    void a_task_with_no_lease_reports_nothing() {
      TaskRecord before = stored(working(TASK_ID));

      assertThat(store().reportStatus(TASK_ID, own(), REPORTED, at(7))).isFalse();

      assertStored(before);
    }

    /** A task that is not working reports nothing, even under the held lease. */
    @Test
    void a_task_that_is_not_working_reports_nothing() {
      TaskRecord before = stored(waiting().withLease(own()));

      assertThat(store().reportStatus(TASK_ID, own(), REPORTED, at(7))).isFalse();

      assertStored(before);
    }

    /** Reporting on an unknown task changes nothing. */
    @Test
    void an_unknown_task_reports_nothing() {
      assertThat(store().reportStatus(UNKNOWN, own(), REPORTED, at(7))).isFalse();
      assertThat(store().get(UNKNOWN)).isEmpty();
    }
  }

  /** The behaviour of {@link TaskStore#settle}. */
  @Nested
  class Settle {

    /** Under the held lease, the task completes with its result and the lease is released. */
    @Test
    void the_task_completes() {
      TaskRecord before = stored(leased(own()));

      assertThat(store().settle(TASK_ID, own(), TaskState.COMPLETED, result(), at(8))).isTrue();

      assertStored(before.settle(TaskState.COMPLETED, result(), at(8)));
    }

    /** Under the held lease, the task fails with its error and the lease is released. */
    @Test
    void the_task_fails() {
      TaskRecord before = stored(waiting().resume(responses(KEY), own(), at(3)));

      assertThat(store().settle(TASK_ID, own(), TaskState.FAILED, error(), at(8))).isTrue();

      assertStored(before.settle(TaskState.FAILED, error(), at(8)));
    }

    /** A task resumed under the held lease completes, and its input is cleared. */
    @Test
    void a_resumed_task_completes_and_its_input_is_cleared() {
      TaskRecord before = stored(resumed(own()));

      assertThat(store().settle(TASK_ID, own(), TaskState.COMPLETED, result(), at(8))).isTrue();

      TaskRecord expected = before.settle(TaskState.COMPLETED, result(), at(8));
      assertStored(expected);
      assertThat(expected.input()).isNull();
    }

    /** A parked resumed task, once claimed, settles under the claim, and its input is cleared. */
    @Test
    void a_claimed_parked_task_settles_and_its_input_is_cleared() {
      TaskRecord claimed = stored(resumed(null)).claim(own(), at(5));
      assertThat(store().claim(TASK_ID, own(), at(5))).isPresent();

      assertThat(store().settle(TASK_ID, own(), TaskState.COMPLETED, result(), at(8))).isTrue();

      TaskRecord expected = claimed.settle(TaskState.COMPLETED, result(), at(8));
      assertStored(expected);
      assertThat(expected.input()).isNull();
    }

    /** A failed task's status message becomes its error's message. */
    @Test
    void a_failed_task_takes_its_errors_message_as_status() {
      stored(leased(own()));

      assertThat(store().settle(TASK_ID, own(), TaskState.FAILED, error(), at(8))).isTrue();

      assertThat(store().get(TASK_ID)).map(task -> task.phase().statusMessage()).contains(LOST);
    }

    /** A failed task whose error has no string message has no status message. */
    @Test
    void a_failed_task_without_an_error_message_has_no_status() {
      stored(leased(own()));
      JsonNode error = JsonNodeFactory.instance.objectNode().put("code", -32603);

      assertThat(store().settle(TASK_ID, own(), TaskState.FAILED, error, at(8))).isTrue();

      assertThat(store().get(TASK_ID)).map(task -> task.phase().statusMessage()).isEmpty();
    }

    /** A completed task keeps its status message. */
    @Test
    void a_completed_task_keeps_its_status() {
      stored(leased(own()));

      assertThat(store().settle(TASK_ID, own(), TaskState.COMPLETED, result(), at(8))).isTrue();

      assertThat(store().get(TASK_ID)).map(task -> task.phase().statusMessage()).contains(STATUS);
    }

    /** The task's ttl is not checked. */
    @Test
    void an_expired_task_still_settles() {
      TaskRecord before = stored(leased(own()));
      Instant late = at(EXPIRY_SECONDS);

      assertThat(store().settle(TASK_ID, own(), TaskState.COMPLETED, result(), late)).isTrue();

      assertStored(before.settle(TaskState.COMPLETED, result(), late));
    }

    /** Only completed and failed are settled states. */
    @Test
    void a_state_other_than_completed_or_failed_is_refused() {
      TaskRecord before = stored(leased(own()));
      TaskStore store = store();
      Lease held = own();
      JsonNode outcome = result();
      Instant now = at(8);

      assertThatThrownBy(() -> store.settle(TASK_ID, held, TaskState.CANCELLED, outcome, now))
          .isInstanceOf(IllegalArgumentException.class);

      assertStored(before);
    }

    /** Under another node's lease, nothing settles. */
    @Test
    void another_lease_settles_nothing() {
      TaskRecord before = stored(leased(other()));

      assertThat(store().settle(TASK_ID, own(), TaskState.COMPLETED, result(), at(8))).isFalse();

      assertStored(before);
    }

    /** Under the owner's lease with another deadline, nothing settles. */
    @Test
    void the_owners_lease_with_another_deadline_settles_nothing() {
      TaskRecord before = stored(leased(next()));

      assertThat(store().settle(TASK_ID, own(), TaskState.COMPLETED, result(), at(8))).isFalse();

      assertStored(before);
    }

    /** A task with no lease does not settle. */
    @Test
    void a_task_with_no_lease_settles_nothing() {
      TaskRecord before = stored(working(TASK_ID));

      assertThat(store().settle(TASK_ID, own(), TaskState.COMPLETED, result(), at(8))).isFalse();

      assertStored(before);
    }

    /** A task that is not working does not settle, even under the held lease. */
    @Test
    void a_task_that_is_not_working_settles_nothing() {
      TaskRecord before = stored(waiting().withLease(own()));

      assertThat(store().settle(TASK_ID, own(), TaskState.FAILED, error(), at(8))).isFalse();

      assertStored(before);
    }

    /** A settled task stays settled. */
    @Test
    void a_terminal_task_stays_terminal() {
      TaskRecord before = stored(leased(own()).settle(TaskState.COMPLETED, result(), at(8)));

      assertThat(store().settle(TASK_ID, own(), TaskState.FAILED, error(), at(9))).isFalse();

      assertStored(before);
    }

    /** Settling an unknown task changes nothing. */
    @Test
    void an_unknown_task_settles_nothing() {
      assertThat(store().settle(UNKNOWN, own(), TaskState.COMPLETED, result(), at(8))).isFalse();
      assertThat(store().get(UNKNOWN)).isEmpty();
    }
  }

  /** The behaviour of {@link TaskStore#awaitInput}. */
  @Nested
  class Await_input {

    private boolean await(String taskId, Instant now) {
      return store().awaitInput(taskId, own(), KEY, pendingRequest(), journal(ASKED), now);
    }

    /** Under the held lease, the task waits for input with its journal, and the lease goes. */
    @Test
    void the_task_waits_for_input() {
      TaskRecord before = stored(leased(own()));

      assertThat(await(TASK_ID, at(9))).isTrue();

      assertStored(before.awaitInput(KEY, pendingRequest(), journal(ASKED), at(9)));
    }

    /** A resumed task's answered input is replaced by the new pending input. */
    @Test
    void a_resumed_task_waits_again() {
      TaskRecord before = stored(waiting().resume(responses(KEY), own(), at(3)));

      assertThat(await(TASK_ID, at(9))).isTrue();

      assertStored(before.awaitInput(KEY, pendingRequest(), journal(ASKED), at(9)));
    }

    /** The task's ttl is not checked. */
    @Test
    void an_expired_task_still_waits() {
      TaskRecord before = stored(leased(own()));
      Instant late = at(EXPIRY_SECONDS);

      assertThat(await(TASK_ID, late)).isTrue();

      assertStored(before.awaitInput(KEY, pendingRequest(), journal(ASKED), late));
    }

    /** Under another node's lease, nothing changes. */
    @Test
    void another_lease_changes_nothing() {
      TaskRecord before = stored(leased(other()));

      assertThat(await(TASK_ID, at(9))).isFalse();

      assertStored(before);
    }

    /** Under the owner's lease with another deadline, nothing changes. */
    @Test
    void the_owners_lease_with_another_deadline_changes_nothing() {
      TaskRecord before = stored(leased(next()));

      assertThat(await(TASK_ID, at(9))).isFalse();

      assertStored(before);
    }

    /** A task with no lease does not wait. */
    @Test
    void a_task_with_no_lease_changes_nothing() {
      TaskRecord before = stored(working(TASK_ID));

      assertThat(await(TASK_ID, at(9))).isFalse();

      assertStored(before);
    }

    /** A task that is not working does not wait, even under the held lease. */
    @Test
    void a_task_that_is_not_working_changes_nothing() {
      TaskRecord before = stored(waiting(ALICE, OTHER_KEY).withLease(own()));

      assertThat(await(TASK_ID, at(9))).isFalse();

      assertStored(before);
    }

    /** Waiting on an unknown task changes nothing. */
    @Test
    void an_unknown_task_changes_nothing() {
      assertThat(await(UNKNOWN, at(9))).isFalse();
      assertThat(store().get(UNKNOWN)).isEmpty();
    }
  }

  /** The behaviour of {@link TaskStore#resume}. */
  @Nested
  class Resume {

    private final Lease lease = lease(NODE_B, at(60));

    /** The answer to the pending key resumes the task; answers to other keys are dropped. */
    @Test
    void the_answer_to_the_pending_key_resumes_the_task() {
      TaskRecord before = stored(waiting());
      ObjectNode responses = responses(KEY);
      responses.put(OTHER_KEY, 1.10);

      Optional<TaskRecord> after = store().resume(TASK_ID, ALICE, responses, lease, at(10));

      TaskRecord expected = before.resume(responses, lease, at(10));
      assertApplied(after, expected);
      assertThat(expected.input().inputResponses().has(OTHER_KEY)).isFalse();
    }

    /** With no lease, the task resumes with the answer and waits for a node with room. */
    @Test
    void a_task_resumes_with_no_lease() {
      TaskRecord before = stored(waiting());

      Optional<TaskRecord> after = store().resume(TASK_ID, ALICE, responses(KEY), null, at(10));

      TaskRecord expected = before.resume(responses(KEY), null, at(10));
      assertApplied(after, expected);
      assertThat(expected.lease()).isNull();
    }

    /** A pending key with characters JSON escapes is matched as it is. */
    @Test
    void a_pending_key_that_json_escapes_is_matched() {
      String odd = "we\"ird.ké\\y";
      TaskRecord before = stored(waiting(ALICE, odd));

      Optional<TaskRecord> after = store().resume(TASK_ID, ALICE, responses(odd), lease, at(10));

      assertApplied(after, before.resume(responses(odd), lease, at(10)));
    }

    /** An anonymous task is resumed by an anonymous caller. */
    @Test
    void an_anonymous_task_is_resumed_by_an_anonymous_caller() {
      TaskRecord before = stored(waiting(null, KEY));

      Optional<TaskRecord> after = store().resume(TASK_ID, null, responses(KEY), lease, at(10));

      assertApplied(after, before.resume(responses(KEY), lease, at(10)));
    }

    /** A task owned by the empty owner is resumed by that owner. */
    @Test
    void an_empty_owner_resumes_its_own_task() {
      TaskRecord before = stored(waiting(EMPTY, KEY));

      Optional<TaskRecord> after = store().resume(TASK_ID, EMPTY, responses(KEY), lease, at(10));

      assertApplied(after, before.resume(responses(KEY), lease, at(10)));
    }

    /** The empty owner is not anonymous: neither resumes the other's task. */
    @Test
    void the_empty_owner_and_anonymous_resume_nothing_of_each_other() {
      TaskRecord owned = stored(waiting(EMPTY, KEY));
      TaskRecord anonymousTask = stored(waiting(ANONYMOUS_TASK_ID, null, KEY));

      assertThat(store().resume(TASK_ID, null, responses(KEY), lease, at(10))).isEmpty();
      assertThat(store().resume(ANONYMOUS_TASK_ID, EMPTY, responses(KEY), lease, at(10))).isEmpty();

      assertStored(owned);
      assertStored(anonymousTask);
    }

    /** Responses without the pending key resume nothing. */
    @Test
    void responses_without_the_pending_key_resume_nothing() {
      TaskRecord before = stored(waiting());

      assertThat(store().resume(TASK_ID, ALICE, responses(OTHER_KEY), lease, at(10))).isEmpty();

      assertStored(before);
    }

    /** Only a task waiting for input is resumed. */
    @Test
    void a_task_that_is_not_waiting_is_not_resumed() {
      TaskRecord before = stored(working(TASK_ID));

      assertThat(store().resume(TASK_ID, ALICE, responses(KEY), lease, at(10))).isEmpty();

      assertStored(before);
    }

    /** Another owner's task is not resumed. */
    @Test
    void another_owner_resumes_nothing() {
      TaskRecord before = stored(waiting());

      assertThat(store().resume(TASK_ID, BOB, responses(KEY), lease, at(10))).isEmpty();

      assertStored(before);
    }

    /** An anonymous caller does not resume an owned task. */
    @Test
    void an_anonymous_caller_resumes_no_owned_task() {
      TaskRecord before = stored(waiting());

      assertThat(store().resume(TASK_ID, null, responses(KEY), lease, at(10))).isEmpty();

      assertStored(before);
    }

    /** A named caller does not resume an anonymous task. */
    @Test
    void a_named_caller_resumes_no_anonymous_task() {
      TaskRecord before = stored(waiting(null, KEY));

      assertThat(store().resume(TASK_ID, ALICE, responses(KEY), lease, at(10))).isEmpty();

      assertStored(before);
    }

    /** An expired task is not resumed. */
    @Test
    void an_expired_task_is_not_resumed() {
      TaskRecord before = stored(waiting());
      Instant late = at(EXPIRY_SECONDS);

      assertThat(store().resume(TASK_ID, ALICE, responses(KEY), lease, late)).isEmpty();

      assertStored(before);
    }

    /** Resuming an unknown task changes nothing. */
    @Test
    void an_unknown_task_is_not_resumed() {
      assertThat(store().resume(UNKNOWN, ALICE, responses(KEY), lease, at(10))).isEmpty();
      assertThat(store().get(UNKNOWN)).isEmpty();
    }
  }

  /** The behaviour of {@link TaskStore#cancel}. */
  @Nested
  class Cancel {

    /** A working task is cancelled and its lease released. */
    @Test
    void a_working_task_is_cancelled() {
      TaskRecord before = stored(leased(own()));

      assertThat(store().cancel(TASK_ID, ALICE, at(11))).isTrue();

      assertStored(before.cancel(at(11)));
    }

    /** A task waiting for input is cancelled and its input cleared. */
    @Test
    void a_waiting_task_is_cancelled() {
      TaskRecord before = stored(waiting());

      assertThat(store().cancel(TASK_ID, ALICE, at(11))).isTrue();

      assertStored(before.cancel(at(11)));
    }

    /** An anonymous task is cancelled by an anonymous caller. */
    @Test
    void an_anonymous_task_is_cancelled_by_an_anonymous_caller() {
      TaskRecord before = stored(working(TASK_ID, null));

      assertThat(store().cancel(TASK_ID, null, at(11))).isTrue();

      assertStored(before.cancel(at(11)));
    }

    /** A task owned by the empty owner is cancelled by that owner. */
    @Test
    void an_empty_owner_cancels_its_own_task() {
      TaskRecord before = stored(working(TASK_ID, EMPTY));

      assertThat(store().cancel(TASK_ID, EMPTY, at(11))).isTrue();

      assertStored(before.cancel(at(11)));
    }

    /** The empty owner is not anonymous: neither cancels the other's task. */
    @Test
    void the_empty_owner_and_anonymous_cancel_nothing_of_each_other() {
      TaskRecord owned = stored(working(TASK_ID, EMPTY));
      TaskRecord anonymousTask = stored(working(ANONYMOUS_TASK_ID, null));

      assertThat(store().cancel(TASK_ID, null, at(11))).isFalse();
      assertThat(store().cancel(ANONYMOUS_TASK_ID, EMPTY, at(11))).isFalse();

      assertStored(owned);
      assertStored(anonymousTask);
    }

    /** A terminal task stays as it is. */
    @Test
    void a_terminal_task_is_not_cancelled() {
      TaskRecord before = stored(leased(own()).settle(TaskState.COMPLETED, result(), at(8)));

      assertThat(store().cancel(TASK_ID, ALICE, at(11))).isFalse();

      assertStored(before);
    }

    /** Another owner's task is not cancelled. */
    @Test
    void another_owner_cancels_nothing() {
      TaskRecord before = stored(leased(own()));

      assertThat(store().cancel(TASK_ID, BOB, at(11))).isFalse();

      assertStored(before);
    }

    /** An anonymous caller does not cancel an owned task. */
    @Test
    void an_anonymous_caller_cancels_no_owned_task() {
      TaskRecord before = stored(leased(own()));

      assertThat(store().cancel(TASK_ID, null, at(11))).isFalse();

      assertStored(before);
    }

    /** A named caller does not cancel an anonymous task. */
    @Test
    void a_named_caller_cancels_no_anonymous_task() {
      TaskRecord before = stored(working(TASK_ID, null));

      assertThat(store().cancel(TASK_ID, ALICE, at(11))).isFalse();

      assertStored(before);
    }

    /** An expired task is not cancelled. */
    @Test
    void an_expired_task_is_not_cancelled() {
      TaskRecord before = stored(leased(own()));

      assertThat(store().cancel(TASK_ID, ALICE, at(EXPIRY_SECONDS))).isFalse();

      assertStored(before);
    }

    /** Cancelling an unknown task changes nothing. */
    @Test
    void an_unknown_task_is_not_cancelled() {
      assertThat(store().cancel(UNKNOWN, ALICE, at(11))).isFalse();
      assertThat(store().get(UNKNOWN)).isEmpty();
    }
  }

  /** The behaviour of {@link TaskStore#countActive}. */
  @Nested
  class Count_active {

    private static final String CAROL = "carol";

    /** A working task of {@code owner} whose ttl is a minute: it has expired at {@code at(60)}. */
    private TaskRecord shortLived(String taskId, String owner) {
      TaskRecord task = working(taskId, owner);
      return task.toBuilder()
          .request(task.request().toBuilder().ttl(Duration.ofMinutes(1)).build())
          .build();
    }

    /** An empty store counts nothing. */
    @Test
    void an_empty_store_counts_nothing() {
      assertThat(store().countActive(ALICE, at(10))).isEqualTo(counts(0, 0));
      assertThat(store().countActive(null, at(10))).isEqualTo(counts(0, 0));
    }

    /**
     * Working and waiting tasks count, for their owner and in the total; terminal and expired ones
     * do not. The anonymous tasks count as one owner, apart from the empty owner.
     */
    @Test
    void count_active_counts_owner_and_total() {
      stored(working("alice-working"));
      stored(working("alice-leased").withLease(own()));
      stored(waiting("alice-waiting", ALICE, KEY));
      stored(working("alice-completed").settle(TaskState.COMPLETED, result(), at(1)));
      stored(working("alice-failed").settle(TaskState.FAILED, error(), at(1)));
      stored(working("alice-cancelled").cancel(at(1)));
      stored(shortLived("alice-expired", ALICE));
      stored(working("bob-working", BOB));
      stored(shortLived("bob-expired", BOB));
      stored(working(ANONYMOUS_TASK_ID, null));
      stored(working("empty-working", EMPTY));
      Instant now = at(120);

      assertThat(store().countActive(ALICE, now)).isEqualTo(counts(3, 6));
      assertThat(store().countActive(BOB, now)).isEqualTo(counts(1, 6));
      assertThat(store().countActive(null, now)).isEqualTo(counts(1, 6));
      assertThat(store().countActive(EMPTY, now)).isEqualTo(counts(1, 6));
      assertThat(store().countActive(CAROL, now)).isEqualTo(counts(0, 6));
    }

    /** A task stops counting once it expires: the count is judged at {@code now}. */
    @Test
    void a_task_counts_until_it_expires() {
      stored(shortLived("alice-short", ALICE));

      assertThat(store().countActive(ALICE, at(59))).isEqualTo(counts(1, 1));
      assertThat(store().countActive(ALICE, at(60))).isEqualTo(counts(0, 0));
    }

    /**
     * Settling, failing an abandoned task and cancelling stop a task counting; waiting for input
     * and resuming do not.
     */
    @Test
    void terminal_transitions_stop_counting_and_others_do_not() {
      stored(working("settled").withLease(own()));
      stored(working("abandoned").withLease(lease(NODE_A, at(5))));
      stored(waiting("cancelled", ALICE, KEY));
      stored(working("asking").withLease(own()));
      stored(working("untouched"));
      assertThat(store().countActive(ALICE, at(10))).isEqualTo(counts(5, 5));

      assertThat(store().settle("settled", own(), TaskState.COMPLETED, result(), at(10))).isTrue();
      assertThat(store().failAbandoned("abandoned", error(), at(10))).isPresent();
      assertThat(store().cancel("cancelled", ALICE, at(10))).isTrue();
      assertThat(store().awaitInput("asking", own(), KEY, pendingRequest(), journal(ASKED), at(10)))
          .isTrue();
      assertThat(store().resume("asking", ALICE, responses(KEY), null, at(11))).isPresent();

      assertThat(store().countActive(ALICE, at(12))).isEqualTo(counts(2, 2));
    }

    /** Counting changes no task. */
    @Test
    void counting_changes_nothing() {
      TaskRecord before = stored(leased(own()));

      store().countActive(ALICE, at(10));

      assertStored(before);
    }
  }

  /**
   * Owners are compared exactly, character for character: an owner that differs only in case, in a
   * trailing space, or in how an accent is encoded is another owner. A store on a collation that
   * folds case, pads spaces or normalizes text fails these.
   */
  @Nested
  class Exact_owners {

    /** The owner, with its accent as one precomposed character. */
    private static final String OWNER = "jos\u00e9";

    private static final String OTHER_CASE = "Jos\u00e9";
    private static final String TRAILING_SPACE = "jos\u00e9 ";

    /** The same name with the accent as a combining mark after a plain {@code e}. */
    private static final String DECOMPOSED = "jose\u0301";

    private final Lease lease = lease(NODE_B, at(60));

    /** Every variant of {@link #OWNER} that a folding collation would match to it. */
    private static final List<String> VARIANTS = List.of(OTHER_CASE, TRAILING_SPACE, DECOMPOSED);

    /** Resume, cancel and the active count each treat a variant of an owner as another owner. */
    @Test
    void owners_compare_exactly() {
      for (String variant : VARIANTS) {
        String taskId = "exact-" + VARIANTS.indexOf(variant);
        TaskRecord before = stored(waiting(taskId, OWNER, KEY));

        assertThat(store().countActive(variant, at(10)).owner()).isZero();
        assertThat(store().resume(taskId, variant, responses(KEY), lease, at(10))).isEmpty();
        assertThat(store().cancel(taskId, variant, at(10))).isFalse();

        assertStored(before);
      }
      assertThat(store().countActive(OWNER, at(10)))
          .isEqualTo(counts(VARIANTS.size(), VARIANTS.size()));
    }

    /**
     * A lease whose owner differs from the held one only in case, a trailing space or accent
     * encoding fences nothing; a pending key that differs so is not answered.
     */
    @Test
    void lease_owners_and_pending_keys_compare_exactly() {
      for (String variant : VARIANTS) {
        int index = VARIANTS.indexOf(variant);
        String leased = "leased-" + index;
        Lease held = lease(OWNER, at(30));
        Lease impostor = lease(variant, at(30));
        TaskRecord running = stored(working(leased).withLease(held));
        String asking = "asking-" + index;
        TaskRecord waiting = stored(waiting(asking, ALICE, OWNER));

        assertThat(store().renewLease(leased, impostor, next())).isFalse();
        assertThat(store().releaseLease(leased, impostor, at(10))).isFalse();
        assertThat(store().recordJournal(leased, impostor, journal(TWO))).isFalse();
        assertThat(store().reportStatus(leased, impostor, STATUS, at(10))).isFalse();
        assertThat(store().settle(leased, impostor, TaskState.COMPLETED, result(), at(10)))
            .isFalse();
        assertThat(store().resume(asking, ALICE, responses(variant), lease, at(10))).isEmpty();

        assertStored(running);
        assertStored(waiting);
        assertThat(store().renewLease(leased, held, next())).isTrue();
        assertThat(store().resume(asking, ALICE, responses(OWNER), lease, at(10))).isPresent();
      }
    }

    private void assertResumeRefused(String caller) {
      TaskRecord before = stored(waiting(OWNER, KEY));

      assertThat(store().resume(TASK_ID, caller, responses(KEY), lease, at(10))).isEmpty();

      assertStored(before);
      assertThat(store().resume(TASK_ID, OWNER, responses(KEY), lease, at(10))).isPresent();
    }

    private void assertCancelRefused(String caller) {
      TaskRecord before = stored(working(TASK_ID, OWNER));

      assertThat(store().cancel(TASK_ID, caller, at(11))).isFalse();

      assertStored(before);
      assertThat(store().cancel(TASK_ID, OWNER, at(11))).isTrue();
    }

    @Test
    void a_resume_by_an_owner_differing_only_in_case_is_refused() {
      assertResumeRefused(OTHER_CASE);
    }

    @Test
    void a_resume_by_an_owner_differing_only_in_a_trailing_space_is_refused() {
      assertResumeRefused(TRAILING_SPACE);
    }

    @Test
    void a_resume_by_an_owner_differing_only_in_accent_composition_is_refused() {
      assertResumeRefused(DECOMPOSED);
    }

    @Test
    void a_cancel_by_an_owner_differing_only_in_case_is_refused() {
      assertCancelRefused(OTHER_CASE);
    }

    @Test
    void a_cancel_by_an_owner_differing_only_in_a_trailing_space_is_refused() {
      assertCancelRefused(TRAILING_SPACE);
    }

    @Test
    void a_cancel_by_an_owner_differing_only_in_accent_composition_is_refused() {
      assertCancelRefused(DECOMPOSED);
    }

    /** The owner and the variant each count only their own active tasks, in one total. */
    private void assertCountedApart(String variant) {
      stored(working("owner-1", OWNER));
      stored(waiting("variant-1", variant, KEY));
      stored(working("variant-2", variant));

      assertThat(store().countActive(OWNER, at(10))).isEqualTo(counts(1, 3));
      assertThat(store().countActive(variant, at(10))).isEqualTo(counts(2, 3));
    }

    @Test
    void the_active_count_of_an_owner_differing_only_in_case_is_its_own() {
      assertCountedApart(OTHER_CASE);
    }

    @Test
    void the_active_count_of_an_owner_differing_only_in_a_trailing_space_is_its_own() {
      assertCountedApart(TRAILING_SPACE);
    }

    @Test
    void the_active_count_of_an_owner_differing_only_in_accent_composition_is_its_own() {
      assertCountedApart(DECOMPOSED);
    }
  }

  /** Expired tasks: absent to every read and every owner's operation, and swept safely. */
  @Nested
  class Expiry {

    /** A task created long enough before now, by the store's clock, that its ttl is up. */
    private TaskRecord expired(String taskId) {
      TaskRecord task = waiting(taskId, ALICE, KEY);
      TaskRequest request = task.request();
      TaskRequest old = request.toBuilder().createdAt(start().minus(TTL).minusSeconds(60)).build();
      return task.toBuilder().request(old).lease(null).attempts(1).build();
    }

    /**
     * A task whose ttl is up, by the store's own clock, is absent: a read finds nothing, and it can
     * be neither resumed nor cancelled, as if it had never been.
     */
    @Test
    void an_expired_task_is_absent() {
      stored(expired(TASK_ID));
      Instant now = clock().instant();

      assertThat(store().get(TASK_ID)).isEmpty();
      assertThat(store().resume(TASK_ID, ALICE, responses(KEY), own(), now)).isEmpty();
      assertThat(store().cancel(TASK_ID, ALICE, now)).isFalse();
      assertThat(store().get(TASK_ID)).isEmpty();
    }

    /** The store's sweep of expired tasks deletes no live one. */
    @Test
    void the_sweep_keeps_live_tasks() {
      stored(expired("expired"));
      TaskRecord live = stored(leased(own()));
      TaskRecord waiting = stored(waiting("waiting", BOB, KEY));

      sweep();

      assertStored(live);
      assertStored(waiting);
      assertThat(store().get("expired")).isEmpty();
    }
  }

  /** Payloads at the edges of what a store must keep. */
  @Nested
  class Payloads {

    /** The journal cap the engine enforces by default: 1 MiB of JSON text. */
    private static final int JOURNAL_CAP = 1_048_576;

    /**
     * A status with characters outside the Basic Multilingual Plane, and every kind of control and
     * separator character but NUL.
     */
    private static final String UNUSUAL =
        "\uD83D\uDE80 \uD834\uDD1E tab\t cr\r lf\n bell\u0007 unit\u001F del\u007F"
            + " nel\u0085 bom\uFEFF ls\u2028 ps\u2029 \u00e9 \u0301";

    private int bytes(JsonNode tree) {
      return TaskJson.write(tree).getBytes(StandardCharsets.UTF_8).length;
    }

    /** A journal whose JSON text is exactly the cap, in UTF-8 bytes. */
    private ArrayNode journalAtTheCap() {
      ArrayNode journal = JsonNodeFactory.instance.arrayNode();
      ObjectNode entry = journal.addObject();
      entry.put("ascii", "");
      entry.put("wide", "\u00e9\u6771\uD83D\uDE80");
      entry.put("ascii", "j".repeat(JOURNAL_CAP - bytes(journal)));
      assertThat(bytes(journal)).isEqualTo(JOURNAL_CAP);
      return journal;
    }

    /** A journal at the cap is created, recorded and read back whole. */
    @Test
    void a_journal_at_the_cap_round_trips() {
      ArrayNode journal = journalAtTheCap();
      TaskRecord created = stored(working("big").withJournal(journal));
      TaskRecord before = stored(leased(own()));

      assertThat(store().recordJournal(TASK_ID, own(), journal)).isTrue();

      assertStored(created);
      assertStored(before.withJournal(journal));
    }

    /** A status, reported or taken from a failure, keeps every character but NUL exactly. */
    @Test
    void status_with_supplementary_and_control_characters_round_trips() {
      TaskRecord before = stored(leased(own()));
      JsonNode failure =
          JsonNodeFactory.instance.objectNode().put("code", -32603).put("message", UNUSUAL);
      stored(working("failing").withLease(own()));

      assertThat(store().reportStatus(TASK_ID, own(), UNUSUAL, at(5))).isTrue();
      assertThat(store().settle("failing", own(), TaskState.FAILED, failure, at(5))).isTrue();

      assertStored(before.withPhase(phase(TaskState.WORKING, UNUSUAL, at(5), null)));
      assertThat(store().get("failing").orElseThrow().phase().statusMessage()).isEqualTo(UNUSUAL);
    }

    /**
     * A status holding NUL is kept exactly, or refused with an exception that leaves the task as it
     * was: never stored altered, nor dropped while reporting success. (PostgreSQL text cannot hold
     * NUL, so the JDBC store refuses it there; the engine strips NUL from status messages before
     * they reach any store.)
     */
    @Test
    void a_status_with_nul_is_kept_or_refused_loudly() {
      TaskRecord before = stored(leased(own()));
      String nul = "before\u0000after";
      AtomicBoolean applied = new AtomicBoolean();
      TaskStore store = store();
      Lease held = own();
      Instant now = at(5);

      Throwable refused =
          catchThrowable(() -> applied.set(store.reportStatus(TASK_ID, held, nul, now)));

      if (refused == null) {
        assertThat(applied).isTrue();
        assertStored(before.withPhase(phase(TaskState.WORKING, nul, at(5), null)));
      } else {
        assertStored(before);
      }
    }
  }

  /** The behaviour of the store under contention. */
  @Nested
  class Concurrency {

    private static final int THREADS = 8;
    private static final int RACES = 20;
    private static final int RUNS = 200;

    /**
     * Runs {@code first} and {@code second} at once on two threads, and returns whether each
     * applied: the first answer is {@code first}'s.
     */
    private List<Boolean> race(Callable<Boolean> first, Callable<Boolean> second) {
      AtomicInteger turn = new AtomicInteger();
      List<Entry<Integer, Boolean>> outcomes =
          assertTimeoutPreemptively(
              TIMEOUT,
              () ->
                  runConcurrently(
                      2,
                      () -> {
                        int mine = turn.getAndIncrement();
                        return Map.entry(mine, (mine == 0 ? first : second).call());
                      }));
      Boolean[] applied = new Boolean[2];
      outcomes.forEach(outcome -> applied[outcome.getKey()] = outcome.getValue());
      return List.of(applied);
    }

    /**
     * A cancel racing the holder's settle: exactly one lands, and the task ends in its state, which
     * the other never overwrites.
     */
    @Test
    void cancel_versus_settle_yields_one_terminal_state() {
      TaskStore store = store();
      for (int run = 0; run < RUNS; run++) {
        String taskId = "cancel-settle-" + run;
        store.create(working(taskId).withLease(own()));

        List<Boolean> applied =
            race(
                () -> store.cancel(taskId, ALICE, at(8)),
                () -> store.settle(taskId, own(), TaskState.COMPLETED, result(), at(8)));

        assertThat(applied).containsExactlyInAnyOrder(true, false);
        TaskRecord after = store.get(taskId).orElseThrow();
        assertThat(after.phase().state())
            .isEqualTo(applied.getFirst() ? TaskState.CANCELLED : TaskState.COMPLETED);
        assertThat(after.lease()).isNull();
      }
    }

    /**
     * A cancel racing a resume: the cancel always lands, whichever goes first, since a resumed task
     * is not terminal; the task ends cancelled, with no lease and no input.
     */
    @Test
    void cancel_versus_resume() {
      TaskStore store = store();
      for (int run = 0; run < RUNS; run++) {
        String taskId = "cancel-resume-" + run;
        store.create(waiting(taskId, ALICE, KEY));

        List<Boolean> applied =
            race(
                () -> store.cancel(taskId, ALICE, at(8)),
                () -> store.resume(taskId, ALICE, responses(KEY), other(), at(8)).isPresent());

        assertThat(applied.getFirst()).isTrue();
        TaskRecord after = store.get(taskId).orElseThrow();
        assertThat(after.phase().state()).isEqualTo(TaskState.CANCELLED);
        assertThat(after.lease()).isNull();
        assertThat(after.input()).isNull();
      }
    }

    /**
     * A claim racing a failure of the same lost task: exactly one lands, and the task is either
     * running under the claim's lease or failed with no lease.
     */
    @Test
    void claim_versus_fail_abandoned() {
      TaskStore store = store();
      Lease claimed = lease(NODE_B, at(60));
      for (int run = 0; run < RUNS; run++) {
        String taskId = "claim-fail-" + run;
        store.create(working(taskId).withLease(lease(NODE_A, at(5))));

        List<Boolean> applied =
            race(
                () -> store.claim(taskId, claimed, at(10)).isPresent(),
                () -> store.failAbandoned(taskId, error(), at(10)).isPresent());

        assertThat(applied).containsExactlyInAnyOrder(true, false);
        TaskRecord after = store.get(taskId).orElseThrow();
        if (applied.getFirst()) {
          assertThat(after.phase().state()).isEqualTo(TaskState.WORKING);
          assertThat(after.lease()).isEqualTo(claimed);
        } else {
          assertThat(after.phase().state()).isEqualTo(TaskState.FAILED);
          assertThat(after.lease()).isNull();
        }
      }
    }

    /**
     * A claim of an expired lease racing its old holder's late renewal: exactly one applies, and
     * the task holds that one's lease.
     */
    @Test
    void claim_versus_stale_renew() {
      TaskStore store = store();
      Lease claimed = lease(NODE_B, at(90));
      for (int run = 0; run < RUNS; run++) {
        String taskId = "claim-renew-" + run;
        store.create(working(taskId).withLease(own()));

        List<Boolean> applied =
            race(
                () -> store.claim(taskId, claimed, at(30)).isPresent(),
                () -> store.renewLease(taskId, own(), next()));

        assertThat(applied).containsExactlyInAnyOrder(true, false);
        assertThat(store.get(taskId).orElseThrow().lease())
            .isEqualTo(applied.getFirst() ? claimed : next());
      }
    }

    /** When threads create one ID at once, exactly one wins and the rest fail. */
    @Test
    void concurrent_creates_of_one_id_succeed_once() {
      TaskStore store = store();

      List<Boolean> outcomes =
          assertTimeoutPreemptively(
              TIMEOUT,
              () ->
                  runConcurrently(
                      THREADS,
                      () -> {
                        try {
                          store.create(working(TASK_ID));
                          return true;
                        } catch (IllegalStateException _) {
                          return false;
                        }
                      }));

      assertThat(outcomes).filteredOn(created -> created).hasSize(1);
      assertThat(outcomes).filteredOn(created -> !created).hasSize(THREADS - 1);
    }

    /** When threads claim one abandoned task at once, exactly one wins and holds the lease. */
    @Test
    void concurrent_claims_of_one_abandoned_task_succeed_once() {
      TaskStore store = store();
      store.create(leased(own()));
      AtomicInteger nodes = new AtomicInteger();
      Instant now = at(30);

      List<Optional<TaskRecord>> outcomes =
          assertTimeoutPreemptively(
              TIMEOUT,
              () ->
                  runConcurrently(
                      THREADS,
                      () ->
                          store.claim(
                              TASK_ID, lease(NODE_PREFIX + nodes.incrementAndGet(), at(90)), now)));

      List<TaskRecord> winners = outcomes.stream().flatMap(Optional::stream).toList();
      assertThat(winners).hasSize(1);
      assertThat(store.get(TASK_ID).orElseThrow().lease()).isEqualTo(winners.getFirst().lease());
    }

    /** When threads resume one task with the same answer, exactly one wins. */
    @Test
    void concurrent_resumes_of_one_task_succeed_once() {
      TaskStore store = store();
      store.create(waiting());
      AtomicInteger nodes = new AtomicInteger();
      ObjectNode responses = responses(KEY);
      Instant now = at(10);

      List<Optional<TaskRecord>> outcomes =
          assertTimeoutPreemptively(
              TIMEOUT,
              () ->
                  runConcurrently(
                      THREADS,
                      () ->
                          store.resume(
                              TASK_ID,
                              ALICE,
                              responses,
                              lease(NODE_PREFIX + nodes.incrementAndGet(), at(90)),
                              now)));

      List<TaskRecord> winners = outcomes.stream().flatMap(Optional::stream).toList();
      assertThat(winners).hasSize(1);
      assertThat(store.get(TASK_ID).orElseThrow().lease()).isEqualTo(winners.getFirst().lease());
    }

    /**
     * A renewal racing a settle that is fenced, as an execution's is, by either lease: the settle
     * always lands, and a renewal never lands after it.
     */
    @Test
    void a_renewal_racing_a_settle_never_outlives_it() {
      TaskStore store = store();
      for (int race = 0; race < RACES; race++) {
        String taskId = "race-" + race;
        store.create(working(taskId).withLease(own()));
        AtomicInteger turn = new AtomicInteger();

        List<Boolean> outcomes =
            assertTimeoutPreemptively(
                TIMEOUT,
                () ->
                    runConcurrently(
                        2,
                        () ->
                            turn.getAndIncrement() == 0
                                ? store.renewLease(taskId, own(), next())
                                : store.settle(taskId, own(), TaskState.COMPLETED, result(), at(8))
                                    || store.settle(
                                        taskId, next(), TaskState.COMPLETED, result(), at(8))));

        assertThat(outcomes).contains(true);
        TaskRecord after = store.get(taskId).orElseThrow();
        assertThat(after.phase().state()).isEqualTo(TaskState.COMPLETED);
        assertThat(after.lease()).isNull();
      }
    }
  }

  /** The store's handling of the JSON trees it is given. */
  @Nested
  class Trees {

    /** No operation changes the trees the caller passed in. */
    @Test
    void stored_trees_are_never_mutated_by_the_store() {
      TaskStore store = store();
      TaskRecord task = waiting();
      ObjectNode responses = responses(KEY);
      ArrayNode journal = journal(TWO);
      JsonNode outcome = result();
      List<JsonNode> given =
          List.of(
              task.request().arguments(),
              task.request().clientCapabilities(),
              task.request().attributes(),
              task.journal(),
              task.input().pendingRequest(),
              responses,
              journal,
              outcome);
      List<JsonNode> before = given.stream().map(JsonNode::deepCopy).toList();

      store.create(task);
      store.resume(TASK_ID, ALICE, responses, own(), at(10));
      store.recordJournal(TASK_ID, own(), journal);
      store.reportStatus(TASK_ID, own(), STATUS, at(11));
      store.settle(TASK_ID, own(), TaskState.COMPLETED, outcome, at(12));

      assertThat(given).isEqualTo(before);
      assertThat(store.get(TASK_ID).orElseThrow().phase().state()).isEqualTo(TaskState.COMPLETED);
    }
  }
}
