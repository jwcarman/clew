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
import static org.jwcarman.clew.engine.task.TaskFixtures.T0;
import static org.jwcarman.clew.engine.task.TaskRunnerTest.JSON;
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
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.StepKey;
import org.jwcarman.clew.api.TakeoverPolicy;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.node.ObjectNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class TaskTakeoverTest {

  private static final String ID = "task-1";

  private final ManualClock clock = new ManualClock(T0);
  private final InMemoryTaskStore store = new InMemoryTaskStore(clock);
  private final TrackedThreads threads = new TrackedThreads();
  private final TaskRunner nodeA =
      new TaskRunner(
          store, settings(NODE_A, 1_048_576), SERVICES, clock, threads, new ManualHeartbeat());
  private final TaskRunner nodeB =
      new TaskRunner(
          store, settings(NODE_B, 1_048_576), SERVICES, clock, threads, new ManualHeartbeat());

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
  void stop_both_nodes() throws InterruptedException {
    nodeA.close();
    nodeB.close();
    threads.joinAll();
    runnerLogger.detachAppender(logs);
    runnerLogger.setLevel(originalLevel);
    runnerLogger.setAdditive(originalAdditive);
    logs.stop();
  }

  private List<String> warnings() {
    return logs.list.stream()
        .filter(e -> e.getLevel() == Level.WARN)
        .map(ILoggingEvent::getFormattedMessage)
        .toList();
  }

  private TaskRecord stored() {
    return store.get(ID).orElseThrow();
  }

  private static Function<String, TaskWork> never(AtomicBoolean asked) {
    return tool -> {
      asked.set(true);
      return (record, ctx) -> RESULT;
    };
  }

  @Nested
  class Resume_policy {

    @Test
    void takeover_replays_recorded_steps_and_reruns_the_unfinished_one()
        throws InterruptedException {
      AtomicInteger one = new AtomicInteger();
      AtomicInteger two = new AtomicInteger();
      AtomicInteger threeOnB = new AtomicInteger();
      List<StepKey> threeKeys = new CopyOnWriteArrayList<>();
      AtomicBoolean onA = new AtomicBoolean(true);
      CountDownLatch inThree = new CountDownLatch(1);
      CountDownLatch never = new CountDownLatch(1);
      TaskWork work =
          (record, ctx) -> {
            ctx.step("one", Integer.class, one::incrementAndGet);
            ctx.step("two", Integer.class, two::incrementAndGet);
            String three =
                ctx.step(
                    "three",
                    String.class,
                    key -> {
                      threeKeys.add(key);
                      if (onA.getAndSet(false)) {
                        inThree.countDown();
                        try {
                          never.await();
                        } catch (InterruptedException e) {
                          Thread.currentThread().interrupt();
                          throw new IllegalStateException("node A went away", e);
                        }
                      }
                      threeOnB.incrementAndGet();
                      return "three";
                    });
            ObjectNode result = RESULT.deepCopy();
            result.put("three", three);
            return result;
          };
      TaskRecord record = claimed(ID, NODE_A, TakeoverPolicy.RESUME);
      store.create(record);
      nodeA.start(record, work);
      inThree.await();
      nodeA.close();
      threads.joinAll();
      assertThat(stored().journal()).hasSize(2);

      clock.advance(LEASE);
      Optional<TaskRecord> taken = nodeB.takeOverIfAbandoned(stored(), tool -> work);
      threads.joinAll();

      assertThat(taken).isPresent();
      assertThat(taken.get().lease().owner()).isEqualTo(NODE_B);
      assertThat(one).hasValue(1);
      assertThat(two).hasValue(1);
      assertThat(threeOnB).hasValue(1);
      assertThat(threeKeys).hasSize(2);
      assertThat(threeKeys.get(1)).isEqualTo(threeKeys.get(0));
      assertThat(threeKeys.get(0)).isEqualTo(new StepKey("exec-" + ID, "three", 2));
      assertThat(stored().phase().state()).isEqualTo(TaskState.COMPLETED);
      assertThat(stored().phase().outcome().get("three").asString()).isEqualTo("three");
      assertThat(warnings()).isEmpty();
    }

    @Test
    void only_one_node_takes_over() throws InterruptedException {
      store.create(claimed(ID, NODE_A, TakeoverPolicy.RESUME));
      clock.advance(LEASE);
      TaskRecord read = stored();
      AtomicInteger runs = new AtomicInteger();
      Function<String, TaskWork> counting =
          tool ->
              (record, ctx) -> {
                runs.incrementAndGet();
                return RESULT;
              };

      Optional<TaskRecord> first = nodeB.takeOverIfAbandoned(read, counting);
      Optional<TaskRecord> second = nodeA.takeOverIfAbandoned(read, counting);
      threads.joinAll();

      assertThat(first).isPresent();
      assertThat(second).isEmpty();
      assertThat(runs).hasValue(1);
    }

    @Test
    void a_task_whose_tool_is_gone_fails_as_lost() throws InterruptedException {
      store.create(claimed(ID, NODE_A, TakeoverPolicy.RESUME));
      clock.advance(LEASE);

      Optional<TaskRecord> taken = nodeB.takeOverIfAbandoned(stored(), tool -> null);
      threads.joinAll();

      assertThat(taken).isPresent();
      assertThat(stored().phase().state()).isEqualTo(TaskState.FAILED);
      assertThat(stored().phase().outcome().get("message").asString())
          .isEqualTo("Task execution was lost");
      assertThat(warnings())
          .singleElement()
          .asString()
          .contains(ID)
          .contains("'job'")
          .contains("node-b");
    }
  }

  @Nested
  class Fail_policy {

    @Test
    void fail_policy_marks_the_task_failed_with_execution_lost() {
      store.create(claimed(ID, NODE_A, TakeoverPolicy.FAIL));
      AtomicBoolean asked = new AtomicBoolean();
      clock.advance(LEASE);

      Optional<TaskRecord> taken = nodeB.takeOverIfAbandoned(stored(), never(asked));

      ObjectNode lost = JSON.createObjectNode();
      lost.put("code", -32603);
      lost.put("message", "Task execution was lost");
      assertThat(taken).isPresent();
      assertThat(stored().phase().state()).isEqualTo(TaskState.FAILED);
      assertThat(stored().phase().outcome()).isEqualTo(lost);
      assertThat(stored().lease()).isNull();
      assertThat(asked).isFalse();
      assertThat(threads.threads()).isEmpty();
    }
  }

  @Nested
  class Left_alone {

    @Test
    void a_live_lease_is_not_taken_over() {
      store.create(claimed(ID, NODE_A, TakeoverPolicy.RESUME));
      TaskRecord before = stored();
      AtomicBoolean asked = new AtomicBoolean();
      clock.advance(LEASE.minus(Duration.ofSeconds(1)));

      Optional<TaskRecord> taken = nodeB.takeOverIfAbandoned(before, never(asked));

      assertThat(taken).isEmpty();
      assertThat(stored()).isEqualTo(before);
      assertThat(asked).isFalse();
    }

    @Test
    void a_task_waiting_for_input_is_not_taken_over() {
      TaskRecord parked =
          claimed(ID, NODE_A, TakeoverPolicy.RESUME)
              .awaitInput("name", JSON.createObjectNode(), JSON.createArrayNode(), T0);
      store.create(parked);
      AtomicBoolean asked = new AtomicBoolean();
      clock.advance(LEASE);

      assertThat(nodeB.takeOverIfAbandoned(parked, never(asked))).isEmpty();
      assertThat(stored()).isEqualTo(parked);
      assertThat(asked).isFalse();
    }
  }
}
