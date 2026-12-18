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
package org.jwcarman.clew.engine.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.internal.InFlightRequests.Registration;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class InFlightRequestsTest {

  private static final JsonNodeFactory NODES = JsonNodeFactory.instance;
  private static final JsonNode ID = NODES.numberNode(1);

  private final InFlightRequests inFlight = new InFlightRequests();

  @AfterEach
  void clear_interrupt_flag() {
    Thread.interrupted();
  }

  @Nested
  class Cancelling {

    @Test
    void cancel_interrupts_the_registered_thread() throws Exception {
      var registered = new CountDownLatch(1);
      var neverReleased = new CountDownLatch(1);
      var interrupted = new AtomicBoolean();
      var cancelRequested = new AtomicBoolean();
      Thread worker =
          Thread.ofVirtual()
              .start(() -> {
                try (Registration registration = inFlight.register("alice", ID)) {
                  registered.countDown();
                  try {
                    neverReleased.await();
                  } catch (InterruptedException _) {
                    interrupted.set(true);
                  }
                  cancelRequested.set(registration.cancelRequested());
                }
              });
      assertThat(registered.await(5, TimeUnit.SECONDS)).isTrue();

      assertThat(inFlight.cancel("alice", ID)).isTrue();

      worker.join(TimeUnit.SECONDS.toMillis(5));
      // Frees the worker if the cancel failed to interrupt it, so it cannot outlive the test.
      neverReleased.countDown();
      assertThat(interrupted).isTrue();
      assertThat(cancelRequested).isTrue();
      assertThat(inFlight.size()).isZero();
    }

    @Test
    void cancel_marks_the_registration_of_the_calling_thread() {
      try (Registration registration = inFlight.register("alice", ID)) {
        assertThat(inFlight.cancel("alice", ID)).isTrue();

        assertThat(registration.cancelRequested()).isTrue();
        assertThat(Thread.currentThread().isInterrupted()).isTrue();
      }
    }

    @Test
    void a_second_cancel_finds_nothing_and_does_not_interrupt_again() {
      try (Registration registration = inFlight.register("alice", ID)) {
        inFlight.cancel("alice", ID);
        Thread.interrupted();

        assertThat(inFlight.cancel("alice", ID)).isFalse();
        assertThat(Thread.currentThread().isInterrupted()).isFalse();
        assertThat(registration.cancelRequested()).isTrue();
      }
    }

    @Test
    void cancel_for_an_unknown_id_finds_nothing() {
      try (Registration registration = inFlight.register("alice", ID)) {
        assertThat(inFlight.cancel("alice", NODES.numberNode(2))).isFalse();

        assertThat(registration.cancelRequested()).isFalse();
        assertThat(Thread.currentThread().isInterrupted()).isFalse();
      }
    }
  }

  @Nested
  class Principals {

    @Test
    void cancel_by_another_principal_finds_nothing() {
      try (Registration registration = inFlight.register("alice", ID)) {
        assertThat(inFlight.cancel("mallory", ID)).isFalse();

        assertThat(registration.cancelRequested()).isFalse();
        assertThat(Thread.currentThread().isInterrupted()).isFalse();
      }
    }

    @Test
    void null_principal_is_never_cancellable() {
      try (Registration registration = inFlight.register(null, ID)) {
        assertThat(inFlight.size()).isZero();
        assertThat(inFlight.cancel(null, ID)).isFalse();

        assertThat(registration.cancelRequested()).isFalse();
        assertThat(Thread.currentThread().isInterrupted()).isFalse();
      }
    }
  }

  @Nested
  class Keys {

    @Test
    void numeric_and_string_ids_are_distinct() {
      try (Registration registration = inFlight.register("alice", NODES.numberNode(1))) {
        assertThat(inFlight.cancel("alice", NODES.stringNode("1"))).isFalse();

        assertThat(registration.cancelRequested()).isFalse();
      }
    }

    @Test
    void equal_ids_of_different_node_types_match() {
      try (Registration registration = inFlight.register("alice", NODES.numberNode(1L))) {
        assertThat(inFlight.cancel("alice", NODES.numberNode(1))).isTrue();

        assertThat(registration.cancelRequested()).isTrue();
      }
    }

    @Test
    void a_duplicate_id_does_not_displace_the_first_registration() {
      try (Registration first = inFlight.register("alice", ID)) {
        try (Registration second = inFlight.register("alice", ID)) {
          assertThat(inFlight.size()).isOne();
          assertThat(second.cancelRequested()).isFalse();
        }

        assertThat(inFlight.cancel("alice", ID)).isTrue();
        assertThat(first.cancelRequested()).isTrue();
      }
    }
  }

  @Nested
  class Closing {

    @Test
    void closed_registration_is_not_cancelled() {
      Registration registration = inFlight.register("alice", ID);
      registration.close();

      assertThat(inFlight.cancel("alice", ID)).isFalse();
      assertThat(registration.cancelRequested()).isFalse();
      assertThat(Thread.currentThread().isInterrupted()).isFalse();
    }

    @Test
    void closing_removes_the_entry() {
      Registration registration = inFlight.register("alice", ID);
      assertThat(inFlight.size()).isOne();

      registration.close();

      assertThat(inFlight.size()).isZero();
    }

    @Test
    void closing_a_cancelled_registration_removes_the_entry() {
      Registration registration = inFlight.register("alice", ID);
      inFlight.cancel("alice", ID);

      registration.close();

      assertThat(inFlight.size()).isZero();
      assertThat(registration.cancelRequested()).isTrue();
    }

    @Test
    void closing_twice_is_harmless() {
      Registration registration = inFlight.register("alice", ID);
      registration.close();

      registration.close();

      assertThat(inFlight.size()).isZero();
    }
  }
}
