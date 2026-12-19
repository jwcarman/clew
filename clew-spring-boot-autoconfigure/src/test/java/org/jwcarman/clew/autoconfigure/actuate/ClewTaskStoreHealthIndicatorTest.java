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
package org.jwcarman.clew.autoconfigure.actuate;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.autoconfigure.LogCapture;
import org.jwcarman.clew.engine.task.ActiveCounts;
import org.jwcarman.clew.engine.task.InMemoryTaskStore;
import org.jwcarman.clew.engine.task.Lease;
import org.jwcarman.clew.engine.task.TaskIds;
import org.jwcarman.clew.engine.task.TaskRecord;
import org.jwcarman.clew.engine.task.TaskState;
import org.jwcarman.clew.engine.task.TaskStore;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewTaskStoreHealthIndicatorTest {

  @Nested
  class The_in_memory_store {

    @Test
    void memory_is_up_without_a_call() {
      CountingClock clock = new CountingClock();
      InMemoryTaskStore store = new InMemoryTaskStore(clock);
      int before = clock.reads.get();

      Health health = new ClewTaskStoreHealthIndicator(store).health();

      assertThat(health.getStatus()).isEqualTo(Status.UP);
      assertThat(health.getDetails()).containsExactly(Map.entry("store", "memory"));
      // Every read of the in-memory store asks its clock the time; the check asked nothing.
      assertThat(clock.reads).hasValue(before);
      store.get(TaskIds.newId());
      assertThat(clock.reads).hasValue(before + 1);
    }
  }

  @Nested
  class A_durable_store {

    @Test
    void a_reachable_store_is_up_with_its_name() {
      ProbeStore store = new ProbeStore(_ -> Optional.empty());

      Health health = new ClewTaskStoreHealthIndicator(store).health();

      assertThat(health.getStatus()).isEqualTo(Status.UP);
      assertThat(health.getDetails())
          .containsOnlyKeys("store")
          .containsEntry("store", "ProbeStore");
      assertThat(store.reads)
          .singleElement()
          .satisfies(id -> assertThat(TaskIds.wellFormed(id)).isTrue());
    }

    @Test
    void each_check_reads_the_store_again() {
      ProbeStore store = new ProbeStore(_ -> Optional.empty());
      ClewTaskStoreHealthIndicator indicator = new ClewTaskStoreHealthIndicator(store);

      indicator.health();
      indicator.health();

      assertThat(store.reads).hasSize(2).doesNotHaveDuplicates();
    }

    @Test
    void an_anonymous_failure_is_named_by_its_class() {
      ProbeStore store =
          new ProbeStore(_ -> {
            throw new IllegalStateException("secret") {};
          });
      List<Health> checked = new ArrayList<>();

      LogCapture.capture(
          ClewTaskStoreHealthIndicator.class,
          Level.WARN,
          () -> checked.add(new ClewTaskStoreHealthIndicator(store).health()));

      assertThat(checked.getFirst().getDetails().get("error"))
          .asString()
          .startsWith(ClewTaskStoreHealthIndicatorTest.class.getName() + "$")
          .doesNotContain("secret");
    }

    @Test
    void a_failure_reports_the_class_not_the_message() {
      ProbeStore store =
          new ProbeStore(_ -> {
            throw new IllegalStateException("Cannot reach jdbc:postgresql://secret");
          });
      ClewTaskStoreHealthIndicator indicator = new ClewTaskStoreHealthIndicator(store);
      List<Health> checked = new ArrayList<>();

      List<ILoggingEvent> logged =
          LogCapture.capture(
              ClewTaskStoreHealthIndicator.class,
              Level.WARN,
              () -> checked.add(indicator.health()));

      Health health = checked.getFirst();
      assertThat(health.getStatus()).isEqualTo(Status.DOWN);
      assertThat(health.getDetails())
          .containsOnlyKeys("store", "error")
          .containsEntry("store", "ProbeStore")
          .containsEntry("error", "IllegalStateException");
      assertThat(health.toString()).doesNotContain("secret");
      // The operator's log has the whole failure.
      assertThat(logged)
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getThrowableProxy().getMessage()).contains("secret");
          });
    }
  }

  /** A clock that counts how often it is read. */
  private static final class CountingClock extends Clock {
    private final AtomicInteger reads = new AtomicInteger();

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      reads.incrementAndGet();
      return Instant.EPOCH;
    }
  }

  /** A third-party store whose only working call is {@code get}, answered by {@code reads}. */
  private static final class ProbeStore implements TaskStore {
    private final Function<String, Optional<TaskRecord>> answer;
    private final List<String> reads = new ArrayList<>();

    ProbeStore(Function<String, Optional<TaskRecord>> answer) {
      this.answer = answer;
    }

    @Override
    public Optional<TaskRecord> get(String taskId) {
      reads.add(taskId);
      return answer.apply(taskId);
    }

    @Override
    public TaskRecord create(TaskRecord initial) {
      throw new UnsupportedOperationException();
    }

    @Override
    public Optional<TaskRecord> claim(String taskId, Lease lease, Instant now) {
      throw new UnsupportedOperationException();
    }

    @Override
    public Optional<TaskRecord> failAbandoned(String taskId, JsonNode error, Instant now) {
      throw new UnsupportedOperationException();
    }

    @Override
    public boolean renewLease(String taskId, Lease held, Lease next) {
      throw new UnsupportedOperationException();
    }

    @Override
    public boolean releaseLease(String taskId, Lease held, Instant now) {
      throw new UnsupportedOperationException();
    }

    @Override
    public boolean recordJournal(String taskId, Lease held, ArrayNode journal) {
      throw new UnsupportedOperationException();
    }

    @Override
    public boolean reportStatus(String taskId, Lease held, String message, Instant now) {
      throw new UnsupportedOperationException();
    }

    @Override
    public boolean settle(
        String taskId, Lease held, TaskState state, JsonNode outcome, Instant now) {
      throw new UnsupportedOperationException();
    }

    @Override
    public boolean awaitInput(
        String taskId,
        Lease held,
        String key,
        JsonNode pendingRequest,
        ArrayNode journal,
        Instant now) {
      throw new UnsupportedOperationException();
    }

    @Override
    public Optional<TaskRecord> resume(
        String taskId, String owner, JsonNode inputResponses, Lease lease, Instant now) {
      throw new UnsupportedOperationException();
    }

    @Override
    public boolean cancel(String taskId, String owner, Instant now) {
      throw new UnsupportedOperationException();
    }

    @Override
    public ActiveCounts countActive(String owner, Instant now) {
      throw new UnsupportedOperationException();
    }
  }
}
