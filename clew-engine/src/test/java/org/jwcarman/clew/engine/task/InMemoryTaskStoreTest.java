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

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class InMemoryTaskStoreTest {

  private final InMemoryTaskStore store = new InMemoryTaskStore();

  @Test
  void create_then_get_resolves_immediately() {
    TaskRecord task = store.create(TaskFixtures.working("t1"));

    assertThat(store.get("t1")).containsSame(task);
  }

  @Test
  void create_refuses_a_duplicate_task_id() {
    store.create(TaskFixtures.working("t1"));
    TaskRecord again = TaskFixtures.working("t1");

    assertThatThrownBy(() -> store.create(again)).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void get_of_an_absent_task_is_empty() {
    assertThat(store.get("nope")).isEmpty();
  }

  @Test
  void a_claim_of_an_absent_task_is_empty() {
    Lease lease = new Lease("node-a", T0.plusSeconds(30), "token");

    assertThat(store.claim("nope", lease, T0)).isEmpty();
  }

  @Test
  void a_claim_needs_a_task_id() {
    Lease lease = new Lease("node-a", T0.plusSeconds(30), "token");

    assertThatThrownBy(() -> store.claim(null, lease, T0)).isInstanceOf(NullPointerException.class);
  }

  @Test
  void a_fenced_write_needs_the_held_lease() {
    store.create(TaskFixtures.working("t1"));
    Lease next = new Lease("node-a", T0.plusSeconds(30), "token");

    assertThatThrownBy(() -> store.renewLease("t1", null, next))
        .isInstanceOf(NullPointerException.class);
  }

  @Test
  void a_settle_into_a_state_that_is_not_final_is_refused() {
    store.create(TaskFixtures.working("t1"));
    Lease lease = new Lease("node-a", T0.plusSeconds(30), "token");
    JsonNode outcome = JsonNodeFactory.instance.objectNode();

    assertThatThrownBy(() -> store.settle("t1", lease, TaskState.WORKING, outcome, T0))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("working");
  }

  @Test
  void get_needs_a_task_id() {
    assertThatThrownBy(() -> store.get(null)).isInstanceOf(NullPointerException.class);
  }

  @Test
  void a_claim_stores_and_returns_the_claimed_task() {
    store.create(TaskFixtures.working("t1"));
    Lease lease = new Lease("node-a", T0.plusSeconds(30), "token");

    TaskRecord claimed = store.claim("t1", lease, T0).orElseThrow();

    assertThat(claimed.lease()).isEqualTo(lease);
    assertThat(store.get("t1")).containsSame(claimed);
  }

  @Test
  void a_claim_is_atomic_under_contention() throws Exception {
    store.create(TaskFixtures.working("t1"));
    int contenders = 64;
    CountDownLatch start = new CountDownLatch(1);
    List<Future<Boolean>> outcomes = new ArrayList<>();
    try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int i = 0; i < contenders; i++) {
        String owner = "node-" + i;
        outcomes.add(executor.submit(() -> claim(start, owner)));
      }
      start.countDown();
    }

    assertThat(winners(outcomes)).isEqualTo(1);
  }

  @Test
  void expired_records_are_evicted_no_more_than_once_a_minute() {
    store.create(TaskFixtures.working("old", Duration.ofSeconds(80)));

    store.create(createdAt("a", T0.plusSeconds(61)));
    assertThat(store.get("old")).as("the sweep ran, but it is not yet expired").isPresent();

    store.create(createdAt("b", T0.plusSeconds(91)));
    assertThat(store.get("old")).as("expired, but the next sweep is not due").isPresent();

    store.create(createdAt("c", T0.plusSeconds(121)));
    assertThat(store.get("old")).as("the next sweep ran").isEmpty();
    assertThat(store.get("a")).isPresent();
  }

  @Test
  void a_sweep_that_is_not_due_leaves_expired_records_for_the_next_one() {
    store.create(TaskFixtures.working("short", Duration.ofSeconds(10)));

    store.create(createdAt("a", T0.plusSeconds(59)));
    assertThat(store.get("short")).isPresent();

    store.create(createdAt("b", T0.plusSeconds(60)));
    assertThat(store.get("short")).isEmpty();
  }

  @Test
  void a_sweep_judges_expiry_by_the_creation_time_of_the_task_being_created() {
    store.create(TaskFixtures.working("short", Duration.ofSeconds(90)));

    store.create(createdAt("a", T0.plusSeconds(89)));
    assertThat(store.get("short")).as("live at the sweep, though not at its ttl").isPresent();
  }

  @Test
  void get_returns_an_expired_task_until_it_is_swept() {
    TaskRecord task = store.create(TaskFixtures.working("short", Duration.ofSeconds(10)));

    assertThat(store.get("short")).containsSame(task);
    assertThat(task.expired(T0.plusSeconds(10))).isTrue();
  }

  /** A working task created at {@code at}. */
  private static TaskRecord createdAt(String taskId, Instant at) {
    TaskRecord task = TaskFixtures.working(taskId);
    return task.withRequest(task.request().toBuilder().createdAt(at).build());
  }

  private Boolean claim(CountDownLatch start, String owner) throws InterruptedException {
    start.await();
    Lease mine = new Lease(owner, T0.plusSeconds(30), "token");
    return store.claim("t1", mine, T0).isPresent();
  }

  private static int winners(List<Future<Boolean>> outcomes)
      throws InterruptedException, ExecutionException {
    int winners = 0;
    for (Future<Boolean> outcome : outcomes) {
      if (outcome.get()) {
        winners++;
      }
    }
    return winners;
  }
}
