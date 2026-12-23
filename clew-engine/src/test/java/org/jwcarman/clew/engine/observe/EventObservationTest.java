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
package org.jwcarman.clew.engine.observe;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.common.KeyValue;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/** What is observed of the writes to the event store, and of its trims. */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EventObservationTest {

  private final ObservationRegistry registry = ObservationRegistry.create();
  private final List<Observation.Context> stopped = new ArrayList<>();
  private final ClewObservations observations = new ClewObservations(registry);

  EventObservationTest() {
    registry
        .observationConfig()
        .observationHandler(
            new ObservationHandler<>() {
              @Override
              public void onStop(Observation.Context context) {
                stopped.add(context);
              }

              @Override
              public boolean supportsContext(Observation.Context context) {
                return true;
              }
            });
  }

  private static Map<String, String> tags(Iterable<KeyValue> values) {
    Map<String, String> tags = new TreeMap<>();
    values.forEach(value -> tags.put(value.getKey(), value.getValue()));
    return tags;
  }

  @Nested
  class A_write {

    @Test
    void is_named_by_its_event_and_counts_it_on_the_span_only() {
      observations.observeEventAppend(Map.of("shipped", 3), () -> assertThat(stopped).isEmpty());

      assertThat(stopped)
          .singleElement()
          .satisfies(write -> {
            assertThat(write.getName()).isEqualTo("clew.event.append.duration");
            assertThat(write.getContextualName()).isEqualTo("clew.event.append shipped");
            assertThat(tags(write.getLowCardinalityKeyValues()))
                .containsExactly(Map.entry("clew.event.name", "shipped"));
            assertThat(tags(write.getHighCardinalityKeyValues()))
                .containsExactly(Map.entry("clew.event.count", "3"));
            assertThat(write.getError()).isNull();
          });
    }

    @Test
    void of_two_events_is_one_observation_each_side_by_side() {
      Observation publisher = Observation.start("publisher", registry);
      try (Observation.Scope _ = publisher.openScope()) {
        observations.observeEventAppend(
            new TreeMap<>(Map.of("opened", 1, "shipped", 2)),
            () ->
                assertThat(registry.getCurrentObservation().getContextView())
                    .isInstanceOfSatisfying(
                        ClewEventObservationContext.class,
                        write -> assertThat(write.getEventName()).isEqualTo("opened")));
      }

      assertThat(stopped)
          .extracting(Observation.Context::getContextualName)
          .containsExactly("clew.event.append opened", "clew.event.append shipped");
      assertThat(stopped)
          .allSatisfy(write -> assertThat(write.getParentObservation()).isSameAs(publisher));
      assertThat(stopped)
          .extracting(write -> tags(write.getHighCardinalityKeyValues()).get("clew.event.count"))
          .containsExactly("1", "2");
    }

    @Test
    void that_fails_says_what_was_thrown_but_not_its_message() {
      IllegalStateException refused = new IllegalStateException("bad value 'secret'");
      Map<String, Integer> both = new TreeMap<>(Map.of("opened", 1, "shipped", 2));

      assertThatThrownBy(() ->
              observations.observeEventAppend(
                  both,
                  () -> {
                    throw refused;
                  }))
          .isSameAs(refused);

      assertThat(stopped)
          .hasSize(2)
          .allSatisfy(write -> {
            assertThat(tags(write.getLowCardinalityKeyValues()))
                .containsEntry("error.type", "java.lang.IllegalStateException");
            assertThat(write.getError())
                .isInstanceOf(OperationFailed.class)
                .hasMessage("java.lang.IllegalStateException")
                .hasNoCause();
          });
      assertThat(registry.getCurrentObservation()).isNull();
    }

    @Test
    void that_ends_in_an_error_is_no_success() {
      AssertionError broken = new AssertionError("secret");
      Map<String, Integer> one = Map.of("shipped", 1);

      assertThatThrownBy(() ->
              observations.observeEventAppend(
                  one,
                  () -> {
                    throw broken;
                  }))
          .isSameAs(broken);

      assertThat(stopped)
          .singleElement()
          .satisfies(write ->
              assertThat(tags(write.getLowCardinalityKeyValues()))
                  .containsEntry("error.type", "_OTHER"));
    }

    @Test
    void still_runs_when_nothing_is_observed() {
      List<String> ran = new ArrayList<>();

      ClewObservations.NOOP.observeEventAppend(Map.of("shipped", 1), () -> ran.add("write"));

      assertThat(ran).containsExactly("write");
    }
  }

  @Test
  void a_trim_is_named_by_its_event_and_has_no_count() {
    observations.observeEventTrim("shipped", () -> {});

    assertThat(stopped)
        .singleElement()
        .satisfies(trim -> {
          assertThat(trim.getName()).isEqualTo("clew.event.trim.duration");
          assertThat(trim.getContextualName()).isEqualTo("clew.event.trim shipped");
          assertThat(tags(trim.getLowCardinalityKeyValues()))
              .containsExactly(Map.entry("clew.event.name", "shipped"));
          assertThat(trim.getHighCardinalityKeyValues()).isEmpty();
        });
  }

  @Nested
  class Work_for_another_thread {

    private Observation seenBy(Runnable work, AtomicReference<Observation> seen)
        throws InterruptedException {
      Thread.ofVirtual().start(work).join();
      return seen.get();
    }

    @Test
    void is_under_what_this_thread_was_doing() throws InterruptedException {
      AtomicReference<Observation> seen = new AtomicReference<>();
      Runnable look = () -> seen.set(registry.getCurrentObservation());
      Observation publisher = Observation.start("publisher", registry);
      Runnable work;
      try (Observation.Scope _ = publisher.openScope()) {
        work = observations.underCurrent(look);
      }

      assertThat(seenBy(work, seen)).isSameAs(publisher);
    }

    @Test
    void is_left_alone_when_this_thread_does_nothing_observed() {
      Runnable work = () -> {};

      assertThat(observations.underCurrent(work)).isSameAs(work);
    }
  }
}
