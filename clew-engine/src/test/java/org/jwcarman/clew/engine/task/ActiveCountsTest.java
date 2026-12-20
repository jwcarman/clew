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
package org.jwcarman.clew.engine.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ActiveCountsTest {

  @Nested
  class Valid_counts {

    @Test
    void zero_and_equal_counts_are_accepted() {
      assertThat(new ActiveCounts(0, 0).total()).isZero();
      assertThat(new ActiveCounts(3, 3).owner()).isEqualTo(3);
      assertThat(new ActiveCounts(0, 5).total()).isEqualTo(5);
    }
  }

  @Nested
  class Invalid_counts {

    @Test
    void a_negative_owner_count_is_refused() {
      assertThatThrownBy(() -> new ActiveCounts(-1, 5))
          .isExactlyInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void an_owner_count_above_the_total_is_refused() {
      assertThatThrownBy(() -> new ActiveCounts(4, 3))
          .isExactlyInstanceOf(IllegalArgumentException.class);
    }
  }
}
