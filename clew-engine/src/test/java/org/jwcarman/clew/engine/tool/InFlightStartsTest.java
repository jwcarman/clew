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
package org.jwcarman.clew.engine.tool;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class InFlightStartsTest {

  private static final String ALICE = "alice";
  private static final String BOB = "bob";

  private final InFlightStarts starts = new InFlightStarts();

  @Nested
  class Reserve {

    @Test
    void the_first_reservation_has_none_ahead() {
      try (InFlightStarts.Reservation first = starts.reserve(ALICE)) {
        assertThat(first.ownerAhead()).isZero();
        assertThat(first.totalAhead()).isZero();
      }
    }

    @Test
    void a_reservation_counts_those_still_held_ahead_of_it() {
      try (InFlightStarts.Reservation first = starts.reserve(ALICE);
          InFlightStarts.Reservation second = starts.reserve(ALICE);
          InFlightStarts.Reservation other = starts.reserve(BOB)) {
        assertThat(first.ownerAhead()).isZero();
        assertThat(second.ownerAhead()).isOne();
        assertThat(second.totalAhead()).isOne();
        assertThat(other.ownerAhead()).isZero();
        assertThat(other.totalAhead()).isEqualTo(2);
        assertThat(starts.held(ALICE)).isEqualTo(2);
        assertThat(starts.total()).isEqualTo(3);
      }
    }

    @Test
    void the_anonymous_owner_is_an_owner_of_its_own() {
      try (InFlightStarts.Reservation named = starts.reserve(ALICE);
          InFlightStarts.Reservation anonymous = starts.reserve(null);
          InFlightStarts.Reservation again = starts.reserve(null)) {
        assertThat(named.ownerAhead()).isZero();
        assertThat(anonymous.ownerAhead()).isZero();
        assertThat(again.ownerAhead()).isOne();
        assertThat(starts.held(null)).isEqualTo(2);
      }
    }

    @Test
    void owners_compare_exactly() {
      try (InFlightStarts.Reservation lower = starts.reserve(ALICE);
          InFlightStarts.Reservation upper = starts.reserve("ALICE");
          InFlightStarts.Reservation padded = starts.reserve(ALICE + " ")) {
        assertThat(upper.ownerAhead()).isZero();
        assertThat(padded.ownerAhead()).isZero();
        assertThat(lower.ownerAhead()).isZero();
      }
    }
  }

  @Nested
  class Release {

    @Test
    void closing_releases_the_reservation_and_forgets_an_owner_at_zero() {
      InFlightStarts.Reservation first = starts.reserve(ALICE);
      InFlightStarts.Reservation second = starts.reserve(ALICE);

      first.close();

      assertThat(starts.held(ALICE)).isOne();
      assertThat(starts.total()).isOne();
      second.close();
      assertThat(starts.held(ALICE)).isZero();
      assertThat(starts.total()).isZero();
      assertThat(starts.owners()).isZero();
    }

    @Test
    void closing_twice_releases_once() {
      InFlightStarts.Reservation kept = starts.reserve(ALICE);
      InFlightStarts.Reservation closed = starts.reserve(ALICE);

      closed.close();
      closed.close();

      assertThat(starts.held(ALICE)).isOne();
      assertThat(starts.total()).isOne();
      kept.close();
    }

    @Test
    void a_reservation_after_a_release_has_none_ahead() {
      starts.reserve(ALICE).close();

      try (InFlightStarts.Reservation next = starts.reserve(ALICE)) {
        assertThat(next.ownerAhead()).isZero();
        assertThat(next.totalAhead()).isZero();
      }
    }
  }
}
