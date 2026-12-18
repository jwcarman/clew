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
package org.jwcarman.clew.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ProgressTest {

  private static final double HALF = 50;
  private static final double TOTAL = 100;

  @Nested
  class Creation {

    @Test
    void of_has_only_a_progress_value() {
      Progress progress = Progress.of(HALF);

      assertThat(progress.progress()).isEqualTo(HALF);
      assertThat(progress.total()).isNull();
      assertThat(progress.message()).isNull();
    }

    @Test
    void with_total_and_with_message_return_copies_keeping_other_fields() {
      Progress base = Progress.of(HALF);

      Progress full = base.withTotal(TOTAL).withMessage("Halfway");

      assertThat(full).isEqualTo(new Progress(HALF, TOTAL, "Halfway"));
      assertThat(base).isEqualTo(new Progress(HALF, null, null));
    }

    @Test
    void zero_and_negative_progress_are_allowed() {
      assertThat(Progress.of(0).progress()).isZero();
      assertThat(Progress.of(-1).progress()).isEqualTo(-1);
    }

    @Test
    void equal_components_make_equal_reports() {
      assertThat(Progress.of(HALF).withTotal(TOTAL))
          .isEqualTo(Progress.of(HALF).withTotal(TOTAL))
          .hasSameHashCodeAs(Progress.of(HALF).withTotal(TOTAL))
          .isNotEqualTo(Progress.of(HALF));
    }
  }

  @Nested
  class ProgressValidation {

    @Test
    void nan_progress_is_rejected() {
      assertThatIllegalArgumentException()
          .isThrownBy(() -> Progress.of(Double.NaN))
          .withMessage("progress must be finite, but was NaN");
    }

    @Test
    void infinite_progress_is_rejected() {
      assertThatIllegalArgumentException()
          .isThrownBy(() -> Progress.of(Double.POSITIVE_INFINITY))
          .withMessage("progress must be finite, but was Infinity");
    }
  }

  @Nested
  class TotalValidation {

    @Test
    void nan_total_is_rejected() {
      Progress progress = Progress.of(HALF);

      assertThatIllegalArgumentException()
          .isThrownBy(() -> progress.withTotal(Double.NaN))
          .withMessage("total must be finite, but was NaN");
    }

    @Test
    void infinite_total_is_rejected() {
      Progress progress = Progress.of(HALF);

      assertThatIllegalArgumentException()
          .isThrownBy(() -> progress.withTotal(Double.NEGATIVE_INFINITY))
          .withMessage("total must be finite, but was -Infinity");
    }

    @Test
    void zero_total_is_rejected() {
      Progress progress = Progress.of(HALF);

      assertThatIllegalArgumentException()
          .isThrownBy(() -> progress.withTotal(0))
          .withMessage("total must be greater than zero, but was 0.0");
    }

    @Test
    void negative_total_is_rejected() {
      Progress progress = Progress.of(HALF);

      assertThatIllegalArgumentException()
          .isThrownBy(() -> progress.withTotal(-5))
          .withMessage("total must be greater than zero, but was -5.0");
    }
  }
}
