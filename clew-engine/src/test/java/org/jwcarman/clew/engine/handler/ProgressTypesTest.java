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
package org.jwcarman.clew.engine.handler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jwcarman.clew.api.Progress;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ProgressTypesTest {

  @Nested
  class Factory_and_withers {

    @Test
    void of_has_only_a_progress_value() {
      assertThat(Progress.of(3)).isEqualTo(new Progress(3, null, null));
    }

    @Test
    void with_total_and_with_message_return_copies() {
      Progress base = Progress.of(50);

      Progress full = base.withTotal(100).withMessage("Halfway");

      assertThat(full).isEqualTo(new Progress(50, 100.0, "Halfway"));
      assertThat(base).isEqualTo(Progress.of(50));
    }

    @Test
    void with_message_keeps_the_total_and_with_total_keeps_the_message() {
      assertThat(Progress.of(1).withMessage("m").withTotal(2)).isEqualTo(new Progress(1, 2.0, "m"));
    }

    @Test
    void zero_and_negative_progress_are_allowed() {
      assertThat(Progress.of(0).progress()).isZero();
      assertThat(Progress.of(-1).progress()).isEqualTo(-1);
    }
  }

  @Nested
  class Validation {

    @ParameterizedTest
    @ValueSource(doubles = {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY})
    void a_non_finite_progress_is_rejected(double value) {
      assertThatThrownBy(() -> Progress.of(value))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("progress must be finite, but was " + value);
    }

    @ParameterizedTest
    @ValueSource(doubles = {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY})
    void a_non_finite_total_is_rejected(double value) {
      Progress progress = Progress.of(1);

      assertThatThrownBy(() -> progress.withTotal(value))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("total must be finite, but was " + value);
    }

    @ParameterizedTest
    @ValueSource(doubles = {0, -0.0, -1})
    void a_total_not_greater_than_zero_is_rejected(double value) {
      Progress progress = Progress.of(1);

      assertThatThrownBy(() -> progress.withTotal(value))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("total must be greater than zero, but was " + value);
    }

    @Test
    void the_smallest_positive_total_is_accepted() {
      assertThat(Progress.of(0).withTotal(Double.MIN_VALUE).total()).isEqualTo(Double.MIN_VALUE);
    }

    @Test
    void a_null_total_and_message_are_allowed() {
      assertThat(new Progress(1, null, null).total()).isNull();
    }
  }
}
