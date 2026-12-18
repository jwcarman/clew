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
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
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
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.TakeoverPolicy;
import org.jwcarman.clew.engine.task.TaskInput;
import org.jwcarman.clew.engine.task.TaskJson;
import org.jwcarman.clew.engine.task.TaskPhase;
import org.jwcarman.clew.engine.task.TaskRecord;
import org.jwcarman.clew.engine.task.TaskRequest;
import org.jwcarman.clew.engine.task.TaskState;
import org.jwcarman.clew.engine.task.TaskStore;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * The contract every {@link TaskStore} must pass. A test class extends it and supplies a fresh,
 * empty store; JUnit runs the nested groups below against that store.
 *
 * <p>Records are compared through {@link TaskJson#write}, because a durable store hands back
 * decoded trees whose node kinds may differ from the ones that went in.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
public abstract class TaskStoreContract {

  private static final String TASK_ID = "task-1";
  private static final String TASK_ID_MESSAGE_PREFIX = "Task already exists: ";
  private static final String SEEN = "seen";
  private static final String ANSWER = "answer";
  private static final Duration TIMEOUT = Duration.ofSeconds(30);

  /**
   * Returns the store under test: fresh and empty for every test, and the same instance on every
   * call within one test.
   */
  protected abstract TaskStore store();

  /** Returns the clock the contract builds its records from; the system UTC clock by default. */
  protected Clock clock() {
    return Clock.systemUTC();
  }

  private TaskRecord working(String taskId) {
    ObjectNode arguments = JsonNodeFactory.instance.objectNode();
    arguments.putObject("nested").putArray("items").add(1).add("two");
    ObjectNode capabilities = JsonNodeFactory.instance.objectNode();
    capabilities.putObject("elicitation");
    TaskRequest request =
        new TaskRequest(
            "slow",
            arguments,
            capabilities,
            "alice",
            TakeoverPolicy.RESUME,
            clock().instant(),
            Duration.ofHours(1));
    ArrayNode journal = JsonNodeFactory.instance.arrayNode();
    journal.addObject().put("step", "one");
    return TaskRecord.of(taskId, "exec-" + taskId, request, journal);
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
    content.add(request.principal());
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
    return content;
  }

  private static String tree(JsonNode tree) {
    return tree == null ? null : TaskJson.write(tree);
  }

  private static TaskRecord withMessage(TaskRecord task, String message) {
    TaskPhase phase = task.phase();
    return task.withPhase(
        new TaskPhase(phase.state(), message, phase.lastUpdatedAt(), phase.outcome()));
  }

  private static TaskRecord appendingOneCharacter(TaskRecord task) {
    String message = task.phase().statusMessage();
    return withMessage(task, (message == null ? "" : message) + "x");
  }

  private static <T> List<T> runConcurrently(int threads, Callable<T> work) {
    ExecutorService executor = Executors.newFixedThreadPool(threads);
    try {
      CountDownLatch start = new CountDownLatch(1);
      List<Future<T>> futures = new ArrayList<>();
      for (int i = 0; i < threads; i++) {
        futures.add(
            executor.submit(() -> {
              start.await();
              return work.call();
            }));
      }
      start.countDown();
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

      assertThat(store().get(TASK_ID)).map(TaskStoreContract::content).contains(content(task));
    }

    /** Creating an ID that exists fails and names the ID. */
    @Test
    void creating_an_existing_id_fails() {
      TaskStore store = store();
      store.create(working(TASK_ID));
      TaskRecord again = working(TASK_ID);

      assertThatThrownBy(() -> store.create(again))
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage(TASK_ID_MESSAGE_PREFIX + TASK_ID);
    }

    /** A failed create leaves the first task in place. */
    @Test
    void a_failed_create_leaves_the_first_task_in_place() {
      TaskStore store = store();
      TaskRecord first = store.create(working(TASK_ID));
      TaskRecord again = withMessage(working(TASK_ID), "second");

      assertThatThrownBy(() -> store.create(again)).isInstanceOf(IllegalStateException.class);

      assertThat(store.get(TASK_ID)).map(TaskStoreContract::content).contains(content(first));
    }

    /** Create returns the record it was given. */
    @Test
    void create_returns_the_record_given() {
      TaskRecord task = working(TASK_ID);

      TaskRecord created = store().create(task);

      assertThat(content(created)).isEqualTo(content(task));
    }
  }

  /** The behaviour of {@link TaskStore#get}. */
  @Nested
  class Get {

    /** An ID nobody created reads as empty. */
    @Test
    void an_unknown_id_is_empty() {
      assertThat(store().get("nobody")).isEmpty();
    }

    /** A read returns the record that was stored. */
    @Test
    void a_read_returns_the_stored_record() {
      TaskRecord task = store().create(working(TASK_ID));

      Optional<TaskRecord> read = store().get(TASK_ID);

      assertThat(read).map(TaskStoreContract::content).contains(content(task));
    }
  }

  /** The behaviour of {@link TaskStore#update}. */
  @Nested
  class Update {

    /** Updating an unknown ID is empty, and the mutation is never called. */
    @Test
    void an_unknown_id_is_empty_and_the_mutation_never_runs() {
      AtomicBoolean ran = new AtomicBoolean();

      Optional<TaskRecord> result =
          store()
              .update(
                  "nobody",
                  task -> {
                    ran.set(true);
                    return task;
                  });

      assertThat(result).isEmpty();
      assertThat(ran).isFalse();
    }

    /** The mutation receives the record as currently stored. */
    @Test
    void the_mutation_sees_the_current_record() {
      TaskStore store = store();
      store.create(working(TASK_ID));
      store.update(TASK_ID, task -> withMessage(task, SEEN));
      List<String> received = new ArrayList<>();

      store.update(
          TASK_ID,
          task -> {
            received.add(task.phase().statusMessage());
            return task;
          });

      assertThat(received).isNotEmpty().allMatch(SEEN::equals);
    }

    /** Update returns what a later read returns. */
    @Test
    void the_result_is_what_a_later_get_returns() {
      TaskStore store = store();
      store.create(working(TASK_ID));

      Optional<TaskRecord> updated = store.update(TASK_ID, task -> withMessage(task, "changed"));

      assertThat(updated).isPresent();
      assertThat(updated.orElseThrow().phase().statusMessage()).isEqualTo("changed");
      assertThat(store.get(TASK_ID))
          .map(TaskStoreContract::content)
          .contains(content(updated.orElseThrow()));
    }

    /** A mutation that returns its input still succeeds, and changes nothing. */
    @Test
    void a_mutation_returning_its_input_unchanged_succeeds() {
      TaskStore store = store();
      TaskRecord task = store.create(working(TASK_ID));

      Optional<TaskRecord> result = store.update(TASK_ID, UnaryOperator.identity());

      assertThat(result).map(TaskStoreContract::content).contains(content(task));
      assertThat(store.get(TASK_ID)).map(TaskStoreContract::content).contains(content(task));
    }

    /** A mutation that returns null fails, and the stored record is untouched. */
    @Test
    void a_null_mutation_result_fails() {
      TaskStore store = store();
      TaskRecord task = store.create(working(TASK_ID));
      UnaryOperator<TaskRecord> returningNull = current -> null;

      assertThatThrownBy(() -> store.update(TASK_ID, returningNull))
          .isInstanceOf(NullPointerException.class);

      assertThat(store.get(TASK_ID)).map(TaskStoreContract::content).contains(content(task));
    }

    /** Settling a record that already completed changes nothing. */
    @Test
    void terminal_records_stay_terminal() {
      TaskStore store = store();
      Instant now = clock().instant();
      JsonNode result = JsonNodeFactory.instance.objectNode().put(ANSWER, 42);
      JsonNode error = JsonNodeFactory.instance.objectNode().put("code", -32603);
      store.create(working(TASK_ID));
      store.update(TASK_ID, task -> task.settle(TaskState.COMPLETED, result, now));

      Optional<TaskRecord> after =
          store.update(TASK_ID, task -> task.settle(TaskState.FAILED, error, now));

      TaskPhase phase = store.get(TASK_ID).orElseThrow().phase();
      assertThat(after).isPresent();
      assertThat(phase.state()).isEqualTo(TaskState.COMPLETED);
      assertThat(phase.outcome().get(ANSWER).asInt()).isEqualTo(42);
    }
  }

  /** The behaviour of the store under contention. */
  @Nested
  class Concurrency {

    private static final int THREADS = 4;
    private static final int UPDATES_PER_THREAD = 200;

    /** Every update is applied exactly once, however many threads race. */
    @Test
    void concurrent_updates_apply_every_mutation_exactly_once() {
      TaskStore store = store();
      store.create(working(TASK_ID));
      AtomicInteger calls = new AtomicInteger();

      assertTimeoutPreemptively(
          TIMEOUT,
          () ->
              runConcurrently(
                  THREADS,
                  () -> {
                    for (int i = 0; i < UPDATES_PER_THREAD; i++) {
                      store.update(
                          TASK_ID,
                          task -> {
                            calls.incrementAndGet();
                            return appendingOneCharacter(task);
                          });
                    }
                    return null;
                  }));

      String message = store.get(TASK_ID).orElseThrow().phase().statusMessage();
      assertThat(message).hasSize(THREADS * UPDATES_PER_THREAD);
      assertThat(calls.get()).isGreaterThanOrEqualTo(THREADS * UPDATES_PER_THREAD);
    }

    /** When threads create one ID at once, exactly one wins and the rest fail. */
    @Test
    void concurrent_creates_of_one_id_succeed_once() {
      TaskStore store = store();
      int threads = 8;

      List<Boolean> outcomes =
          assertTimeoutPreemptively(
              TIMEOUT,
              () ->
                  runConcurrently(
                      threads,
                      () -> {
                        try {
                          store.create(working(TASK_ID));
                          return true;
                        } catch (IllegalStateException _) {
                          return false;
                        }
                      }));

      assertThat(outcomes).filteredOn(created -> created).hasSize(1);
      assertThat(outcomes).filteredOn(created -> !created).hasSize(threads - 1);
    }
  }

  /** The store's handling of the JSON trees it is given. */
  @Nested
  class Trees {

    /** Creating and updating a task never changes the trees the caller passed in. */
    @Test
    void stored_trees_are_never_mutated_by_the_store() {
      TaskStore store = store();
      Instant now = clock().instant();
      TaskRecord task = working(TASK_ID);
      JsonNode arguments = task.request().arguments();
      JsonNode capabilities = task.request().clientCapabilities();
      JsonNode journal = task.journal();
      JsonNode outcome = JsonNodeFactory.instance.objectNode().put(ANSWER, 42);
      JsonNode argumentsBefore = arguments.deepCopy();
      JsonNode capabilitiesBefore = capabilities.deepCopy();
      JsonNode journalBefore = journal.deepCopy();
      JsonNode outcomeBefore = outcome.deepCopy();

      store.create(task);
      store.update(TASK_ID, current -> withMessage(current, "one"));
      store.update(TASK_ID, current -> withMessage(current, "two"));
      store.update(TASK_ID, current -> current.settle(TaskState.COMPLETED, outcome, now));

      assertThat(arguments).isEqualTo(argumentsBefore);
      assertThat(capabilities).isEqualTo(capabilitiesBefore);
      assertThat(journal).isEqualTo(journalBefore);
      assertThat(outcome).isEqualTo(outcomeBefore);
    }
  }
}
