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
package org.jwcarman.clew.engine.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ThrottleTest {

  private static final Duration IDLE = Duration.ofSeconds(10);

  private final Simulation time = new Simulation();
  private final List<Long> runs = new ArrayList<>();

  /** What the next run does. */
  private Runnable during = () -> {};

  private final Throttle throttle =
      new Throttle("throttle", time, Duration.ofMillis(50), IDLE, this::run);

  @BeforeEach
  void open() {
    throttle.open();
  }

  private void run() {
    runs.add(time.elapsed().toMillis());
    Runnable now = during;
    during = () -> {};
    now.run();
  }

  private void requestAt(int... millis) {
    for (int each : millis) {
      time.after(Duration.ofMillis(each), throttle::request);
    }
  }

  private void pass() {
    time.advance(Duration.ofSeconds(1));
  }

  @Test
  void it_runs_without_a_request_whenever_the_idle_time_is_over() {
    time.advance(Duration.ofSeconds(35));

    assertThat(runs).containsExactly(10_000L, 20_000L, 30_000L);
  }

  @Test
  void a_request_only_makes_the_next_run_come_early() {
    requestAt(4_000);
    time.advance(Duration.ofSeconds(25));

    assertThat(runs).containsExactly(4_000L, 14_000L, 24_000L);
  }

  @Test
  void the_task_does_not_run_on_the_thread_that_asks() {
    throttle.request();

    assertThat(runs).isEmpty();
    pass();
    assertThat(runs).hasSize(1);
  }

  @Test
  void a_lone_request_runs_at_once() {
    requestAt(10, 60, 400);
    pass();

    assertThat(runs).containsExactly(10L, 60L, 400L);
  }

  @Test
  void those_too_soon_after_a_start_share_a_run() {
    requestAt(0, 1, 20, 49);
    pass();

    assertThat(runs).containsExactly(0L, 50L);
  }

  @Test
  void those_that_never_stop_get_a_run_each_time_it_is_due() {
    for (int i = 0; i < 120; i++) {
      requestAt(i);
    }
    pass();

    assertThat(runs).containsExactly(0L, 50L, 100L, 150L);
  }

  @Test
  void those_that_come_during_a_run_are_answered_by_one_more() {
    during =
        () -> {
          throttle.request();
          throttle.request();
        };
    requestAt(0);
    pass();

    assertThat(runs).containsExactly(0L, 50L);
  }

  @Test
  void one_that_comes_during_a_long_run_waits_no_longer_than_that() {
    during =
        () -> {
          throttle.request();
          time.block(Duration.ofMillis(70));
        };
    requestAt(0);
    pass();

    assertThat(runs).containsExactly(0L, 70L);
  }

  @Test
  void a_task_that_throws_runs_again_for_the_next_request() {
    during =
        () -> {
          throttle.request();
          throw new IllegalStateException("task");
        };
    throttle.request();
    assertThatThrownBy(this::pass).hasMessage("task");

    pass();
    assertThat(runs).containsExactly(0L, 50L);
    throttle.request();
    pass();
    assertThat(runs).hasSize(3);
  }

  @Test
  void one_thread_does_all_the_runs() {
    List<Thread> threads = new ArrayList<>();
    try (Throttle one =
        new Throttle(
            "throttle",
            time,
            Duration.ofMillis(50),
            IDLE,
            () -> threads.add(Thread.currentThread()))) {
      one.open();
      for (int i = 0; i < 3; i++) {
        one.request();
        pass();
      }
    }

    assertThat(threads).hasSize(3).containsOnly(threads.getFirst());
  }

  @Test
  void closing_ends_the_thread_and_runs_nothing_more() {
    throttle.close();
    throttle.request();
    pass();

    assertThat(runs).isEmpty();
    assertThat(time.isOver()).isTrue();
  }

  @Test
  void closing_ends_a_wait_with_no_run() {
    requestAt(0, 10);
    time.after(Duration.ofMillis(20), throttle::close);
    pass();

    assertThat(runs).containsExactly(0L);
    assertThat(time.isOver()).isTrue();
  }

  @Test
  void closing_during_a_run_ends_the_thread_after_it() {
    during = throttle::close;
    requestAt(0);
    pass();

    assertThat(runs).containsExactly(0L);
    assertThat(time.isOver()).isTrue();
  }

  /** The count of runs shows an overlap; the last run must see what the last request is about. */
  @RepeatedTest(5)
  void on_real_threads_no_request_is_missed_and_no_two_runs_overlap() throws InterruptedException {
    int threads = 8;
    int each = 5_000;
    AtomicInteger published = new AtomicInteger();
    CountDownLatch foundAll = new CountDownLatch(1);
    AtomicInteger running = new AtomicInteger();
    AtomicInteger overlaps = new AtomicInteger();
    Throttle real =
        new Throttle(
            "throttle",
            EventTime.of(Clock.systemUTC()),
            Duration.ofNanos(20_000),
            IDLE,
            () -> {
              if (running.getAndIncrement() > 0) {
                overlaps.incrementAndGet();
              }
              if (published.get() == threads * each) {
                foundAll.countDown();
              }
              running.decrementAndGet();
            });

    real.open();
    try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int i = 0; i < threads; i++) {
        executor.submit(() -> {
          for (int n = 0; n < each; n++) {
            published.incrementAndGet();
            real.request();
          }
        });
      }
    }

    assertThat(foundAll.await(10, TimeUnit.SECONDS)).isTrue();
    real.close();
    assertThat(overlaps).hasValue(0);
  }
}
