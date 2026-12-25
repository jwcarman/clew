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

  /** A store that records the limit of each search and fails on demand. */
  private static final class SearchedStore extends ForwardingTaskStore {

    private final List<Integer> limits = new CopyOnWriteArrayList<>();
    private volatile boolean searchFails;
    private volatile String unreadable;

    SearchedStore() {
      super(new InMemoryTaskStore());
    }

    @Override
    public List<String> abandoned(Instant now, int limit) {
      limits.add(limit);
      if (searchFails) {
        throw new IllegalStateException("the store is down");
      }
      return super.abandoned(now, limit);
    }

    @Override
    public Optional<TaskRecord> get(String taskId) {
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

  @Test
  void a_search_asks_only_for_what_the_node_has_room_for() throws InterruptedException {
    CountDownLatch finish = new CountDownLatch(1);
    TaskWork held =
        (task, ctx) -> {
          try {
            finish.await();
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
          }
          return RESULT;
        };
    nodeB.takeOverAbandoned(tool -> held);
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
