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
package org.jwcarman.clew.event.tck;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.fail;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.ClewBeta;
import org.jwcarman.clew.engine.event.EventRead;
import org.jwcarman.clew.engine.event.EventStore;
import org.jwcarman.clew.engine.event.EventStore.EventSubscription;
import org.jwcarman.clew.engine.event.NewEvent;
import org.jwcarman.clew.engine.event.StoredEvent;

/**
 * The contract every {@link EventStore} must pass. A test class extends it and supplies the store
 * and a way to let its time pass; JUnit runs the nested groups below against that store.
 *
 * <p>Every test uses event logs of its own, named by {@link #eventLog()}, so the backend may keep
 * what other tests stored. No test compares positions, which only the store can do, or expects an
 * exact append time: the times it reads and trims by are append times the store returned. The store
 * must hold at least 4 000 events of one name.
 *
 * <p>The hooks are called from the test's thread and from others, also at the same time, so what
 * they use must be safe for that: a test clock's time is {@code volatile}, and no transaction or
 * other state is bound to a thread.
 */
@ClewBeta
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
public abstract class EventStoreContract {

  /** Enough for a clock with millisecond resolution to move on. */
  private static final Duration STEP = Duration.ofMillis(5);

  private static final int ALL = 10_000;

  /**
   * Returns the store under test: the same instance on every call within one test. It need not be
   * empty.
   */
  protected abstract EventStore store();

  /**
   * Lets at least {@code duration} pass on the clock the store takes append times from, so that an
   * event appended next has a later append time than any before: a test clock is moved, and a
   * backend with a clock of its own is waited for.
   */
  protected abstract void advance(Duration duration);

  /**
   * Names an event log for a test and prepares whatever the store needs to hold it, such as a Kafka
   * topic. By default it is a new unique name, of letters, digits and hyphens, and nothing is
   * prepared.
   *
   * @return the event name, whose log is empty
   */
  protected String eventLog() {
    return "event-" + UUID.randomUUID();
  }

  /**
   * Drops the events of a log appended before a time, and returns once they are gone. By default
   * this is {@link EventStore#trim}; a store that leaves it to its backend makes the backend do it.
   */
  protected void trim(String name, Instant appendedBefore) {
    store().trim(name, appendedBefore);
  }

  /**
   * Returns another instance of the store over the same backend, as another node has it, if an
   * append there is told to who has {@linkplain EventStore#subscribe subscribed} here. By default
   * it is empty, for a store that tells nobody, and the tests that need to be told are skipped.
   */
  protected Optional<EventStore> otherNode() {
    return Optional.empty();
  }

  /**
   * How long each test that runs several threads may take: 60 seconds by default. The longest
   * appends 4 000 events one by one, so a slow backend may need more.
   */
  protected Duration timeout() {
    return Duration.ofSeconds(60);
  }

  private static NewEvent event(String name, String eventId) {
    return new NewEvent(name, eventId, Instant.EPOCH, "{\"id\":\"" + eventId + "\"}");
  }

  private void append(String name, String... eventIds) {
    store().append(Stream.of(eventIds).map(id -> event(name, id)).toList());
  }

  /** Appends each event at a later time than the one before, and returns them as stored. */
  private List<StoredEvent> appendApart(String name, String... eventIds) {
    String start = store().head(name);
    for (String eventId : eventIds) {
      append(name, eventId);
      advance(STEP);
    }
    List<StoredEvent> stored = readAll(name, start).events();
    assertThat(ids(stored)).containsExactly(eventIds);
    return stored;
  }

  private EventRead readAll(String name, String after) {
    return store().read(name, after, null, ALL);
  }

  private static List<String> ids(List<StoredEvent> events) {
    return events.stream().map(StoredEvent::eventId).toList();
  }

  private static List<String> ids(EventRead read) {
    return ids(read.events());
  }

  /** Asserts that nothing was found, nothing was missed, and the reader stays at {@code after}. */
  private static void assertNothingNew(EventRead read, String after) {
    assertThat(read).isEqualTo(new EventRead(List.of(), after, false, true));
  }

  /**
   * Asserts that events were missed and none is left, and that the reader goes on from the head.
   */
  private void assertGapToHead(String name, EventRead read) {
    assertThat(read).isEqualTo(new EventRead(List.of(), store().head(name), true, true));
    assertNothingNew(readAll(name, read.next()), read.next());
  }

  /** Being told of appends, which a store may do or leave. */
  @Nested
  class Subscribing {

    private static final int MOST_TRIES = 50;

    /** Longer than a store takes to tell of an append. */
    private static final Duration QUIET = Duration.ofMillis(500);

    private final Semaphore told = new Semaphore(0);

    private EventStore signalling() {
      Optional<EventStore> other = otherNode();
      assumeTrue(other.isPresent(), "the store does not tell of appends");
      return other.orElseThrow();
    }

    /**
     * Appends until this node is told, since a hint may be lost: more than once if the subscription
     * has yet to reach the backend.
     */
    private void assertTold(EventStore other, String name) throws InterruptedException {
      told.drainPermits();
      for (int i = 0; i < MOST_TRIES; i++) {
        other.append(List.of(event(name, "told-" + i)));
        if (told.tryAcquire(QUIET.toMillis(), TimeUnit.MILLISECONDS)) {
          return;
        }
      }
      fail("Not told of any of " + MOST_TRIES + " appends");
    }

    @Test
    void a_subscription_may_be_closed_twice() {
      EventSubscription subscription = store().subscribe(eventLog(), told::release);

      subscription.close();

      assertThatCode(subscription::close).doesNotThrowAnyException();
    }

    @Test
    void a_closed_subscription_is_not_told_for_ever() throws InterruptedException {
      String name = eventLog();
      EventStore other = otherNode().orElseGet(EventStoreContract.this::store);
      store().subscribe(name, told::release).close();

      boolean quiet = false;
      for (int i = 0; i < MOST_TRIES && !quiet; i++) {
        other.append(List.of(event(name, "closed-" + i)));
        quiet = !told.tryAcquire(QUIET.toMillis(), TimeUnit.MILLISECONDS);
      }

      assertThat(quiet).as("no longer told").isTrue();
    }

    @Test
    void an_append_on_another_node_is_told_when_it_can_be_read() throws InterruptedException {
      EventStore other = signalling();
      String name = eventLog();
      String start = store().head(name);
      Queue<EventRead> reads = new ConcurrentLinkedQueue<>();

      try (EventSubscription _ = subscribeReading(name, start, reads)) {
        assertTold(other, name);
      }

      assertThat(reads).isNotEmpty().allSatisfy(read -> assertThat(read.events()).isNotEmpty());
    }

    private EventSubscription subscribeReading(String name, String start, Queue<EventRead> reads) {
      return store()
          .subscribe(
              name,
              // On another thread: the one that tells may be the backend's client's.
              () ->
                  Thread.startVirtualThread(() -> {
                    reads.add(readAll(name, start));
                    told.release();
                  }));
    }

    @Test
    void subscriptions_end_one_by_one() throws InterruptedException {
      EventStore other = signalling();
      String name = eventLog();
      EventSubscription first = store().subscribe(name, () -> {});
      EventSubscription second = store().subscribe(name, told::release);
      EventSubscription ofAnother = store().subscribe(eventLog(), () -> {});

      first.close();
      ofAnother.close();
      assertTold(other, name);
      second.close();

      try (EventSubscription _ = store().subscribe(name, told::release)) {
        assertTold(other, name);
      }
    }
  }

  /** Reading forward from a position. */
  @Nested
  class Reading {

    @Test
    void head_then_read_returns_nothing() {
      String name = eventLog();
      String empty = store().head(name);
      assertNothingNew(readAll(name, empty), empty);

      append(name, "a", "b");

      String head = store().head(name);
      assertNothingNew(readAll(name, head), head);
    }

    @Test
    void events_read_in_append_order_after_a_position() {
      String name = eventLog();
      String start = store().head(name);
      append(name, "a");
      append(name, "b", "c");

      EventRead all = readAll(name, start);
      EventRead rest = readAll(name, all.events().getFirst().position());

      assertThat(ids(all)).containsExactly("a", "b", "c");
      assertThat(ids(rest)).containsExactly("b", "c");
      assertThat(rest.events()).isEqualTo(all.events().subList(1, 3));
    }

    @Test
    void next_is_the_position_of_the_last_event_returned() {
      String name = eventLog();
      String start = store().head(name);
      append(name, "a", "b", "c");

      EventRead page = store().read(name, start, null, 2);
      EventRead rest = readAll(name, page.next());

      assertThat(page.next()).isEqualTo(page.events().getLast().position());
      assertThat(ids(rest)).containsExactly("c");
      assertThat(rest.next())
          .isEqualTo(rest.events().getLast().position())
          .isEqualTo(store().head(name));
    }

    @Test
    void limit_caps_a_read_and_end_of_log_says_whether_more_remain() {
      String name = eventLog();
      String start = store().head(name);
      append(name, "a", "b", "c");

      EventRead one = store().read(name, start, null, 1);
      EventRead two = store().read(name, start, null, 2);
      EventRead three = store().read(name, start, null, 3);
      EventRead most = store().read(name, one.next(), null, Integer.MAX_VALUE);

      assertThat(ids(one)).containsExactly("a");
      assertThat(one.endOfLog()).isFalse();
      assertThat(ids(two)).containsExactly("a", "b");
      assertThat(two.endOfLog()).isFalse();
      assertThat(ids(three)).containsExactly("a", "b", "c");
      assertThat(three.endOfLog()).isTrue();
      assertThat(ids(most)).containsExactly("b", "c");
      assertThat(most.endOfLog()).isTrue();
      assertThat(List.of(one, two, three, most)).noneMatch(EventRead::truncated);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void a_limit_below_one_is_refused(int limit) {
      EventStore store = store();
      String name = eventLog();
      String head = store.head(name);

      assertThatThrownBy(() -> store.read(name, head, null, limit))
          .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void names_are_separate_logs() {
      String one = eventLog();
      String other = eventLog();
      String start = store().head(one);
      String otherStart = store().head(other);

      List<StoredEvent> stored = appendApart(one, "a", "b");

      assertThat(store().head(other)).isEqualTo(otherStart);
      assertNothingNew(readAll(other, otherStart), otherStart);

      append(other, "c");
      trim(other, stored.getLast().appendedAt());

      assertThat(ids(readAll(one, start))).containsExactly("a", "b");
      assertThat(ids(readAll(other, otherStart))).containsExactly("c");
    }

    @Test
    void a_batch_across_two_names_is_stored_in_list_order_in_each() {
      String one = eventLog();
      String other = eventLog();
      String start = store().head(one);
      String otherStart = store().head(other);

      store()
          .append(
              List.of(
                  event(one, "z"),
                  event(other, "y"),
                  event(one, "a"),
                  event(other, "b"),
                  event(one, "m")));

      assertThat(ids(readAll(one, start))).containsExactly("z", "a", "m");
      assertThat(ids(readAll(other, otherStart))).containsExactly("y", "b");
    }

    @Test
    void an_event_is_returned_as_it_was_appended() {
      String name = eventLog();
      String start = store().head(name);
      String json =
          "{ \"b\": 1.10, \"a\": \"Zoë 李 \uD83D\uDE80 \\n\", \"n\": 12345678901234567.89 }";
      Instant occurredAt = Instant.parse("2020-02-29T23:59:59.123Z");
      store().append(List.of(new NewEvent(name, "PD-7781/ü", occurredAt, json)));

      StoredEvent stored = readAll(name, start).events().getFirst();

      assertThat(stored.eventId()).isEqualTo("PD-7781/ü");
      assertThat(stored.occurredAt()).isEqualTo(occurredAt);
      assertThat(stored.json()).isEqualTo(json);
    }

    @Test
    void a_large_payload_is_returned_whole() {
      String name = eventLog();
      String start = store().head(name);
      String json = "{\"text\":\"" + "0123456789".repeat(10_000) + "\"}";
      store().append(List.of(new NewEvent(name, "a", Instant.EPOCH, json)));

      assertThat(readAll(name, start).events())
          .singleElement()
          .extracting(StoredEvent::json)
          .isEqualTo(json);
    }

    @Test
    void an_event_id_appended_twice_is_stored_twice() {
      String name = eventLog();
      String start = store().head(name);

      append(name, "a");
      append(name, "a", "a");

      EventRead read = readAll(name, start);
      assertThat(ids(read)).containsExactly("a", "a", "a");
      assertThat(read.events()).extracting(StoredEvent::position).doesNotHaveDuplicates();
    }

    @Test
    void occurred_at_is_kept_as_given_and_append_time_never_decreases() {
      String name = eventLog();
      String start = store().head(name);
      Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
      Instant dayOld = now.minus(Duration.ofDays(1));
      store().append(List.of(new NewEvent(name, "new", now, "{}")));
      store().append(List.of(new NewEvent(name, "old", dayOld, "{}")));
      advance(STEP);
      append(name, "later");

      List<StoredEvent> events = readAll(name, start).events();

      assertThat(events)
          .extracting(StoredEvent::occurredAt)
          .containsExactly(now, dayOld, Instant.EPOCH);
      assertThat(events.get(1).appendedAt()).isAfterOrEqualTo(events.get(0).appendedAt());
      assertThat(events.get(2).appendedAt()).isAfter(events.get(1).appendedAt());
    }
  }

  /** Asking for the heads of many logs at once. */
  @Nested
  class Heads {

    @Test
    void heads_agrees_with_head_for_every_name() {
      String filled = eventLog();
      String unused = eventLog();
      String emptied = eventLog();
      append(filled, "a", "b");
      trim(emptied, appendApart(emptied, "c").getLast().appendedAt().plus(STEP));

      assertThat(store().heads(List.of(filled, unused, emptied)))
          .isEqualTo(
              Map.of(
                  filled, store().head(filled),
                  unused, store().head(unused),
                  emptied, store().head(emptied)));
    }

    @Test
    void heads_of_no_names_is_empty() {
      assertThat(store().heads(List.of())).isEmpty();
    }
  }

  /** Reading no further back than a time. */
  @Nested
  class Not_before {

    @Test
    void not_before_seeks_past_older_events_and_reports_truncated() {
      String name = eventLog();
      String start = store().head(name);
      List<StoredEvent> stored = appendApart(name, "a", "b", "c");

      EventRead read = store().read(name, start, stored.get(1).appendedAt(), ALL);

      assertThat(read)
          .isEqualTo(new EventRead(stored.subList(1, 3), stored.getLast().position(), true, true));
    }

    @Test
    void limit_counts_from_the_first_event_not_skipped() {
      String name = eventLog();
      String start = store().head(name);
      List<StoredEvent> stored = appendApart(name, "a", "b", "c");

      EventRead read = store().read(name, start, stored.get(1).appendedAt(), 1);

      assertThat(read)
          .isEqualTo(new EventRead(stored.subList(1, 2), stored.get(1).position(), true, false));
    }

    @Test
    void not_before_older_than_the_position_changes_nothing() {
      String name = eventLog();
      List<StoredEvent> stored = appendApart(name, "a", "b", "c");
      String after = stored.get(1).position();

      EventRead read = store().read(name, after, stored.getFirst().appendedAt(), ALL);

      assertThat(read).isEqualTo(readAll(name, after));
      assertThat(ids(read)).containsExactly("c");
      assertThat(read.truncated()).isFalse();
    }

    @Test
    void not_before_that_skips_nothing_is_not_truncated() {
      String name = eventLog();
      String start = store().head(name);
      List<StoredEvent> stored = appendApart(name, "a", "b");
      Instant first = stored.getFirst().appendedAt();

      EventRead fromFirst = store().read(name, start, first, ALL);
      EventRead fromEarlier = store().read(name, start, first.minus(STEP), ALL);
      EventRead afterFirst =
          store().read(name, stored.getFirst().position(), stored.getLast().appendedAt(), ALL);

      assertThat(ids(fromFirst)).containsExactly("a", "b");
      assertThat(fromFirst.truncated()).isFalse();
      assertThat(fromEarlier).isEqualTo(fromFirst);
      assertThat(ids(afterFirst)).containsExactly("b");
      assertThat(afterFirst.truncated()).isFalse();
    }

    @Test
    void not_before_later_than_every_event_continues_past_them_all() {
      String name = eventLog();
      String start = store().head(name);
      Instant late = appendApart(name, "a", "b").getLast().appendedAt().plus(STEP);

      EventRead read = store().read(name, start, late, ALL);

      assertGapToHead(name, read);
      append(name, "c");
      EventRead following = readAll(name, read.next());
      assertThat(ids(following)).containsExactly("c");
      assertThat(following.truncated()).isFalse();
    }

    @Test
    void not_before_at_the_head_misses_nothing() {
      String name = eventLog();
      Instant late = appendApart(name, "a").getLast().appendedAt().plus(STEP);
      String head = store().head(name);

      assertNothingNew(store().read(name, head, late, ALL), head);
    }
  }

  /** Dropping old events. */
  @Nested
  class Trimming {

    @Test
    void trim_drops_old_events_and_a_position_before_them_reads_truncated() {
      String name = eventLog();
      String start = store().head(name);
      List<StoredEvent> stored = appendApart(name, "a", "b", "c", "d");

      trim(name, stored.get(2).appendedAt());

      EventRead kept = new EventRead(stored.subList(2, 4), stored.getLast().position(), true, true);
      assertThat(readAll(name, start)).isEqualTo(kept);
      assertThat(readAll(name, stored.getFirst().position())).isEqualTo(kept);
    }

    @Test
    void a_read_from_the_last_trimmed_position_is_not_truncated() {
      String name = eventLog();
      List<StoredEvent> stored = appendApart(name, "a", "b", "c");

      trim(name, stored.get(2).appendedAt());

      EventRead read = readAll(name, stored.get(1).position());
      assertThat(ids(read)).containsExactly("c");
      assertThat(read.truncated()).isFalse();
    }

    @Test
    void a_trim_that_drops_nothing_changes_nothing() {
      String name = eventLog();
      String start = store().head(name);
      List<StoredEvent> stored = appendApart(name, "a", "b");

      trim(name, stored.getFirst().appendedAt());

      assertThat(readAll(name, start))
          .isEqualTo(new EventRead(stored, stored.getLast().position(), false, true));
    }

    /** A batch may be given one append time, which is then the time of several events. */
    @Test
    void events_appended_together_all_stay_at_the_time_of_the_first() {
      String name = eventLog();
      String start = store().head(name);
      append(name, "a", "b", "c", "d", "e");
      EventRead all = readAll(name, start);
      Instant first = all.events().getFirst().appendedAt();

      assertThat(store().read(name, start, first, ALL)).isEqualTo(all);
      trim(name, first);

      assertThat(ids(all)).containsExactly("a", "b", "c", "d", "e");
      assertThat(readAll(name, start)).isEqualTo(all);
    }

    @Test
    void trimmed_events_are_reported_when_not_before_is_older_than_them() {
      String name = eventLog();
      String start = store().head(name);
      List<StoredEvent> stored = appendApart(name, "a", "b", "c");
      Instant floor = stored.getFirst().appendedAt();
      StoredEvent last = stored.getLast();

      trim(name, last.appendedAt());

      assertThat(store().read(name, start, floor, ALL))
          .isEqualTo(new EventRead(List.of(last), last.position(), true, true));
    }

    @Test
    void trimmed_events_already_read_are_not_reported_when_not_before_is_older_than_them() {
      String name = eventLog();
      List<StoredEvent> stored = appendApart(name, "a", "b", "c");
      Instant floor = stored.getFirst().appendedAt();
      StoredEvent last = stored.getLast();

      trim(name, last.appendedAt());

      assertThat(store().read(name, stored.get(1).position(), floor, ALL))
          .isEqualTo(new EventRead(List.of(last), last.position(), false, true));
    }

    @Test
    void trimming_everything_is_reported_when_not_before_is_older_than_it() {
      String name = eventLog();
      String start = store().head(name);
      List<StoredEvent> stored = appendApart(name, "a", "b", "c");

      trim(name, stored.getLast().appendedAt().plus(STEP));

      assertGapToHead(name, store().read(name, start, stored.getFirst().appendedAt(), ALL));
    }

    @Test
    void trimming_twice_is_the_same_as_once() {
      String name = eventLog();
      String start = store().head(name);
      Instant second = appendApart(name, "a", "b").getLast().appendedAt();
      trim(name, second);
      EventRead once = readAll(name, start);

      trim(name, second);

      assertThat(ids(once)).containsExactly("b");
      assertThat(readAll(name, start)).isEqualTo(once);
    }

    @Test
    void trimming_an_empty_log_leaves_it_empty() {
      String name = eventLog();
      String start = store().head(name);

      trim(name, Instant.now());

      assertThat(store().head(name)).isEqualTo(start);
      assertNothingNew(readAll(name, start), start);
    }

    @Test
    void trimming_everything_keeps_the_head_and_later_positions_carry_on() {
      String name = eventLog();
      String start = store().head(name);
      List<StoredEvent> stored = appendApart(name, "a", "b");
      String head = store().head(name);

      trim(name, stored.getLast().appendedAt().plus(STEP));

      assertThat(store().head(name)).isEqualTo(head);
      assertNothingNew(readAll(name, head), head);
      assertGapToHead(name, readAll(name, start));

      advance(STEP);
      append(name, "c");

      EventRead fromHead = readAll(name, head);
      assertThat(ids(fromHead)).containsExactly("c");
      assertThat(fromHead.truncated()).isFalse();
      assertThat(fromHead.next()).isNotIn(start, stored.getFirst().position(), head);
      EventRead fromStart = readAll(name, start);
      assertThat(ids(fromStart)).containsExactly("c");
      assertThat(fromStart.truncated()).isTrue();
    }
  }

  /** Positions that are not this log's. */
  @Nested
  class Lost_positions {

    @Test
    void a_position_past_the_head_continues_from_the_head() {
      String name = eventLog();
      String longer = eventLog();
      append(name, "a");
      advance(STEP);
      append(longer, "b", "c", "d");
      String past = store().head(longer);

      assertGapToHead(name, readAll(name, past));
      assertGapToHead(name, store().read(name, past, Instant.EPOCH, 1));
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "",
          " ",
          "head",
          "-1",
          "1.5",
          "9223372036854775807",
          "99999999999999999999999999999999"
        })
    void a_position_the_store_did_not_make_continues_from_the_head(String garbage) {
      String name = eventLog();
      assertGapToHead(name, readAll(name, garbage));

      append(name, "a", "b");

      EventRead read = readAll(name, garbage);
      assertGapToHead(name, read);
      append(name, "c");
      assertThat(ids(readAll(name, read.next()))).containsExactly("c");
    }

    /**
     * As after an application has changed its store: "0" would else read the log from its start.
     */
    @Test
    void a_position_of_another_store_or_of_none_continues_from_the_head() {
      String name = eventLog();
      append(name, "a", "b");
      String own = store().head(name).split(":")[0] + ":";

      assertThat(
              Stream.of("0", "0-0", "memory:00000000-0", "jdbc:0", "kafka:0", "nats:0", "redis:0-0")
                  .filter(position -> !position.startsWith(own)))
          .allSatisfy(position -> assertGapToHead(name, readAll(name, position)));
    }

    @Test
    void a_position_with_something_added_continues_from_the_head() {
      String name = eventLog();
      append(name, "a");
      String garbage = store().head(name) + "x";
      append(name, "b");

      assertGapToHead(name, readAll(name, garbage));
    }
  }

  /** Several threads at once. */
  @Nested
  class Concurrency {

    private static final int PAGE = 37;
    private static final int BATCHES = 100;
    private static final int BATCH = 20;

    /** Starts writers that each append {@code count} events, one by one, named by its number. */
    private List<Future<?>> startWriters(
        ExecutorService executor, String name, int writers, int count) {
      List<Future<?>> running = new ArrayList<>();
      for (int i = 0; i < writers; i++) {
        String writer = i + "-";
        running.add(
            executor.submit(
                () -> IntStream.range(0, count).forEach(n -> append(name, writer + n))));
      }
      return running;
    }

    /** Asserts that every event is there exactly once, and each writer's in the order written. */
    private void assertComplete(List<StoredEvent> events, int writers, int count) {
      assertThat(events).hasSize(writers * count);
      assertThat(events).extracting(StoredEvent::position).doesNotHaveDuplicates();
      for (int i = 0; i < writers; i++) {
        String writer = i + "-";
        assertThat(ids(events).stream().filter(id -> id.startsWith(writer)).toList())
            .isEqualTo(IntStream.range(0, count).mapToObj(n -> writer + n).toList());
      }
    }

    /** Reads page by page from {@code start} until the log ends, once {@code running} is done. */
    private List<StoredEvent> readPages(String name, String start, List<Future<?>> running) {
      List<StoredEvent> events = new ArrayList<>();
      String position = start;
      boolean finished = false;
      while (!finished) {
        boolean written = running.stream().allMatch(Future::isDone);
        EventRead page = store().read(name, position, null, PAGE);
        assertThat(page.truncated()).isFalse();
        events.addAll(page.events());
        position = page.next();
        finished = written && page.endOfLog();
      }
      return events;
    }

    /**
     * Only the store can compare positions, so that they increase is seen by reading: going on from
     * the end of each page gives what one read of the whole log gives.
     */
    @Test
    void concurrent_appends_yield_strictly_increasing_positions() {
      String name = eventLog();
      String start = store().head(name);

      assertTimeoutPreemptively(
          timeout(),
          () -> {
            try (ExecutorService executor = Executors.newFixedThreadPool(8)) {
              for (Future<?> writer : startWriters(executor, name, 8, 500)) {
                writer.get();
              }
            }
            List<StoredEvent> events = readAll(name, start).events();
            assertComplete(events, 8, 500);
            assertThat(events)
                .extracting(StoredEvent::appendedAt)
                .isSortedAccordingTo(Instant::compareTo);
            assertThat(readPages(name, start, List.of())).isEqualTo(events);
          });
    }

    @Test
    void reading_page_by_page_during_appends_returns_every_event_once() {
      String name = eventLog();
      String start = store().head(name);

      assertTimeoutPreemptively(
          timeout(),
          () -> {
            try (ExecutorService executor = Executors.newFixedThreadPool(4)) {
              List<Future<?>> writers = startWriters(executor, name, 4, 500);
              List<StoredEvent> events = readPages(name, start, writers);
              for (Future<?> writer : writers) {
                writer.get();
              }
              assertComplete(events, 4, 500);
              assertThat(events).isEqualTo(readAll(name, start).events());
            }
          });
    }

    /** Appends one batch of events, numbered on from those of the batches before. */
    private void appendBatch(String name, int batch) {
      append(
          name,
          IntStream.range(batch * BATCH, (batch + 1) * BATCH)
              .mapToObj(Integer::toString)
              .toArray(String[]::new));
      advance(STEP);
    }

    /** Follows the log until {@code writer} is done, keeping only the batch it read last. */
    private void trimBehind(String name, String start, Future<?> writer) {
      String position = start;
      boolean finished = false;
      while (!finished) {
        boolean written = writer.isDone();
        EventRead page = store().read(name, position, null, BATCH);
        if (!page.events().isEmpty()) {
          trim(name, page.events().getLast().appendedAt());
        }
        position = page.next();
        finished = written && page.endOfLog();
      }
    }

    /**
     * Reads numbered events in small pages until the log ends, once {@code running} is done, and
     * asserts that numbers are missing only where a read said so. A truncated read with no events
     * speaks for the gap before the next one.
     *
     * @return the number after the last one read
     */
    private int assertGapsReported(String name, String start, List<Future<?>> running) {
      String position = start;
      int expected = 0;
      boolean reported = false;
      boolean finished = false;
      while (!finished) {
        boolean done = running.stream().allMatch(Future::isDone);
        EventRead page = store().read(name, position, null, 3);
        reported |= page.truncated();
        for (String id : ids(page)) {
          int number = Integer.parseInt(id);
          assertThat(number).isGreaterThanOrEqualTo(expected);
          if (number > expected) {
            assertThat(reported).as("events %d to %d are missing", expected, number - 1).isTrue();
          }
          expected = number + 1;
        }
        reported &= page.events().isEmpty();
        position = page.next();
        finished = done && page.endOfLog();
      }
      return expected;
    }

    /** The first batch is gone before the race starts, so at least one gap is always met. */
    @Test
    void a_trim_racing_reads_never_hides_a_gap() {
      String name = eventLog();
      String start = store().head(name);
      appendBatch(name, 0);
      String second = store().head(name);
      appendBatch(name, 1);
      trim(name, readAll(name, second).events().getFirst().appendedAt());
      EventRead first = store().read(name, start, null, 1);
      assertThat(ids(first)).containsExactly(Integer.toString(BATCH));
      assertThat(first.truncated()).isTrue();

      assertTimeoutPreemptively(
          timeout(),
          () -> {
            try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
              Future<?> writer =
                  executor.submit(
                      () -> IntStream.range(2, BATCHES).forEach(n -> appendBatch(name, n)));
              Future<?> trimmer = executor.submit(() -> trimBehind(name, second, writer));
              int end = assertGapsReported(name, start, List.of(writer, trimmer));
              writer.get();
              trimmer.get();
              assertThat(end).as("events read or reported missing").isEqualTo(BATCHES * BATCH);
            }
          });
    }
  }
}
