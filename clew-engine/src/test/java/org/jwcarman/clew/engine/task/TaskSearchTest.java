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
import static org.jwcarman.clew.engine.task.TaskRunnerTest.LEASE;
import static org.jwcarman.clew.engine.task.TaskRunnerTest.NODE_A;
import static org.jwcarman.clew.engine.task.TaskRunnerTest.NODE_B;
import static org.jwcarman.clew.engine.task.TaskRunnerTest.RESULT;
import static org.jwcarman.clew.engine.task.TaskRunnerTest.SERVICES;
import static org.jwcarman.clew.engine.task.TaskRunnerTest.claimed;
import static org.jwcarman.clew.engine.task.TaskRunnerTest.settings;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.tool.TakeoverPolicy;
import org.slf4j.LoggerFactory;

/** The runner's own search for abandoned tasks: no test here reads a task to move it along. */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class TaskSearchTest {

  private static final Function<String, TaskWork> WORK = tool -> (task, ctx) -> RESULT;
  private static final int MAX_RUNNING = 2;

  private final ManualClock clock = new ManualClock(T0);
  private final SearchedStore store = new SearchedStore();
  private final TrackedThreads threads = new TrackedThreads();
  private final ManualHeartbeat heartbeat = new ManualHeartbeat();
  private final TaskRunner nodeB =
      new TaskRunner(store, capped(), SERVICES, clock, threads, heartbeat);

  private final Logger runnerLogger = (Logger) LoggerFactory.getLogger(TaskRunner.class);
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
  private boolean originalAdditive;

  /**
   * A store that records the limit of each search, fails on demand, and finds tasks in the order of
   * their IDs.
   */
  private static final class SearchedStore extends ForwardingTaskStore {

    private final List<Integer> limits = new CopyOnWriteArrayList<>();
    private final List<String> reads = new CopyOnWriteArrayList<>();
    private volatile boolean searchFails;
    private volatile String unreadable;
    private volatile Runnable whileSearching = () -> {};

    SearchedStore() {
      super(new InMemoryTaskStore());
    }

    @Override
    public List<String> abandoned(Instant now, int limit) {
      limits.add(limit);
      if (searchFails) {
        throw new IllegalStateException("the store is down");
      }
      List<String> found =
          super.abandoned(now, Integer.MAX_VALUE).stream().sorted().limit(limit).toList();
      whileSearching.run();
      return found;
    }

    @Override
    public Optional<TaskRecord> get(String taskId) {
      reads.add(taskId);
      if (taskId.equals(unreadable)) {
        throw new IllegalStateException("unreadable");
      }
      return super.get(taskId);
    }
  }

  private static TaskSettings capped() {
    TaskSettings base = settings(NODE_B, 1_048_576);
    TaskSettings.Limits limits = base.limits();
    return new TaskSettings(
        base.ttl(),
        base.pollInterval(),
        base.leaseDuration(),
        base.heartbeatInterval(),
        base.maxJournalBytes(),
        base.nodeId(),
        new TaskSettings.Limits(
            MAX_RUNNING,
            limits.statusInterval(),
            limits.maxAttempts(),
            limits.maxActive(),
            limits.maxActivePerOwner()));
  }

  @BeforeEach
  void capture_runner_logs() {
    originalAdditive = runnerLogger.isAdditive();
    runnerLogger.setAdditive(false);
    logs.start();
    runnerLogger.addAppender(logs);
  }

  @AfterEach
  void stop_the_node() throws InterruptedException {
    nodeB.close();
    threads.joinAll();
    runnerLogger.detachAppender(logs);
    runnerLogger.setAdditive(originalAdditive);
    logs.stop();
  }

  private void search() throws InterruptedException {
    heartbeat.beat();
    threads.joinAll();
  }

  private TaskState state(String taskId) {
    return store.get(taskId).orElseThrow().phase().state();
  }

  private List<String> warnings() {
    return logs.list.stream()
        .filter(event -> event.getLevel() == Level.WARN)
        .map(ILoggingEvent::getFormattedMessage)
        .toList();
  }

  @Test
  void a_lost_task_is_resumed_once_its_lease_expires() throws InterruptedException {
    store.create(claimed("lost", NODE_A, TakeoverPolicy.RESUME));
    nodeB.takeOverAbandoned(WORK);

    search();
    assertThat(state("lost")).isEqualTo(TaskState.WORKING);

    clock.advance(LEASE);
    search();
    assertThat(state("lost")).isEqualTo(TaskState.COMPLETED);
  }

  @Test
  void a_lost_fail_policy_task_is_failed() throws InterruptedException {
    store.create(claimed("lost", NODE_A, TakeoverPolicy.FAIL));
    nodeB.takeOverAbandoned(WORK);
    clock.advance(LEASE);

    search();

    assertThat(state("lost")).isEqualTo(TaskState.FAILED);
  }

  @Test
  void a_task_whose_tool_is_not_here_is_left_for_another_node() throws InterruptedException {
    store.create(claimed("lost", NODE_A, TakeoverPolicy.RESUME));
    nodeB.takeOverAbandoned(tool -> null);
    clock.advance(LEASE);
    TaskRecord before = store.get("lost").orElseThrow();

    search();

    assertThat(store.get("lost")).contains(before);
  }

  /** Work that runs until the latch opens. */
  private static TaskWork until(CountDownLatch finish) {
    return (task, ctx) -> {
      try {
        finish.await();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(e);
      }
      return RESULT;
    };
  }

  @Test
  void a_search_takes_what_the_node_has_room_for_and_a_full_node_does_not_search()
      throws InterruptedException {
    CountDownLatch finish = new CountDownLatch(1);
    nodeB.takeOverAbandoned(tool -> until(finish));
    List<String> parked = List.of("parked-1", "parked-2", "parked-3");
    parked.forEach(taskId -> store.create(claimed(taskId, NODE_A, TakeoverPolicy.RESUME)));
    clock.advance(LEASE);

    heartbeat.beat();
    heartbeat.beat();
    assertThat(store.limits).containsExactly(MAX_RUNNING);
    assertThat(threads.threads()).hasSize(MAX_RUNNING);

    finish.countDown();
    threads.joinAll();
    search();
    assertThat(store.limits).containsExactly(MAX_RUNNING, MAX_RUNNING);
    assertThat(parked).allSatisfy(id -> assertThat(state(id)).isEqualTo(TaskState.COMPLETED));
  }

  @Test
  void a_task_without_its_tool_here_does_not_hide_another_from_a_nearly_full_node()
      throws InterruptedException {
    CountDownLatch finish = new CountDownLatch(1);
    store.create(claimed("a-running", NODE_A, TakeoverPolicy.RESUME));
    clock.advance(LEASE);
    nodeB.takeOverIfAbandoned(store.get("a-running").orElseThrow(), tool -> until(finish));
    TaskRecord gone = claimed("b-gone", NODE_A, TakeoverPolicy.RESUME);
    store.create(gone.withRequest(gone.request().toBuilder().toolName("removed").build()));
    store.create(claimed("c-lost", NODE_A, TakeoverPolicy.RESUME));
    nodeB.takeOverAbandoned(tool -> "removed".equals(tool) ? null : WORK.apply(tool));

    heartbeat.beat();
    finish.countDown();
    threads.joinAll();

    assertThat(state("c-lost")).isEqualTo(TaskState.COMPLETED);
    assertThat(state("b-gone")).isEqualTo(TaskState.WORKING);
  }

  @Test
  void a_search_stops_once_the_node_is_full() throws InterruptedException {
    CountDownLatch finish = new CountDownLatch(1);
    store.create(claimed("a-running", NODE_A, TakeoverPolicy.RESUME));
    clock.advance(LEASE);
    nodeB.takeOverIfAbandoned(store.get("a-running").orElseThrow(), tool -> until(finish));
    store.create(claimed("b-lost", NODE_A, TakeoverPolicy.RESUME));
    store.create(claimed("c-lost", NODE_A, TakeoverPolicy.RESUME));
    nodeB.takeOverAbandoned(tool -> until(finish));

    heartbeat.beat();
    List<String> read = List.copyOf(store.reads);
    finish.countDown();
    threads.joinAll();

    assertThat(read).contains("b-lost").doesNotContain("c-lost");
    assertThat(state("b-lost")).isEqualTo(TaskState.COMPLETED);
    assertThat(state("c-lost")).isEqualTo(TaskState.WORKING);
  }

  @Test
  void of_two_nodes_that_find_the_same_task_at_once_one_runs_it() throws InterruptedException {
    AtomicInteger runs = new AtomicInteger();
    Function<String, TaskWork> counted =
        tool ->
            (task, ctx) -> {
              runs.incrementAndGet();
              return RESULT;
            };
    ManualHeartbeat otherHeartbeat = new ManualHeartbeat();
    try (TaskRunner nodeC =
        new TaskRunner(
            store, settings("node-c", 1_048_576), SERVICES, clock, threads, otherHeartbeat)) {
      store.create(claimed("lost", NODE_A, TakeoverPolicy.RESUME));
      clock.advance(LEASE);
      nodeB.takeOverAbandoned(counted);
      nodeC.takeOverAbandoned(counted);
      CountDownLatch bothFound = new CountDownLatch(2);
      store.whileSearching =
          () -> {
            bothFound.countDown();
            try {
              bothFound.await();
            } catch (InterruptedException _) {
              Thread.currentThread().interrupt();
            }
          };

      Thread other = Thread.ofVirtual().start(otherHeartbeat::beat);
      heartbeat.beat();
      other.join();
      threads.joinAll();
    }

    assertThat(runs).hasValue(1);
    assertThat(state("lost")).isEqualTo(TaskState.COMPLETED);
  }

  @Test
  void a_search_under_way_as_the_runner_closes_takes_nothing() throws InterruptedException {
    store.create(claimed("lost", NODE_A, TakeoverPolicy.RESUME));
    clock.advance(LEASE);
    TaskRecord before = store.get("lost").orElseThrow();
    nodeB.takeOverAbandoned(WORK);
    store.whileSearching = nodeB::close;

    search();

    assertThat(store.limits).hasSize(1);
    assertThat(store.get("lost")).contains(before);
  }

  @Test
  void one_task_that_cannot_be_read_does_not_hold_back_another() throws InterruptedException {
    store.create(claimed("bad", NODE_A, TakeoverPolicy.RESUME));
    store.create(claimed("good", NODE_A, TakeoverPolicy.RESUME));
    store.unreadable = "bad";
    nodeB.takeOverAbandoned(WORK);
    clock.advance(LEASE);

    search();

    assertThat(state("good")).isEqualTo(TaskState.COMPLETED);
    assertThat(warnings())
        .containsExactly("Taking over task bad failed; the next search tries again");
  }

  @Test
  void a_search_that_fails_is_logged_and_the_next_one_works() throws InterruptedException {
    store.create(claimed("lost", NODE_A, TakeoverPolicy.RESUME));
    nodeB.takeOverAbandoned(WORK);
    clock.advance(LEASE);
    store.searchFails = true;

    search();
    assertThat(warnings())
        .containsExactly("Looking for abandoned tasks failed; the next search tries again");

    store.searchFails = false;
    search();
    assertThat(state("lost")).isEqualTo(TaskState.COMPLETED);
  }

  @Test
  void closing_the_runner_ends_the_search() {
    nodeB.takeOverAbandoned(WORK);

    nodeB.close();

    assertThat(heartbeat.allClosed()).isTrue();
    assertThatThrownBy(() -> nodeB.takeOverAbandoned(WORK))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("The task runner is closed");
  }

  @Test
  void a_runner_looks_only_once() throws InterruptedException {
    nodeB.takeOverAbandoned(WORK);

    assertThatThrownBy(() -> nodeB.takeOverAbandoned(WORK))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("The task runner already looks for abandoned tasks");

    search();
    assertThat(store.limits).hasSize(1);
  }
}
