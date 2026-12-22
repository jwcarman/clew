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
package org.jwcarman.clew.api.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.annotation.ElementType;
import java.lang.annotation.Target;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.ClewBeta;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EventApiTest {

  private static final Instant NOON = Instant.parse("2026-12-22T12:00:00Z");

  @Nested
  class Beta_marker {

    static Stream<Class<?>> eventTypes() {
      return Stream.of(
          ClewEvent.class,
          ClewEventContext.class,
          ClewEventReadContext.class,
          ClewEventAccess.class,
          ClewEventPredicate.class,
          ClewEventSource.class,
          ClewEventPage.class,
          ClewEventOccurrence.class);
    }

    @ParameterizedTest
    @MethodSource("eventTypes")
    void every_event_type_is_marked_beta(Class<?> type) {
      assertThat(type).hasAnnotation(ClewBeta.class);
    }

    @Test
    void the_event_package_is_marked_beta() {
      assertThat(ClewEvent.class.getPackage().isAnnotationPresent(ClewBeta.class)).isTrue();
    }

    @Test
    void the_marker_goes_on_types_and_packages() {
      assertThat(ClewBeta.class.getAnnotation(Target.class).value())
          .containsExactlyInAnyOrder(ElementType.TYPE, ElementType.PACKAGE);
    }
  }

  @Nested
  class Declaration {

    @ClewEvent(name = "sample", description = "A sample")
    record Sample(String id) {}

    @Test
    void only_the_name_and_description_are_needed() {
      ClewEvent event = Sample.class.getAnnotation(ClewEvent.class);

      assertThat(event.name()).isEqualTo("sample");
      assertThat(event.description()).isEqualTo("A sample");
      assertThat(event.title()).isEmpty();
      assertThat(event.input()).isEqualTo(Void.class);
      assertThat(event.retention()).isEmpty();
      assertThat(event.pollInterval()).isEmpty();
    }
  }

  @Nested
  class Occurrences {

    /** Clients would take every occurrence with it for the same one. */
    @ParameterizedTest
    @ValueSource(strings = {"", " "})
    void a_blank_id_is_refused(String id) {
      assertThatThrownBy(() -> ClewEventOccurrence.of(id, NOON, "data"))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("an occurrence's id must not be blank");
    }

    @Test
    void occurrence_of_data_leaves_id_and_time_to_clew() {
      assertThat(ClewEventOccurrence.of("data"))
          .isEqualTo(new ClewEventOccurrence<>(null, null, "data"));
    }

    @Test
    void occurrence_keeps_the_id_and_time_it_is_given() {
      assertThat(ClewEventOccurrence.of("PD-7781", NOON, "data"))
          .isEqualTo(new ClewEventOccurrence<>("PD-7781", NOON, "data"));
    }

    @Test
    void occurrence_requires_data() {
      assertThatNullPointerException()
          .isThrownBy(() -> ClewEventOccurrence.of(null))
          .withMessage("data");
    }
  }

  @Nested
  class Pages {

    private static final List<ClewEventOccurrence<String>> EVENTS =
        List.of(ClewEventOccurrence.of("PD-7781", NOON, "data"));

    @Test
    void page_requires_a_next_position() {
      List<ClewEventOccurrence<String>> none = List.of();

      assertThatNullPointerException()
          .isThrownBy(() -> ClewEventPage.of(none, null))
          .withMessage("a page needs a next position, even with no events");
    }

    @Test
    void page_factories_set_their_flags() {
      assertThat(ClewEventPage.of(EVENTS, 7L))
          .isEqualTo(new ClewEventPage<>(EVENTS, 7L, false, false));
      assertThat(ClewEventPage.more(EVENTS, 7L))
          .isEqualTo(new ClewEventPage<>(EVENTS, 7L, true, false));
      assertThat(ClewEventPage.afterGap(EVENTS, 7L))
          .isEqualTo(new ClewEventPage<>(EVENTS, 7L, false, true));
    }

    @Test
    void page_copies_its_events() {
      var events = new ArrayList<>(EVENTS);
      var page = ClewEventPage.of(events, 7L);

      events.clear();

      assertThat(page.events()).isEqualTo(EVENTS).isUnmodifiable();
    }
  }
}
