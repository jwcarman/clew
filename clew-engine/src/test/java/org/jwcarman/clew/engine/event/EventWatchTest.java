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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.event.EventTail.Listener;
import org.slf4j.LoggerFactory;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EventWatchTest {

  private static final String A = "a.happened";
  private static final String B = "b.happened";
  private static final String C = "c.happened";
  private static final Duration INTERVAL = Duration.ofSeconds(1);
  private static final Duration LONG = Duration.ofSeconds(10);

  /** Runs tasks on the test's thread, when the test moves the time past them. */
  private static final class ManualTimer implements EventTimer {

    private record Task(Duration due, Runnable work) {}

    private final List<Task> tasks = new ArrayList<>();
    private Duration now = Duration.ZERO;

    /** Whether it cannot run a task at once, as when no thread can be made. */
    private boolean exhausted;

    @Override
    public void after(Duration delay, Runnable task) {
      if (exhausted && delay.isZero()) {
        throw new IllegalStateException("no thread");
      }
      tasks.add(new Task(now.plus(delay), task));
    }

    void advance(Duration by) {
      Duration until = now.plus(by);
      while (true) {
        Task next = tasks.stream().min(Comparator.comparing(Task::due)).orElse(null);
        if (next == null || next.due().compareTo(until) > 0) {
          // A task that takes time has moved it further.
          now = now.compareTo(until) < 0 ? until : now;
          return;
        }
        tasks.remove(next);
        now = next.due();
        next.work().run();
      }
    }
  }

  /** Passes every call on, and notes it; a broken log fails every call that asks for it. */
  private static final class WatchedStore implements EventStore {

    private final EventStore store = new InMemoryEventStore(Clock.systemUTC(), 100_000);
    private final List<Set<String>> checks = new CopyOnWriteArrayList<>();
    private final List<String> heads = new CopyOnWriteArrayList<>();
    private final List<String> reads = new CopyOnWriteArrayList<>();
    private final Set<String> broken = ConcurrentHashMap.newKeySet();
    private volatile Consumer<String> beforeRead = _ -> {};
    private volatile Runnable beforeCheck = () -> {};

    /** The names that a check gets no head for, against the store's contract. */
    private final Set<String> leftOut = ConcurrentHashMap.newKeySet();

    /** Whether a check gets no map at all. */
    private volatile boolean mute;

    /** What the next read returns in place of the log's own events. */
    private volatile EventRead instead;

    @Override
    public void append(List<NewEvent> events) {
      store.append(events);
    }

    @Override
    public String head(String name) {
      heads.add(name);
      requireWhole(name);
      return store.head(name);
    }

    @Override
    public Map<String, String> heads(Collection<String> names) {
      checks.add(Set.copyOf(names));
      beforeCheck.run();
      names.forEach(this::requireWhole);
      return mute
          ? null
          : store.heads(names.stream().filter(name -> !leftOut.contains(name)).toList());
    }

    @Override
    public EventRead read(String name, String after, Instant notBefore, int limit) {
      reads.add(name);
      beforeRead.accept(name);
      requireWhole(name);
      EventRead replaced = instead;
      instead = null;
      return replaced == null ? store.read(name, after, notBefore, limit) : replaced;
    }

    @Override
    public void trim(String name, Instant appendedBefore) {
      store.trim(name, appendedBefore);
    }

    private void requireWhole(String name) {
      if (broken.contains(name)) {
        throw new IllegalStateException("SECRET " + name);
      }
    }
  }

  private final ManualTimer timer = new ManualTimer();
  private final WatchedStore store = new WatchedStore();
  private final EventWatch watch = new EventWatch(store, INTERVAL, timer);
  private final Logger logger = (Logger) LoggerFactory.getLogger("org.jwcarman.clew.engine.event");
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

  @BeforeEach
  void attach_log_appender() {
    logger.setLevel(Level.DEBUG);
    logger.setAdditive(false);
    logs.start();
    logger.addAppender(logs);
  }

  @AfterEach
  void detach_log_appender() {
    logger.detachAppender(logs);
    logger.setLevel(null);
    logger.setAdditive(true);
    logs.stop();
  }

  private void publish(String name, String... ids) {
    store.append(Stream.of(ids).map(id -> new NewEvent(name, id, Instant.EPOCH, "{}")).toList());
  }

  private void publish(String name, int from, int to) {
    publish(name, IntStream.range(from, to).mapToObj(Integer::toString).toArray(String[]::new));
  }

  /** Opens a listener and lets the first check pass, so that its tail stands at the head. */
  private Listener opened(String name) {
    Listener listener = watch.open(name);
    timer.advance(INTERVAL);
    woken(listener);
    return listener;
  }

  private void check() {
    timer.advance(INTERVAL);
  }

  private void forgetCalls() {
    store.checks.clear();
    store.heads.clear();
    store.reads.clear();
  }

  private static boolean await(Listener listener, Duration atMost) {
    try {
      return listener.await(atMost);
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Whether the listener has been woken since it was last asked. */
  private static boolean woken(Listener listener) {
    return await(listener, Duration.ZERO);
  }

  private static List<String> ids(EventBatch batch) {
    return batch.events().stream().map(StoredEvent::eventId).toList();
  }

  private List<String> logged(Level level) {
    return logs.list.stream()
        .filter(event -> event.getLevel() == level)
        .map(ILoggingEvent::getFormattedMessage)
        .toList();
  }

  @Nested
  class Checking {

    @Test
    void one_check_an_interval_asks_for_every_watched_type() {
      Stream.of(A, A, A, B, C).forEach(watch::open);

      timer.advance(Duration.ZERO);
      assertThat(store.checks).containsExactly(Set.of(A, B, C));
      timer.advance(Duration.ofMillis(999));
      assertThat(store.checks).hasSize(1);
      timer.advance(Duration.ofMillis(1));
      assertThat(store.checks).hasSize(2);
      timer.advance(Duration.ofSeconds(3));

      assertThat(store.checks).hasSize(5).containsOnly(Set.of(A, B, C));
      assertThat(store.heads).isEmpty();
    }

    @Test
    void a_quiet_check_reads_nothing_and_wakes_nobody() {
      Listener listener = opened(A);

      timer.advance(Duration.ofSeconds(5));

      assertThat(store.reads).isEmpty();
      assertThat(woken(listener)).isFalse();
    }

    @Test
    void only_a_type_whose_head_changed_is_read() {
      opened(A);
      opened(B);
      publish(B, "1");

      timer.advance(Duration.ofSeconds(3));

      assertThat(store.reads).containsExactly(B);
    }

    @Test
    void a_closed_type_is_not_asked_for() {
      Listener first = opened(A);
      Listener second = opened(A);
      opened(B);

      first.close();
      forgetCalls();
      check();
      assertThat(store.checks).containsExactly(Set.of(A, B));

      second.close();
      forgetCalls();
      check();
      assertThat(store.checks).containsExactly(Set.of(B));
    }

    @Test
    void the_checks_stop_with_the_last_listener_and_start_again_with_the_next() {
      Listener listener = opened(A);
      listener.close();
      listener.close();
      forgetCalls();

      timer.advance(Duration.ofMinutes(1));
      assertThat(store.checks).isEmpty();
      assertThat(timer.tasks).isEmpty();

      opened(A);
      assertThat(store.checks).isNotEmpty();
      assertThat(timer.tasks).as("the next check and the next look").hasSize(2);
    }

    @Test
    void a_type_opened_again_within_the_interval_goes_on_with_the_same_checks() {
      opened(A).close();
      watch.open(A);
      forgetCalls();

      timer.advance(Duration.ofSeconds(3));

      assertThat(store.checks).hasSize(3);
      assertThat(timer.tasks).as("the next check and the next look").hasSize(2);
    }
  }

  @Nested
  class Reading {

    @Test
    void the_first_batch_is_empty_and_at_the_head() {
      publish(A, "1", "2");
      String head = store.store.head(A);

      Listener listener = watch.open(A);
      assertThat(listener.latest()).isNull();
      check();

      assertThat(woken(listener)).isTrue();
      assertThat(listener.latest()).isEqualTo(new EventBatch(head, List.of(), head, false));
      assertThat(store.reads).isEmpty();
    }

    @Test
    void new_events_come_as_a_batch_from_the_last_position() {
      Listener listener = opened(A);
      String start = listener.latest().next();

      publish(A, "1", "2");
      check();
      EventBatch first = listener.latest();
      publish(A, "3");
      check();
      EventBatch second = listener.latest();

      assertThat(first.from()).isEqualTo(start);
      assertThat(ids(first)).containsExactly("1", "2");
      assertThat(first.next()).isEqualTo(first.events().getLast().position());
      assertThat(first.truncated()).isFalse();
      assertThat(second.from()).isEqualTo(first.next());
      assertThat(ids(second)).containsExactly("3");
    }

    @Test
    void a_long_backlog_is_read_until_the_log_ends_and_only_the_latest_batch_is_kept() {
      Listener listener = opened(A);
      publish(A, 0, 1_201);

      check();

      assertThat(store.reads).hasSize(3);
      assertThat(ids(listener.latest()))
          .containsExactlyElementsOf(
              IntStream.range(1_000, 1_201).mapToObj(Integer::toString).toList());
      check();
      assertThat(store.reads).hasSize(3);
    }

    @Test
    void a_long_backlog_is_left_when_the_last_listener_closes() {
      Listener listener = opened(A);
      publish(A, 0, 1_201);
      store.beforeRead = _ -> listener.close();

      check();

      assertThat(store.reads).hasSize(1);
    }

    /** Its streams would else read later from a position the store no longer has. */
    @Test
    void a_read_that_missed_events_and_found_none_is_a_batch_too() {
      Listener listener = opened(A);
      String start = listener.latest().next();
      publish(A, "1");
      store.trim(A, Instant.now().plusSeconds(60));

      check();

      assertThat(woken(listener)).isTrue();
      assertThat(listener.latest())
          .isEqualTo(new EventBatch(start, List.of(), store.store.head(A), true));
    }

    @Test
    void a_read_that_finds_nothing_before_the_end_is_tried_at_the_next_check() {
      Listener listener = opened(A);
      publish(A, "1");
      store.instead = new EventRead(List.of(), listener.latest().next(), false, false);

      check();
      assertThat(store.reads).hasSize(1);
      assertThat(woken(listener)).isFalse();
      assertThat(listener.failing()).isFalse();

      check();
      assertThat(ids(listener.latest())).containsExactly("1");
    }

    /** An event that comes between the check and the read moves the tail past the head it saw. */
    @Test
    void a_log_read_past_the_head_that_was_seen_is_not_read_again() {
      Listener listener = opened(A);
      publish(A, "1");
      store.beforeRead =
          _ -> {
            store.beforeRead = _ -> {};
            publish(A, "2");
          };

      timer.advance(Duration.ofSeconds(3));

      assertThat(ids(listener.latest())).containsExactly("1", "2");
      assertThat(store.reads).hasSize(1);
    }

    /** As Kafka's head, which is past a record that is no event. */
    @Test
    void a_log_whose_last_event_is_not_at_its_head_is_not_read_again() {
      Listener listener = opened(A);
      publish(A, "1", "2");
      EventRead one = store.store.read(A, listener.latest().next(), null, 1);
      store.instead = new EventRead(one.events(), one.next(), false, true);

      timer.advance(Duration.ofSeconds(3));

      assertThat(ids(listener.latest())).containsExactly("1");
      assertThat(store.reads).hasSize(1);
    }
  }

  @Nested
  class Listening {

    @Test
    void a_batch_wakes_every_listener_of_its_type_and_no_other() {
      Listener first = opened(A);
      Listener second = opened(A);
      Listener other = opened(B);
      publish(A, "1");

      check();

      assertThat(woken(first)).isTrue();
      assertThat(woken(second)).isTrue();
      assertThat(woken(other)).isFalse();
      assertThat(first.latest()).isSameAs(second.latest());
    }

    @Test
    void wakes_missed_while_busy_count_as_one() {
      Listener listener = opened(A);
      publish(A, "1");
      check();
      publish(A, "2");
      check();
      listener.wake();

      assertThat(woken(listener)).isTrue();
      assertThat(woken(listener)).isFalse();
    }

    @Test
    void a_listener_can_be_woken_with_nothing_new() {
      Listener listener = opened(A);

      listener.wake();

      assertThat(woken(listener)).isTrue();
    }

    @Test
    void a_closed_listener_is_not_woken() {
      Listener closed = opened(A);
      opened(A);
      closed.close();
      publish(A, "1");

      check();

      assertThat(woken(closed)).isFalse();
    }
  }

  @Nested
  class Failing {

    @Test
    void a_failing_type_backs_off_from_1_to_30_seconds_and_logs_and_wakes_once() {
      Listener listener = opened(A);
      List<Long> tries = new ArrayList<>();
      Duration start = timer.now;
      store.beforeRead = _ -> tries.add(timer.now.minus(start).toSeconds());
      store.broken.add(A);

      check();
      assertThat(listener.failing()).isTrue();
      assertThat(woken(listener)).isTrue();
      timer.advance(Duration.ofSeconds(121));

      assertThat(tries).containsExactly(1L, 2L, 4L, 8L, 16L, 32L, 62L, 92L, 122L);
      assertThat(woken(listener)).isFalse();
      assertThat(logged(Level.WARN))
          .containsExactly(
              "Checking for new events failed (java.lang.IllegalStateException); each event is"
                  + " checked by itself",
              "Event 'a.happened': reading new events for its streams failed"
                  + " (java.lang.IllegalStateException); clew tries again until it succeeds");
    }

    @Test
    void a_success_is_logged_and_starts_the_delays_again() {
      Listener listener = opened(A);
      store.broken.add(A);
      timer.advance(Duration.ofSeconds(8));
      store.broken.clear();
      publish(A, "1");
      timer.advance(Duration.ofSeconds(8));

      assertThat(listener.failing()).isFalse();
      assertThat(ids(listener.latest())).containsExactly("1");
      assertThat(logged(Level.INFO))
          .containsExactly(
              "Event 'a.happened': new events can be read again",
              "Checking for new events works again");

      List<Long> tries = new ArrayList<>();
      Duration start = timer.now;
      store.beforeRead = _ -> tries.add(timer.now.minus(start).toSeconds());
      store.broken.add(A);
      timer.advance(Duration.ofSeconds(5));
      assertThat(tries).containsExactly(1L, 2L, 4L);
    }

    @Test
    void a_failing_type_does_not_hold_up_the_others() {
      opened(A);
      Listener healthy = opened(B);
      store.broken.add(A);
      publish(B, "1");

      check();
      assertThat(ids(healthy.latest())).containsExactly("1");
      assertThat(healthy.failing()).isFalse();

      forgetCalls();
      publish(B, "2");
      check();
      assertThat(ids(healthy.latest())).containsExactly("2");
      assertThat(store.checks).containsExactly(Set.of(B));
    }

    /** Whichever comes first in the round. */
    @Test
    void a_type_without_a_head_is_read_by_itself_and_holds_up_no_other() {
      Map<String, Listener> listeners = Map.of(A, opened(A), B, opened(B), C, opened(C));
      store.leftOut.addAll(List.of(A, C));

      for (String id : List.of("1", "2")) {
        listeners.keySet().forEach(name -> publish(name, id));
        check();
        assertThat(listeners.values())
            .allSatisfy(listener -> assertThat(ids(listener.latest())).containsExactly(id));
      }
    }

    @Test
    void a_type_without_a_head_from_the_start_begins_at_the_one_it_asks_for() {
      store.leftOut.add(A);

      Listener listener = opened(A);

      assertThat(listener.latest().next()).isEqualTo(store.store.head(A));
      assertThat(store.heads).containsExactly(A);
    }

    @Test
    void a_read_that_cannot_be_started_is_started_by_the_next_check() {
      Listener listener = opened(A);
      publish(A, "1");
      timer.exhausted = true;
      assertThatThrownBy(EventWatchTest.this::check).hasMessage("no thread");
      timer.exhausted = false;

      check();

      assertThat(ids(listener.latest())).containsExactly("1");
    }

    @Test
    void a_check_without_an_answer_is_a_failed_one() {
      Listener listener = opened(A);
      store.mute = true;
      publish(A, "1");

      check();

      assertThat(ids(listener.latest())).containsExactly("1");
      assertThat(logged(Level.WARN)).hasSize(1);
    }

    @Test
    void a_check_that_hangs_is_logged_once_and_so_is_its_end() {
      opened(A);
      List<String> meanwhile = new ArrayList<>();
      store.beforeCheck =
          () -> {
            store.beforeCheck = () -> {};
            timer.advance(Duration.ofMinutes(5));
            meanwhile.addAll(logged(Level.WARN));
            assertThat(logged(Level.INFO)).isEmpty();
          };

      check();
      timer.advance(Duration.ofMinutes(5));

      assertThat(meanwhile)
          .containsExactly(
              "The check for new events has taken more than 10 seconds; until the store answers, the"
                  + " streams of this node get no new events");
      assertThat(logged(Level.WARN)).isEqualTo(meanwhile);
      assertThat(logged(Level.INFO))
          .containsExactly("The check for new events that took so long is over");
    }

    @Test
    void a_check_that_takes_a_few_intervals_is_not_logged() {
      opened(A);
      store.beforeCheck = () -> timer.advance(Duration.ofSeconds(5));

      timer.advance(Duration.ofMinutes(5));

      assertThat(logged(Level.WARN)).isEmpty();
    }

    @Test
    void a_type_that_fails_from_the_start_begins_at_its_head_once_it_can() {
      publish(A, "1");
      store.broken.add(A);
      Listener listener = watch.open(A);

      timer.advance(Duration.ZERO);
      assertThat(listener.failing()).isTrue();
      assertThat(listener.latest()).isNull();

      store.broken.clear();
      timer.advance(Duration.ofSeconds(1));
      String head = store.store.head(A);
      assertThat(listener.latest()).isEqualTo(new EventBatch(head, List.of(), head, false));
      assertThat(listener.failing()).isFalse();
    }

    @Test
    void the_tries_end_with_the_last_listener() {
      Listener listener = opened(A);
      store.broken.add(A);
      check();
      listener.close();
      forgetCalls();

      timer.advance(Duration.ofMinutes(5));

      assertThat(store.reads).isEmpty();
      assertThat(store.checks).isEmpty();
      assertThat(timer.tasks).isEmpty();
    }

    /** What a store throws may quote a payload or a connection string. */
    @Test
    void the_failures_message_is_logged_only_at_debug() {
      opened(A);
      store.broken.add(A);

      check();

      assertThat(logged(Level.WARN)).isNotEmpty().noneMatch(line -> line.contains("SECRET"));
      assertThat(logs.list)
          .filteredOn(event -> event.getThrowableProxy() != null)
          .isNotEmpty()
          .allSatisfy(event -> assertThat(event.getLevel()).isEqualTo(Level.DEBUG));
    }
  }

  @Nested
  class On_real_threads {

    private final EventWatch real = new EventWatch(store, Duration.ofMillis(2));
    private final AtomicInteger shared = new AtomicInteger();

    @Test
    void a_slow_type_does_not_hold_up_the_others() {
      CountDownLatch slow = new CountDownLatch(1);
      CountDownLatch reading = new CountDownLatch(1);
      store.beforeRead =
          name -> {
            if (name.equals(A)) {
              reading.countDown();
              awaitLatch(slow);
            }
          };
      try (Listener stuck = real.open(A);
          Listener quick = real.open(B)) {
        assertThat(await(stuck, LONG)).isTrue();
        assertThat(await(quick, LONG)).isTrue();
        publish(A, "1");
        awaitLatch(reading);

        publish(B, "1");
        assertThat(await(quick, LONG)).isTrue();
        assertThat(ids(quick.latest())).containsExactly("1");
        publish(B, "2");
        assertThat(await(quick, LONG)).isTrue();
        assertThat(ids(quick.latest())).containsExactly("2");
        assertThat(stuck.latest().events()).isEmpty();

        slow.countDown();
        assertThat(await(stuck, LONG)).isTrue();
        assertThat(ids(stuck.latest())).containsExactly("1");
      } finally {
        slow.countDown();
      }
    }

    private static void awaitLatch(CountDownLatch latch) {
      try {
        assertThat(latch.await(LONG.toSeconds(), TimeUnit.SECONDS)).isTrue();
      } catch (InterruptedException e) {
        throw new IllegalStateException(e);
      }
    }

    /** A Kafka consumer made there loads classes by name, which in an executable jar needs it. */
    @Test
    void a_store_is_read_with_the_class_loader_of_the_watchs_creator() {
      Thread thread = Thread.currentThread();
      ClassLoader before = thread.getContextClassLoader();
      ClassLoader application = new ClassLoader(before) {};
      List<ClassLoader> seen = new CopyOnWriteArrayList<>();
      store.beforeRead = _ -> seen.add(Thread.currentThread().getContextClassLoader());
      EventWatch created;
      thread.setContextClassLoader(application);
      try {
        created = new EventWatch(store, Duration.ofMillis(2));
      } finally {
        thread.setContextClassLoader(before);
      }

      try (Listener listener = created.open(A)) {
        assertThat(await(listener, LONG)).isTrue();
        publish(A, "1");
        assertThat(await(listener, LONG)).isTrue();
      }

      assertThat(seen).containsExactly(application);
    }

    /**
     * Listeners that open while events are published, each following the log as a stream will. The
     * publisher waits for each ten events to be read, so that they come in many batches.
     */
    @Test
    void no_event_is_lost_or_repeated() throws Exception {
      int count = 3_000;
      String start = store.store.head(A);
      List<String> all = IntStream.range(0, count).mapToObj(Integer::toString).toList();
      try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
          Listener pace = real.open(A)) {
        assertThat(await(pace, LONG)).isTrue();
        List<Future<List<String>>> followers = new ArrayList<>();
        for (int i = 0; i < count; i++) {
          if (i % 300 == 0) {
            followers.add(executor.submit(() -> follow(start, count)));
          }
          publish(A, i, i + 1);
          if (i % 10 == 9) {
            assertThat(await(pace, LONG)).isTrue();
          }
        }
        for (Future<List<String>> follower : followers) {
          assertThat(follower.get(60, TimeUnit.SECONDS)).isEqualTo(all);
        }
      }
      assertThat(shared).as("batches taken from the tail").hasPositiveValue();
    }

    private List<String> follow(String start, int count) {
      List<String> seen = new ArrayList<>();
      try (Listener listener = real.open(A)) {
        String position = catchUp(start, seen);
        while (seen.size() < count) {
          assertThat(await(listener, LONG)).isTrue();
          EventBatch batch = listener.latest();
          int next = startIn(batch, position);
          if (next < 0) {
            position = catchUp(position, seen);
          } else {
            shared.incrementAndGet();
            seen.addAll(ids(batch).subList(next, batch.events().size()));
            position = batch.next();
          }
        }
      }
      return seen;
    }

    private String catchUp(String after, List<String> seen) {
      String position = after;
      EventRead read;
      do {
        read = store.store.read(A, position, null, 100);
        read.events().forEach(event -> seen.add(event.eventId()));
        position = read.next();
      } while (!read.endOfLog());
      return position;
    }

    /** The index of the first event of a batch after a position, or -1 if it is not in there. */
    private static int startIn(EventBatch batch, String position) {
      if (position.equals(batch.from())) {
        return 0;
      }
      List<String> positions = batch.events().stream().map(StoredEvent::position).toList();
      int at = positions.indexOf(position);
      return at < 0 ? -1 : at + 1;
    }
  }
}
