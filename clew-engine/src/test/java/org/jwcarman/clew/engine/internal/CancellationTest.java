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

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class CancellationTest {

  @AfterEach
  void clear_interrupt_flag() {
    Thread.interrupted();
  }

  @Nested
  class Interrupt_signals {

    @Test
    void an_interrupted_thread_is_a_cancellation() {
      Thread.currentThread().interrupt();

      assertThat(Cancellation.isCancellation(new IllegalStateException("boom"))).isTrue();
    }

    @Test
    void an_interrupted_exception_deep_in_the_cause_chain_is_a_cancellation() {
      var e = new RuntimeException(new IllegalStateException(new InterruptedException()));

      assertThat(Cancellation.isCancellation(e)).isTrue();
    }
  }

  @Nested
  class Ordinary_failures {

    @Test
    void an_ordinary_exception_is_not_a_cancellation() {
      assertThat(Cancellation.isCancellation(new IllegalStateException("boom"))).isFalse();
    }

    @Test
    void a_cyclic_cause_chain_terminates() {
      var a = new RuntimeException("a");
      var b = new RuntimeException("b", a);
      a.initCause(b);

      assertThat(Cancellation.isCancellation(a)).isFalse();
    }
  }
}
