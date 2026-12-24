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
import org.jwcarman.clew.engine.event.EventBuffer.Tailer;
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

  /** Passes every call on, and notes it; a broken log fails every call. */
  private static final class WatchedStore implements EventStore {

    private final EventStore store = new InMemoryEventStore(Clock.systemUTC(), 100_000);
    private final List<String> heads = new CopyOnWriteArrayList<>();
    private final List<String> reads = new CopyOnWriteArrayList<>();
    private final Set<String> broken = ConcurrentHashMap.newKeySet();
    private volatile Consumer<String> beforeRead = _ -> {};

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

  private final Simulation timer = new Simulation();
  private final WatchedStore store = new WatchedStore();
  private final EventWatch watch = new EventWatch(store, INTERVAL, BUFFER, (EventTime) timer);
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

  /** Opens a tailer and lets an interval pass, so that its reader stands at the head. */
  private Tailer opened(String name) {
    Tailer tailer = watch.open(name);
    timer.advance(INTERVAL);
    woken(tailer);
    forgetCalls();
    return tailer;
  }

  private void interval() {
    timer.advance(INTERVAL);
  }

  private void forgetCalls() {
    store.heads.clear();
    store.reads.clear();
  }

  private static boolean await(Tailer tailer, Duration atMost) {
    try {
      return tailer.await(atMost);
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Whether the tailer has been woken since it was last asked. */
  private static boolean woken(Tailer tailer) {
    return await(tailer, Duration.ZERO);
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
  class Polling {

    @Test
    void each_event_is_read_once_an_interval_for_all_its_streams() {
      Stream.of(A, A, A, B).forEach(watch::open);

      timer.advance(Duration.ofMillis(999));
      assertThat(store.heads).containsExactlyInAnyOrder(A, B);
      assertThat(store.reads).isEmpty();
      timer.advance(Duration.ofMillis(1));
      assertThat(store.reads).containsExactlyInAnyOrder(A, B);
      timer.advance(Duration.ofSeconds(2));

      assertThat(store.reads).hasSize(6);
      assertThat(store.heads).hasSize(2);
    }

    @Test
    void a_read_that_finds_nothing_wakes_nobody() {
      Tailer tailer = opened(A);

      timer.advance(Duration.ofSeconds(5));

      assertThat(store.reads).hasSize(5);
      assertThat(woken(tailer)).isFalse();
    }

    @Test
    void an_event_is_read_until_its_last_stream_has_closed() {
      Tailer first = opened(A);
      Tailer second = opened(A);
      opened(B);

      first.close();
      first.close();
      interval();
      assertThat(store.reads).containsExactlyInAnyOrder(A, B);

      second.close();
      forgetCalls();
      interval();
      assertThat(store.reads).containsExactly(B);
    }

    @Test
    void nothing_is_left_after_the_last_stream_and_the_next_starts_again() {
      Tailer tailer = opened(A);
      tailer.close();
      tailer.close();

      timer.advance(Duration.ofMinutes(1));
      assertThat(store.reads).isEmpty();
      assertThat(timer.isOver()).isTrue();

      Tailer next = opened(A);
      publish(A, "1");
      interval();
      assertThat(ids(next.latest())).containsExactly("1");
    }

    @Test
    void closing_a_stream_twice_does_not_end_the_reader_of_a_later_one() {
      Tailer earlier = opened(A);
      earlier.close();
      Tailer later = opened(A);

      earlier.close();
      publish(A, "1");
      interval();
      assertThat(ids(later.latest())).containsExactly("1");

      forgetCalls();
      watch.open(A);
      interval();
      assertThat(store.heads).as("no second reader").isEmpty();
      assertThat(store.reads).hasSize(1);
    }

    @Test
    void an_event_opened_again_at_once_has_one_reader() {
      opened(A).close();
      watch.open(A);

      timer.advance(Duration.ofSeconds(3));

      assertThat(store.heads).hasSize(1);
      assertThat(store.reads).hasSize(3);
    }
  }

  @Nested
  class Reading {

    @Test
    void the_first_batch_is_empty_and_at_the_head() {
      publish(A, "1", "2");
      String head = store.store.head(A);

      Tailer tailer = watch.open(A);
      assertThat(tailer.latest()).isNull();
      interval();

      assertThat(woken(tailer)).isTrue();
      assertThat(tailer.latest()).isEqualTo(new EventBatch(head, List.of(), head, false));
    }

    @Test
    void new_events_come_as_a_batch_from_the_last_position() {
      Tailer tailer = opened(A);
      String start = tailer.latest().next();

      publish(A, "1", "2");
      interval();
      EventBatch first = tailer.latest();
      publish(A, "3");
      interval();
      EventBatch second = tailer.latest();

      assertThat(first.from()).isEqualTo(start);
      assertThat(ids(first)).containsExactly("1", "2");
      assertThat(first.next()).isEqualTo(first.events().getLast().position());
      assertThat(first.truncated()).isFalse();
      assertThat(second.from()).isEqualTo(first.next());
      assertThat(ids(second)).containsExactly("3");
    }

    @Test
    void a_long_backlog_is_read_until_the_log_ends_and_only_the_latest_batch_is_kept() {
      Tailer tailer = opened(A);
      publish(A, 0, 1_201);

      interval();

      assertThat(store.reads).hasSize(3);
      assertThat(ids(tailer.latest()))
          .containsExactlyElementsOf(
              IntStream.range(1_000, 1_201).mapToObj(Integer::toString).toList());
    }

    @Test
    void a_long_backlog_is_left_when_the_last_tailer_closes() {
      Tailer tailer = opened(A);
      publish(A, 0, 1_201);
      store.beforeRead = _ -> tailer.close();

      interval();

      assertThat(store.reads).hasSize(1);
    }

    /** Its streams would else read later from a position the store no longer has. */
    @Test
    void a_read_that_missed_events_and_found_none_is_a_batch_too() {
      Tailer tailer = opened(A);
      String start = tailer.latest().next();
      publish(A, "1");
      store.trim(A, Instant.now().plusSeconds(60));

      interval();

      assertThat(woken(tailer)).isTrue();
      assertThat(tailer.latest())
          .isEqualTo(new EventBatch(start, List.of(), store.store.head(A), true));
    }

    @Test
    void a_read_that_finds_nothing_before_the_end_is_tried_at_the_next_interval() {
      Tailer tailer = opened(A);
      publish(A, "1");
      store.instead = new EventRead(List.of(), tailer.latest().next(), false, false);

      interval();
      assertThat(store.reads).hasSize(1);
      assertThat(woken(tailer)).isFalse();

      interval();
      assertThat(ids(tailer.latest())).containsExactly("1");
    }
  }

  @Nested
  class Listening {

    @Test
    void a_batch_wakes_every_tailer_of_its_type_and_no_other() {
      Tailer first = opened(A);
      Tailer second = opened(A);
      Tailer other = opened(B);
      publish(A, "1");

      interval();

      assertThat(woken(first)).isTrue();
      assertThat(woken(second)).isTrue();
      assertThat(woken(other)).isFalse();
      assertThat(first.latest()).isSameAs(second.latest());
    }

    @Test
    void wakes_missed_while_busy_count_as_one() {
      Tailer tailer = opened(A);
      publish(A, "1");
      interval();
      publish(A, "2");
      interval();
      tailer.wake();

      assertThat(woken(tailer)).isTrue();
      assertThat(woken(tailer)).isFalse();
    }

    @Test
    void a_tailer_can_be_woken_with_nothing_new() {
      Tailer tailer = opened(A);

      tailer.wake();

      assertThat(woken(tailer)).isTrue();
    }

    @Test
    void a_closed_tailer_is_not_woken() {
      Tailer closed = opened(A);
      opened(A);
      closed.close();
      publish(A, "1");

      interval();

      assertThat(woken(closed)).isFalse();
    }
  }

  @Nested
  class Failing {

    @Test
    void a_failing_type_backs_off_from_1_to_30_seconds_logs_once_and_wakes_nobody() {
      Tailer tailer = opened(A);
      List<Long> tries = new ArrayList<>();
      Duration start = timer.elapsed();
      store.beforeRead = _ -> tries.add(timer.elapsed().minus(start).toSeconds());
      store.broken.add(A);

      timer.advance(Duration.ofSeconds(122));

      assertThat(tries).containsExactly(1L, 2L, 4L, 8L, 16L, 32L, 62L, 92L, 122L);
      assertThat(woken(tailer)).isFalse();
      assertThat(logged(Level.WARN))
          .containsExactly(
              "Event 'a.happened': reading new events for its streams failed"
                  + " (java.lang.IllegalStateException); clew tries again until it succeeds");
    }

    @Test
    void a_type_whose_try_ends_in_an_error_is_tried_again() {
      Tailer tailer = opened(A);
      store.broken.add(A);
      interval();
      publish(A, "1");
      store.broken.clear();
      store.beforeRead =
          _ -> {
            store.beforeRead = _ -> {};
            throw new AssertionError("error");
          };
      Duration delay = Duration.ofSeconds(5);
      assertThatThrownBy(() -> timer.advance(delay)).hasMessage("error");

      timer.advance(delay);

      assertThat(ids(tailer.latest())).containsExactly("1");
    }

    @Test
    void a_success_is_logged_and_starts_the_delays_again() {
      Tailer tailer = opened(A);
      store.broken.add(A);
      timer.advance(Duration.ofSeconds(8));
      store.broken.clear();
      publish(A, "1");
      timer.advance(Duration.ofSeconds(9));

      assertThat(ids(tailer.latest())).containsExactly("1");
      assertThat(logged(Level.INFO))
          .containsExactly("Event 'a.happened': new events can be read again");

      List<Long> tries = new ArrayList<>();
      Duration start = timer.elapsed();
      store.beforeRead = _ -> tries.add(timer.elapsed().minus(start).toSeconds());
      store.broken.add(A);
      timer.advance(Duration.ofSeconds(5));
      assertThat(tries).containsExactly(1L, 2L, 4L);
    }

    @Test
    void a_failing_type_does_not_hold_up_the_others() {
      opened(A);
      Tailer healthy = opened(B);
      store.broken.add(A);
      publish(B, "1");

      interval();
      assertThat(ids(healthy.latest())).containsExactly("1");

      publish(B, "2");
      interval();
      assertThat(ids(healthy.latest())).containsExactly("2");
    }

    @Test
    void a_type_that_fails_from_the_start_begins_at_its_head_once_it_can() {
      publish(A, "1");
      store.broken.add(A);
      Tailer tailer = watch.open(A);

      timer.advance(Duration.ZERO);
      assertThat(logged(Level.WARN)).hasSize(1);
      assertThat(tailer.latest()).isNull();

      store.broken.clear();
      timer.advance(Duration.ofSeconds(1));
      String head = store.store.head(A);
      assertThat(tailer.latest()).isEqualTo(new EventBatch(head, List.of(), head, false));
    }

    @Test
    void the_tries_end_with_the_last_tailer() {
      Tailer tailer = opened(A);
      store.broken.add(A);
      interval();
      tailer.close();
      forgetCalls();

      timer.advance(Duration.ofMinutes(5));

      assertThat(store.reads).isEmpty();
      assertThat(timer.isOver()).isTrue();
    }

    /** What a store throws may quote a payload or a connection string. */
    @Test
    void the_failures_message_is_logged_only_at_debug() {
      opened(A);
      store.broken.add(A);

      interval();

      assertThat(logged(Level.WARN)).isNotEmpty().noneMatch(line -> line.contains("SECRET"));
      assertThat(logs.list)
          .filteredOn(event -> event.getThrowableProxy() != null)
          .isNotEmpty()
          .allSatisfy(event -> assertThat(event.getLevel()).isEqualTo(Level.DEBUG));
    }
  }

  /** What a store tells of new events. */
  @Nested
  class Hints {

    /** One whose last read is 50 ms ago, so that a hint has the next at once. */
    private Tailer rested(String name) {
      Tailer tailer = opened(name);
      timer.advance(Duration.ofMillis(50));
      return tailer;
    }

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
      Tailer first = watch.open(A);
      Tailer second = watch.open(A);
      Tailer other = watch.open(B);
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
    void an_event_is_read_at_once_and_by_its_reader_alone() {
      Tailer other = opened(B);
      Tailer tailer = rested(A);
      forgetCalls();

      hinted(A, "1");

      assertThat(store.reads).containsExactly(A);
      assertThat(woken(tailer)).isTrue();
      assertThat(ids(tailer.latest())).containsExactly("1");
      assertThat(woken(other)).isFalse();
    }

    @Test
    void one_that_comes_before_the_first_read_is_harmless() {
      Tailer tailer = watch.open(A);
      timer.after(Duration.ZERO, () -> store.hint(A));

      now();

      assertThat(tailer.latest().next()).isEqualTo(store.store.head(A));
    }

    /** A burst: however many come during a read, one more read finds what they are about. */
    @Test
    void those_that_come_during_a_read_are_answered_by_one_more() {
      Tailer tailer = rested(A);
      store.beforeRead =
          _ -> {
            store.beforeRead = _ -> {};
            for (int i = 2; i <= 50; i++) {
              store.hint(A);
            }
          };
      store.instead = new EventRead(List.of(), tailer.latest().next(), false, true);

      hinted(A, "1");
      assertThat(store.reads).hasSize(1);
      timer.advance(Duration.ofMillis(50));

      assertThat(store.reads).hasSize(2);
      assertThat(ids(tailer.latest())).containsExactly("1");
      timer.advance(Duration.ofMillis(200));
      assertThat(store.reads).hasSize(2);
    }

    /** Notes when each read begins, in milliseconds from now on. */
    private List<Long> readTimes() {
      List<Long> times = new ArrayList<>();
      Duration start = timer.elapsed();
      store.beforeRead = _ -> times.add(timer.elapsed().minus(start).toMillis());
      return times;
    }

    private void after(int millis, Runnable work) {
      timer.after(Duration.ofMillis(millis), work);
    }

    @Test
    void a_lone_one_reads_at_once_whenever_it_comes() {
      rested(A);
      List<Long> reads = readTimes();

      after(10, () -> store.hint(A));
      after(60, () -> store.hint(A));
      after(400, () -> store.hint(A));
      timer.advance(Duration.ofMillis(800));

      assertThat(reads).containsExactly(10L, 60L, 400L);
    }

    @Test
    void one_soon_after_a_read_waits_for_what_is_left_of_the_50_ms() {
      Tailer tailer = rested(A);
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
      assertThat(ids(tailer.latest())).containsExactly("1");
    }

    @Test
    void many_soon_after_a_read_make_one() {
      rested(A);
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
      rested(A);
      List<Long> reads = readTimes();

      for (int i = 0; i < 240; i++) {
        after(i, () -> store.hint(A));
      }
      timer.advance(Duration.ofMillis(500));

      assertThat(reads).containsExactly(0L, 50L, 100L, 150L, 200L, 250L);
    }

    @Test
    void one_soon_after_a_read_that_the_interval_made_waits_too() {
      rested(A);
      List<Long> reads = readTimes();

      after(980, () -> store.hint(A));
      timer.advance(Duration.ofMillis(1_500));

      assertThat(reads).containsExactly(950L, 1_000L);
    }

    @Test
    void the_interval_begins_again_with_each_read() {
      rested(A);
      List<Long> reads = readTimes();

      after(400, () -> store.hint(A));
      timer.advance(Duration.ofMillis(2_500));

      assertThat(reads).containsExactly(400L, 1_400L, 2_400L);
    }

    /** Whoever sets a short interval wants the events that soon. */
    @Test
    void an_interval_below_50_ms_lets_reads_be_that_close() {
      EventWatch eager = new EventWatch(store, Duration.ofMillis(20), BUFFER, (EventTime) timer);
      eager.open(A);
      timer.advance(Duration.ofMillis(100));
      List<Long> reads = readTimes();

      for (int i = 0; i < 45; i++) {
        after(i, () -> store.hint(A));
      }
      timer.advance(Duration.ofMillis(100));

      assertThat(reads).containsExactly(20L, 40L, 60L, 80L, 100L);
    }

    /** The first read takes 70 ms, and the hint that comes during it is not kept waiting more. */
    @Test
    void one_that_comes_during_a_long_read_is_answered_when_that_ends() {
      Tailer tailer = rested(A);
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
      assertThat(ids(tailer.latest())).containsExactly("1");
    }

    @Test
    void a_long_log_is_read_without_a_pause() {
      Tailer tailer = rested(A);
      List<Long> reads = readTimes();
      publish(A, 0, 1_201);

      store.hint(A);
      now();

      assertThat(reads).containsExactly(0L, 0L, 0L);
      assertThat(ids(tailer.latest())).endsWith("1200");
    }

    /** The reader tries again after a second, and that read is what the next hint waits for. */
    @Test
    void after_a_failure_its_own_delay_holds() {
      Tailer tailer = rested(A);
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
      assertThat(ids(tailer.latest())).containsExactly("1");
    }

    @Test
    void one_that_waits_reads_nothing_once_the_last_stream_has_closed() {
      Tailer tailer = rested(A);
      List<Long> reads = readTimes();

      store.hint(A);
      after(10, () -> store.hint(A));
      after(20, tailer::close);
      timer.advance(Duration.ofMillis(50));
      assertThat(reads).containsExactly(0L);

      timer.advance(Duration.ofMinutes(5));
      assertThat(reads).containsExactly(0L);
      assertThat(timer.isOver()).isTrue();
    }

    @Test
    void they_do_not_shorten_the_wait_after_a_failure() {
      rested(A);
      List<Long> tries = new ArrayList<>();
      Duration start = timer.elapsed();
      store.beforeRead = _ -> tries.add(timer.elapsed().minus(start).toMillis());
      store.broken.add(A);

      for (int i = 0; i < 160; i++) {
        store.hint(A);
        timer.advance(Duration.ofMillis(100));
      }

      assertThat(tries).containsExactly(0L, 1_000L, 3_000L, 7_000L, 15_000L);
    }

    @Test
    void a_late_one_after_the_last_stream_has_closed_reads_nothing() {
      Tailer tailer = rested(A);
      Runnable late = store.hints.getFirst().getValue();
      tailer.close();
      publish(A, "1");

      late.run();
      timer.advance(Duration.ofMinutes(5));

      assertThat(store.reads).isEmpty();
      assertThat(timer.isOver()).isTrue();
    }

    @Test
    void a_store_that_cannot_give_them_is_asked_again_and_that_is_logged_once() {
      List<Long> tries = new ArrayList<>();
      store.whileSubscribing =
          () -> {
            tries.add(timer.elapsed().toSeconds());
            throw new IllegalStateException("SECRET");
          };
      Tailer tailer = rested(A);
      publish(A, "1");
      interval();
      assertThat(ids(tailer.latest())).as("by the read at the interval").containsExactly("1");

      timer.advance(Duration.ofSeconds(1_200));

      assertThat(tries)
          .containsExactly(0L, 1L, 3L, 7L, 15L, 31L, 63L, 127L, 255L, 511L, 811L, 1_111L);
      assertThat(logged(Level.WARN))
          .containsExactly(
              "Event 'a.happened': the store cannot tell of new events"
                  + " (java.lang.IllegalStateException); until it can, they wait for the next read");

      store.whileSubscribing = () -> {};
      timer.advance(Duration.ofMinutes(5));
      hinted(A, "2");
      assertThat(ids(tailer.latest())).containsExactly("2");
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
      rested(A).close();
      int tried = store.subscribed.get();
      store.whileSubscribing = () -> {};

      timer.advance(Duration.ofMinutes(10));

      assertThat(store.subscribed).hasValue(tried);
      assertThat(timer.isOver()).isTrue();
    }

    @Test
    void a_subscription_that_is_made_too_late_is_closed_again() {
      Tailer tailer = watch.open(A);
      store.whileSubscribing = tailer::close;

      now();

      assertThat(store.subscribed).hasValue(1);
      assertThat(store.hinting()).isEmpty();
    }

    @Test
    void one_that_does_not_close_harms_nobody() {
      Tailer tailer = rested(A);
      store.closeFails = true;

      tailer.close();
      now();

      assertThat(logged(Level.WARN)).isEmpty();
      Tailer next = rested(A);
      hinted(A, "1");
      timer.advance(Duration.ofMillis(50));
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
      try (Tailer stuck = real.open(A);
          Tailer quick = real.open(B)) {
        awaitStart(stuck);
        awaitStart(quick);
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

    /** Waits until the reader has its position, which may be before the tailer could be woken. */
    private static void awaitStart(Tailer tailer) {
      while (tailer.latest() == null) {
        assertThat(await(tailer, LONG)).isTrue();
      }
    }

    /** Waits for a batch with one event; not every wake-up brings a batch. */
    private static void awaitBatch(Tailer tailer, String id) {
      while (!ids(tailer.latest()).equals(List.of(id))) {
        assertThat(await(tailer, LONG)).isTrue();
      }
    }

    private static void awaitLatch(CountDownLatch latch) {
      try {
        assertThat(latch.await(LONG.toSeconds(), TimeUnit.SECONDS)).isTrue();
      } catch (InterruptedException e) {
        throw new IllegalStateException(e);
      }
    }

    /** So that a thread dump tells what each is for. */
    @Test
    void the_threads_are_named_after_what_they_do_and_the_event() {
      Set<String> names = ConcurrentHashMap.newKeySet();
      store.whileSubscribing = () -> names.add(Thread.currentThread().getName());
      store.beforeRead = _ -> names.add(Thread.currentThread().getName());

      try (Tailer tailer = real.open(A)) {
        awaitStart(tailer);
        awaitLatch(store.ready);
        publish(A, "1");
        awaitBatch(tailer, "1");
      }

      assertThat(names)
          .containsExactlyInAnyOrder("clew-event-reader-a.happened", "clew-event-hints-a.happened");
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

      try (Tailer tailer = created.open(A)) {
        awaitStart(tailer);
        publish(A, "1");
        awaitBatch(tailer, "1");
      }

      assertThat(seen).isNotEmpty().containsOnly(application);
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
          Tailer pace = real.open(A)) {
        awaitStart(pace);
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
      assertThat(shared).as("batches taken from memory").hasPositiveValue();
    }

    private List<String> follow(String start, int count) {
      List<String> seen = new ArrayList<>();
      try (Tailer tailer = real.open(A)) {
        String position = catchUp(start, seen);
        while (seen.size() < count) {
          assertThat(await(tailer, LONG)).isTrue();
          EventBatch batch = tailer.latest();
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

    /** The interval is an hour, so a hint that is lost shows. */
    @RepeatedTest(5)
    void hints_from_many_threads_lose_no_event() throws Exception {
      int publishers = 8;
      int each = 250;
      EventWatch hinted = new EventWatch(store, Duration.ofHours(1), BUFFER, Clock.systemUTC());
      Set<String> got = new HashSet<>();
      try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
          Tailer tailer = hinted.open(A)) {
        awaitStart(tailer);
        assertThat(store.ready.await(10, TimeUnit.SECONDS)).isTrue();
        String position = tailer.latest().next();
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
          assertThat(await(tailer, LONG)).isTrue();
          List<String> read = new ArrayList<>();
          // Up to where the reader has come, and no further.
          String end = tailer.latest().next();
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
