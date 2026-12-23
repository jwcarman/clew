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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.event.CatchUps.Turn;
import org.slf4j.LoggerFactory;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class CatchUpsTest {

  private final Simulation time = new Simulation();
  private final CatchUps catchUps = new CatchUps(2, time);
  private final List<String> woken = new ArrayList<>();
  private final Logger logger = (Logger) LoggerFactory.getLogger(CatchUps.class);
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

  @BeforeEach
  void attach_log_appender() {
    logger.setLevel(Level.INFO);
    logger.setAdditive(false);
    logs.start();
    logger.addAppender(logs);
  }

  @AfterEach
  void detach_log_appender() {
    logger.detachAppender(logs);
    logger.setLevel(null);
    logger.setAdditive(true);
  }

  private Turn turn(String name) {
    return catchUps.turn(() -> woken.add(name));
  }

  /** Returns a turn that may read. */
  private Turn reading(String name) {
    Turn turn = turn(name);
    assertThat(turn.request()).isTrue();
    return turn;
  }

  /** Returns a turn that is in the queue, of a stream that does something else. */
  private Turn busy(String name) {
    Turn turn = turn(name);
    assertThat(turn.request()).isFalse();
    return turn;
  }

  /** Returns a turn that is in the queue, of a stream that sleeps. */
  private Turn waiting(String name) {
    Turn turn = busy(name);
    turn.fallAsleep();
    return turn;
  }

  private List<String> logged() {
    return logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
  }

  @Test
  void as_many_as_allowed_read_and_the_others_follow_in_order() {
    Turn a = reading("a");
    Turn b = reading("b");
    Turn c = waiting("c");
    Turn d = waiting("d");

    a.close();
    assertThat(woken).containsExactly("c");
    assertThat(d.wakeUp()).isFalse();
    d.fallAsleep();
    assertThat(c.wakeUp()).isTrue();
    assertThat(c.request()).isTrue();
    b.close();
    assertThat(woken).containsExactly("c", "d");
    assertThat(d.wakeUp()).isTrue();
  }

  @Test
  void who_comes_later_does_not_overtake() {
    Turn a = reading("a");
    reading("b");
    waiting("c");
    a.close();

    waiting("late");
    assertThat(a.request()).as("again").isFalse();
  }

  @Test
  void a_turn_closed_twice_is_given_back_once() {
    Turn a = reading("a");
    reading("b");
    a.close();
    a.close();

    reading("c");
    waiting("d");
  }

  @Test
  void who_leaves_the_queue_is_passed_over() {
    Turn a = reading("a");
    reading("b");
    waiting("c").close();
    waiting("d");

    a.close();

    assertThat(woken).containsExactly("d");
  }

  @Test
  void who_leaves_when_its_turn_has_come_passes_it_on() {
    Turn a = reading("a");
    reading("b");
    Turn c = waiting("c");
    Turn d = waiting("d");
    a.close();

    c.close();

    assertThat(woken).containsExactly("c", "d");
    assertThat(d.request()).isTrue();
  }

  @Test
  void a_stream_that_does_something_else_is_passed_over_and_keeps_its_place() {
    Turn a = reading("a");
    Turn b = reading("b");
    Turn c = busy("c");
    waiting("d");
    waiting("e");

    a.close();
    assertThat(woken).containsExactly("d");

    c.fallAsleep();
    b.close();
    assertThat(woken).containsExactly("d", "c");
    assertThat(c.wakeUp()).isTrue();
  }

  @Test
  void a_stream_that_has_woken_up_is_passed_over_too() {
    Turn a = reading("a");
    reading("b");
    Turn c = waiting("c");
    assertThat(c.wakeUp()).isFalse();

    a.close();

    assertThat(woken).isEmpty();
    reading("d");
  }

  @Test
  void what_nobody_could_take_is_found_by_whoever_asks_or_falls_asleep_first() {
    Turn a = reading("a");
    Turn b = reading("b");
    Turn c = busy("c");
    Turn d = busy("d");
    a.close();
    b.close();
    assertThat(woken).isEmpty();

    c.fallAsleep();
    assertThat(woken).containsExactly("c");
    assertThat(c.wakeUp()).isTrue();
    assertThat(d.request()).isTrue();
    waiting("e");
  }

  @Test
  void a_stream_that_wants_no_turn_is_not_given_one_in_its_sleep() {
    Turn a = reading("a");
    Turn idle = turn("idle");
    idle.fallAsleep();
    a.close();

    assertThat(woken).isEmpty();
    assertThat(idle.wakeUp()).isFalse();
    reading("b");
    reading("c");
  }

  @Test
  void reads_that_do_not_end_are_logged_once_and_so_is_the_end_of_that() {
    Turn a = reading("a");
    reading("b");
    Turn c = waiting("c");
    time.advance(Duration.ofSeconds(10));
    c.wakeUp();
    c.request();
    assertThat(logged()).isEmpty();

    time.advance(Duration.ofSeconds(1));
    c.request();
    c.request();

    assertThat(logged())
        .containsExactly(
            "Streams that have to read the store have waited more than 10 seconds for one of the 2"
                + " reads that may run at the same time (clew.events.push.max-catch-ups) to end;"
                + " until one does, only streams that need no read get events");
    a.close();
    assertThat(logged()).hasSize(2).last().isEqualTo("Streams can read the store again");
  }

  @Test
  void reads_that_end_now_and_then_are_not() {
    Turn a = reading("a");
    Turn b = reading("b");
    Turn c = waiting("c");
    Turn d = waiting("d");
    time.advance(Duration.ofSeconds(8));
    a.close();
    time.advance(Duration.ofSeconds(8));
    d.wakeUp();
    d.request();
    b.close();
    c.close();
    d.close();

    // A long read of long ago does not count for who comes now.
    time.advance(Duration.ofHours(1));
    reading("e");
    reading("f");
    waiting("g");

    assertThat(logged()).isEmpty();
  }
}
