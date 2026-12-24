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
import java.util.AbstractMap.SimpleImmutableEntry;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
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
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.jwcarman.clew.engine.event.EventTail.Listener;
import org.slf4j.LoggerFactory;

@Timeout(60)
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EventWatchTest {

  private static final long BUFFER = 4_000_000;

  private static final String A = "a.happened";
  private static final String B = "b.happened";
  private static final String C = "c.happened";
  private static final Duration INTERVAL = Duration.ofSeconds(1);
  private static final Duration LONG = Duration.ofSeconds(10);

  /** Runs tasks on the test's thread, when the test moves the time past them. */
  private static final class ManualTimer implements EventTime {

    private record Task(Duration due, Runnable work) {}

    private final List<Task> tasks = new ArrayList<>();
    private Duration now = Duration.ZERO;

    /** Whether it cannot run a task at once, as when no thread can be made. */
    private boolean exhausted;

    @Override
    public long nanos() {
      return now.toNanos();
    }

    @Override
    public Instant now() {
      return Instant.EPOCH.plus(now);
    }

    @Override
    public void await(Listener listener, Duration atMost) {
      throw new UnsupportedOperationException("await");
    }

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

    /** The hints that are subscribed to, one entry for each subscription, in the order made. */
    private final List<Map.Entry<String, Runnable>> hints = new CopyOnWriteArrayList<>();

    private final AtomicInteger subscribed = new AtomicInteger();
    private final CountDownLatch ready = new CountDownLatch(1);
    private volatile Runnable whileSubscribing = () -> {};
    private volatile boolean closeFails;

    @Override
    public EventSubscription subscribe(String name, Runnable onAppend) {
      subscribed.incrementAndGet();
      whileSubscribing.run();
      Map.Entry<String, Runnable> hint = new SimpleImmutableEntry<>(name, onAppend);
      hints.add(hint);
      ready.countDown();
      return () -> {
        // By identity: two streams' hints of one name are not the same.
        hints.removeIf(each -> each == hint);
        if (closeFails) {
          throw new IllegalStateException("SECRET");
        }
      };
    }

    private List<String> hinting() {
      return hints.stream().map(Map.Entry::getKey).toList();
    }

    /** Tells of new events, as the backend does after an append. */
    private void hint(String name) {
      hints.stream()
          .filter(each -> each.getKey().equals(name))
          .forEach(each -> each.getValue().run());
    }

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
  private final EventWatch watch = new EventWatch(store, INTERVAL, BUFFER, timer);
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
              "The check for new events has taken more than 10 seconds; until the store answers, only a"
                  + " store that tells of new events delivers any on this node");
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

  /** What a store tells of new events, between the checks. */
  @Nested
  class Hints {

    private void now() {
      timer.advance(Duration.ZERO);
    }

    private void hinted(String name, String... ids) {
      publish(name, ids);
      store.hint(name);
      now();
    }

    @Test
    void a_node_subscribes_once_for_each_event_that_has_a_stream() {
      Listener first = watch.open(A);
      Listener second = watch.open(A);
      Listener other = watch.open(B);
      assertThat(store.subscribed).as("on the opening thread").hasValue(0);

      now();
      assertThat(store.hinting()).containsExactlyInAnyOrder(A, B);

      first.close();
      first.close();
      now();
      assertThat(store.hinting()).containsExactlyInAnyOrder(A, B);
      second.close();
      assertThat(store.hinting()).as("on the closing thread").hasSize(2);
      now();
      assertThat(store.hinting()).containsExactly(B);
      other.close();
      now();
      assertThat(store.hinting()).isEmpty();
      assertThat(store.subscribed).hasValue(2);
    }

    @Test
    void an_event_is_read_at_once_and_not_again_by_the_next_check() {
      Listener listener = opened(A);
      Listener other = opened(B);

      hinted(A, "1");
      assertThat(woken(listener)).isTrue();
      assertThat(ids(listener.latest())).containsExactly("1");

      timer.advance(Duration.ofSeconds(5));
      assertThat(store.reads).containsExactly(A);
      assertThat(woken(other)).isFalse();
    }

    @Test
    void one_that_comes_before_the_first_check_starts_the_tail() {
      Listener listener = watch.open(A);
      timer.after(Duration.ZERO, () -> store.hint(A));

      now();

      assertThat(listener.latest().next()).isEqualTo(store.store.head(A));
    }

    /** A burst: however many come during a read, one more read finds what they are about. */
    @Test
    void those_that_come_during_a_read_are_answered_by_one_more() {
      Listener listener = opened(A);
      store.beforeRead =
          _ -> {
            store.beforeRead = _ -> {};
            for (int i = 2; i <= 50; i++) {
              store.hint(A);
            }
          };
      store.instead = new EventRead(List.of(), listener.latest().next(), false, true);

      hinted(A, "1");
      assertThat(store.reads).hasSize(1);
      timer.advance(Duration.ofMillis(50));

      assertThat(store.reads).hasSize(2);
      assertThat(ids(listener.latest())).containsExactly("1");
      timer.advance(Duration.ofMillis(200));
      assertThat(store.reads).hasSize(2);
    }

    /** Notes when each read begins, in milliseconds from now on. */
    private List<Long> readTimes() {
      List<Long> times = new ArrayList<>();
      Duration start = timer.now;
      store.beforeRead = _ -> times.add(timer.now.minus(start).toMillis());
      return times;
    }

    private void after(int millis, Runnable work) {
      timer.after(Duration.ofMillis(millis), work);
    }

    @Test
    void a_lone_one_reads_at_once_whenever_it_comes() {
      opened(A);
      List<Long> reads = readTimes();

      after(10, () -> store.hint(A));
      after(60, () -> store.hint(A));
      after(400, () -> store.hint(A));
      timer.advance(Duration.ofMillis(800));

      assertThat(reads).containsExactly(10L, 60L, 400L);
    }

    @Test
    void one_soon_after_a_read_waits_for_what_is_left_of_the_50_ms() {
      Listener listener = opened(A);
      List<Long> reads = readTimes();

      store.hint(A);
      after(
          30,
          () -> {
            publish(A, "1");
            store.hint(A);
          });
      timer.advance(Duration.ofMillis(49));
      assertThat(reads).containsExactly(0L);
      timer.advance(Duration.ofMillis(1));

      assertThat(reads).containsExactly(0L, 50L);
      assertThat(ids(listener.latest())).containsExactly("1");
      assertThat(timer.tasks).as("the next check, and the look after the checks").hasSize(2);
    }

    @Test
    void many_soon_after_a_read_make_one() {
      opened(A);
      List<Long> reads = readTimes();

      store.hint(A);
      for (int i = 1; i < 50; i++) {
        after(i, () -> store.hint(A));
      }
      timer.advance(Duration.ofMillis(500));

      assertThat(reads).containsExactly(0L, 50L);
    }

    /** A debounce would wait for the hints to stop. */
    @Test
    void those_that_never_stop_get_a_read_every_50_ms() {
      opened(A);
      List<Long> reads = readTimes();

      for (int i = 0; i < 240; i++) {
        after(i, () -> store.hint(A));
      }
      timer.advance(Duration.ofMillis(500));

      assertThat(reads).containsExactly(0L, 50L, 100L, 150L, 200L, 250L);
    }

    /** The check comes a second after the last, 20 ms after the first hint's read. */
    @Test
    void a_check_that_finds_news_reads_for_one_that_waits() {
      Listener listener = opened(A);
      List<Long> reads = readTimes();

      after(980, () -> store.hint(A));
      after(
          990,
          () -> {
            publish(A, "1");
            store.hint(A);
          });
      timer.advance(Duration.ofMillis(1_500));

      assertThat(reads).containsExactly(980L, 1_000L);
      assertThat(ids(listener.latest())).containsExactly("1");
    }

    @Test
    void one_soon_after_a_checks_read_waits_too() {
      opened(A);
      List<Long> reads = readTimes();

      after(990, () -> publish(A, "1"));
      after(1_010, () -> store.hint(A));
      timer.advance(Duration.ofMillis(1_500));

      assertThat(reads).containsExactly(1_000L, 1_050L);
    }

    @Test
    void a_check_that_finds_nothing_delays_none() {
      opened(A);
      List<Long> reads = readTimes();

      after(1_010, () -> store.hint(A));
      timer.advance(Duration.ofMillis(1_500));

      assertThat(reads).containsExactly(1_010L);
    }

    /** The tail is asked for its head all the same, and so knows that it is at the log's end. */
    @Test
    void one_that_waits_does_not_hide_the_tail_from_a_check() {
      Listener listener = opened(A);
      List<Long> reads = readTimes();
      forgetCalls();

      after(980, () -> store.hint(A));
      after(990, () -> store.hint(A));
      timer.advance(Duration.ofMillis(1_010));

      assertThat(store.checks).containsExactly(Set.of(A));
      assertThat(listener.end()).isPresent();
      timer.advance(Duration.ofMillis(100));
      assertThat(reads).containsExactly(980L, 1_030L);
    }

    /** The first read takes 70 ms, and the hint that comes during it is not kept waiting more. */
    @Test
    void one_that_comes_during_a_long_read_is_answered_when_that_ends() {
      Listener listener = opened(A);
      List<Long> reads = readTimes();
      Consumer<String> note = store.beforeRead;
      store.beforeRead =
          name -> {
            store.beforeRead = note;
            note.accept(name);
            store.hint(A);
            timer.advance(Duration.ofMillis(70));
          };

      hinted(A, "1");
      now();

      assertThat(reads).containsExactly(0L, 70L);
      assertThat(ids(listener.latest())).containsExactly("1");
    }

    @Test
    void a_long_log_is_read_without_a_pause() {
      Listener listener = opened(A);
      List<Long> reads = readTimes();
      publish(A, 0, 1_201);

      store.hint(A);
      now();

      assertThat(reads).containsExactly(0L, 0L, 0L);
      assertThat(ids(listener.latest())).endsWith("1200");
    }

    /** The tail tries again after a second, and that read is what the next hint waits for. */
    @Test
    void after_a_failure_its_own_delay_holds() {
      Listener listener = opened(A);
      List<Long> reads = readTimes();
      store.broken.add(A);

      store.hint(A);
      after(10, () -> store.hint(A));
      after(
          900,
          () -> {
            store.broken.remove(A);
            publish(A, "1");
          });
      after(1_020, () -> store.hint(A));
      timer.advance(Duration.ofMillis(1_500));

      assertThat(reads).containsExactly(0L, 1_000L, 1_050L);
      assertThat(ids(listener.latest())).containsExactly("1");
    }

    @Test
    void one_that_waits_reads_nothing_once_the_last_stream_has_closed() {
      Listener listener = opened(A);
      List<Long> reads = readTimes();

      store.hint(A);
      after(10, () -> store.hint(A));
      after(20, listener::close);
      timer.advance(Duration.ofMillis(50));
      assertThat(reads).containsExactly(0L);

      timer.advance(Duration.ofMinutes(5));
      assertThat(reads).containsExactly(0L);
      assertThat(timer.tasks).isEmpty();
    }

    @Test
    void they_do_not_shorten_the_wait_after_a_failure() {
      opened(A);
      List<Long> tries = new ArrayList<>();
      Duration start = timer.now;
      store.beforeRead = _ -> tries.add(timer.now.minus(start).toMillis());
      store.broken.add(A);

      for (int i = 0; i < 160; i++) {
        store.hint(A);
        timer.advance(Duration.ofMillis(100));
      }

      assertThat(tries).containsExactly(0L, 1_000L, 3_000L, 7_000L, 15_000L);
    }

    @Test
    void a_late_one_after_the_last_stream_has_closed_reads_nothing() {
      Listener listener = opened(A);
      Runnable late = store.hints.getFirst().getValue();
      listener.close();
      publish(A, "1");

      late.run();
      timer.advance(Duration.ofMinutes(5));

      assertThat(store.reads).isEmpty();
      assertThat(timer.tasks).isEmpty();
    }

    /** The checks and the hints fail apart. */
    @Test
    void they_deliver_while_a_check_hangs() {
      Listener listener = opened(A);
      List<String> meanwhile = new ArrayList<>();
      store.beforeCheck =
          () -> {
            store.beforeCheck = () -> {};
            hinted(A, "1");
            meanwhile.addAll(ids(listener.latest()));
            timer.advance(Duration.ofMinutes(1));
          };

      check();

      assertThat(meanwhile).containsExactly("1");
      assertThat(logged(Level.WARN)).hasSize(1).first().asString().startsWith("The check for new");
    }

    @Test
    void a_store_that_cannot_give_them_is_asked_again_and_that_is_logged_once() {
      List<Long> tries = new ArrayList<>();
      store.whileSubscribing =
          () -> {
            tries.add(timer.now.toSeconds());
            throw new IllegalStateException("SECRET");
          };
      Listener listener = opened(A);
      publish(A, "1");
      check();
      assertThat(ids(listener.latest())).as("by the check").containsExactly("1");

      timer.advance(Duration.ofSeconds(1_200));

      assertThat(tries)
          .containsExactly(0L, 1L, 3L, 7L, 15L, 31L, 63L, 127L, 255L, 511L, 811L, 1_111L);
      assertThat(logged(Level.WARN))
          .containsExactly(
              "Event 'a.happened': the store cannot tell of new events"
                  + " (java.lang.IllegalStateException); until it can, they wait for the next check");

      store.whileSubscribing = () -> {};
      timer.advance(Duration.ofMinutes(5));
      hinted(A, "2");
      assertThat(ids(listener.latest())).containsExactly("2");
      assertThat(logged(Level.INFO))
          .containsExactly("Event 'a.happened': the store tells of new events again");
      assertThat(store.hinting()).containsExactly(A);
    }

    @Test
    void the_tries_to_subscribe_end_with_the_last_stream() {
      store.whileSubscribing =
          () -> {
            throw new IllegalStateException("down");
          };
      opened(A).close();
      int tried = store.subscribed.get();
      store.whileSubscribing = () -> {};

      timer.advance(Duration.ofMinutes(10));

      assertThat(store.subscribed).hasValue(tried);
      assertThat(timer.tasks).isEmpty();
    }

    @Test
    void a_subscription_that_is_made_too_late_is_closed_again() {
      Listener listener = watch.open(A);
      store.whileSubscribing = listener::close;

      now();

      assertThat(store.subscribed).hasValue(1);
      assertThat(store.hinting()).isEmpty();
    }

    @Test
    void one_that_does_not_close_harms_nobody() {
      Listener listener = opened(A);
      store.closeFails = true;

      listener.close();
      now();

      assertThat(logged(Level.WARN)).isEmpty();
      Listener next = opened(A);
      hinted(A, "1");
      assertThat(ids(next.latest())).containsExactly("1");
    }
  }

  @Nested
  class On_real_threads {

    private final EventWatch real =
        new EventWatch(store, Duration.ofMillis(2), BUFFER, Clock.systemUTC());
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
        awaitBatch(quick, "1");
        publish(B, "2");
        awaitBatch(quick, "2");
        assertThat(stuck.latest().events()).isEmpty();

        slow.countDown();
        awaitBatch(stuck, "1");
      } finally {
        slow.countDown();
      }
    }

    /** Waits for a batch with one event; not every wake-up brings a batch. */
    private static void awaitBatch(Listener listener, String id) {
      while (!ids(listener.latest()).equals(List.of(id))) {
        assertThat(await(listener, LONG)).isTrue();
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
        created = new EventWatch(store, Duration.ofMillis(2), BUFFER, Clock.systemUTC());
      } finally {
        thread.setContextClassLoader(before);
      }

      try (Listener listener = created.open(A)) {
        assertThat(await(listener, LONG)).isTrue();
        publish(A, "1");
        awaitBatch(listener, "1");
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

    /** The checks are an hour apart, so a hint that is lost shows. */
    @RepeatedTest(5)
    void hints_from_many_threads_lose_no_event() throws Exception {
      int publishers = 8;
      int each = 250;
      EventWatch hinted = new EventWatch(store, Duration.ofHours(1), BUFFER, Clock.systemUTC());
      Set<String> got = new HashSet<>();
      try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
          Listener listener = hinted.open(A)) {
        assertThat(await(listener, LONG)).isTrue();
        assertThat(store.ready.await(10, TimeUnit.SECONDS)).isTrue();
        String position = listener.latest().next();
        for (int i = 0; i < publishers; i++) {
          int first = i * each;
          executor.submit(() -> {
            for (int id = first; id < first + each; id++) {
              publish(A, id, id + 1);
              store.hint(A);
            }
          });
        }
        while (got.size() < publishers * each) {
          assertThat(await(listener, LONG)).isTrue();
          List<String> read = new ArrayList<>();
          // Up to where the tail has come, and no further.
          String end = listener.latest().next();
          while (!position.equals(end)) {
            EventRead next = store.store.read(A, position, null, 1);
            position = next.next();
            read.addAll(next.events().stream().map(StoredEvent::eventId).toList());
          }
          got.addAll(read);
        }
      }
      assertThat(got).hasSize(publishers * each);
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
