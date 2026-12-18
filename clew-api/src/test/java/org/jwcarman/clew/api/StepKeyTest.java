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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class StepKeyTest {

  @Nested
  class Value {

    @Test
    void step_key_value_is_execution_position_name() {
      assertThat(new StepKey("abc", "charge", 2).value()).isEqualTo("abc/2/charge");
    }

    @Test
    void to_string_is_the_value() {
      assertThat(new StepKey("abc", "charge", 0)).hasToString("abc/0/charge");
    }
  }

  @Nested
  class Validation {

    @Test
    void step_key_rejects_negative_position() {
      assertThatThrownBy(() -> new StepKey("abc", "charge", -1))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("position must not be negative, but was -1");
    }

    @Test
    void step_key_rejects_a_null_execution_id() {
      assertThatThrownBy(() -> new StepKey(null, "charge", 0))
          .isInstanceOf(NullPointerException.class)
          .hasMessage("executionId");
    }

    @Test
    void step_key_rejects_a_null_name() {
      assertThatThrownBy(() -> new StepKey("abc", null, 0))
          .isInstanceOf(NullPointerException.class)
          .hasMessage("name");
    }
  }
}
