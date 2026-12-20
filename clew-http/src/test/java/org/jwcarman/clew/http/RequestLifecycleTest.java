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
package org.jwcarman.clew.http;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class RequestLifecycleTest {

  private static final long TIMEOUT_SECONDS = 5;

  private final RequestLifecycle lifecycle = new RequestLifecycle();

  private static void awaitQuietly(CountDownLatch latch) {
    try {
      latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
    } catch (InterruptedException _) {
      Thread.currentThread().interrupt();
    }
  }

  @Nested
  class Closing {

    @Test
    void a_close_before_the_handler_binds_interrupts_it_on_bind() throws InterruptedException {
      AtomicBoolean interrupted = new AtomicBoolean();
      lifecycle.close();

      Thread handler =
          Thread.ofVirtual()
              .start(() -> {
                lifecycle.bind();
                interrupted.set(Thread.currentThread().isInterrupted());
              });
      handler.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));

      assertThat(interrupted).isTrue();
    }

    @Test
    void a_close_after_the_handler_binds_interrupts_it() throws InterruptedException {
      CountDownLatch bound = new CountDownLatch(1);
      CountDownLatch sawInterrupt = new CountDownLatch(1);
      Thread.ofVirtual()
          .start(() -> {
            lifecycle.bind();
            bound.countDown();
            try {
              new CountDownLatch(1).await();
            } catch (InterruptedException _) {
              sawInterrupt.countDown();
            }
          });
      assertThat(bound.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();

      lifecycle.close();

      assertThat(sawInterrupt.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
      assertThat(lifecycle.isClosed()).isTrue();
    }

    @Test
    void a_close_after_the_handler_finishes_does_not_interrupt_it() throws InterruptedException {
      CountDownLatch finished = new CountDownLatch(1);
      CountDownLatch closed = new CountDownLatch(1);
      AtomicBoolean interrupted = new AtomicBoolean();
      Thread handler =
          Thread.ofVirtual()
              .start(() -> {
                lifecycle.bind();
                lifecycle.finish();
                finished.countDown();
                awaitQuietly(closed);
                interrupted.set(Thread.currentThread().isInterrupted());
              });
      assertThat(finished.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();

      lifecycle.close();
      closed.countDown();
      handler.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));

      assertThat(interrupted).isFalse();
    }

    @Test
    void a_second_close_does_not_interrupt_again() throws InterruptedException {
      CountDownLatch bound = new CountDownLatch(1);
      CountDownLatch firstSeen = new CountDownLatch(1);
      CountDownLatch secondClosed = new CountDownLatch(1);
      AtomicBoolean interruptedAgain = new AtomicBoolean();
      Thread handler =
          Thread.ofVirtual()
              .start(() -> {
                lifecycle.bind();
                bound.countDown();
                try {
                  new CountDownLatch(1).await();
                } catch (InterruptedException _) {
                  firstSeen.countDown();
                }
                try {
                  secondClosed.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                } catch (InterruptedException _) {
                  interruptedAgain.set(true);
                }
              });
      assertThat(bound.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
      lifecycle.close();
      assertThat(firstSeen.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();

      lifecycle.close();
      secondClosed.countDown();
      handler.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));

      assertThat(interruptedAgain).isFalse();
    }
  }

  @Nested
  class Timing_out {

    @Test
    void a_time_out_closes_and_is_remembered() {
      lifecycle.timeOut();

      assertThat(lifecycle.isClosed()).isTrue();
      assertThat(lifecycle.isTimedOut()).isTrue();
    }

    @Test
    void a_close_is_not_a_time_out() {
      lifecycle.close();

      assertThat(lifecycle.isClosed()).isTrue();
      assertThat(lifecycle.isTimedOut()).isFalse();
    }

    @Test
    void a_time_out_after_a_close_is_not_remembered() {
      lifecycle.close();
      lifecycle.timeOut();

      assertThat(lifecycle.isTimedOut()).isFalse();
    }
  }

  @Nested
  class Initial_state {

    @Test
    void a_new_lifecycle_is_open() {
      assertThat(lifecycle.isClosed()).isFalse();
      assertThat(lifecycle.isTimedOut()).isFalse();
    }
  }
}
