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
package org.jwcarman.clew.engine.replay;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ExecutionIdsTest {

  @Test
  void ids_are_22_url_safe_chars_and_differ() {
    String first = ExecutionIds.newId();
    String second = ExecutionIds.newId();

    assertThat(first).hasSize(22).matches("[A-Za-z0-9_-]{22}");
    assertThat(second).hasSize(22).matches("[A-Za-z0-9_-]{22}");
    assertThat(first).isNotEqualTo(second);
  }

  @Test
  void length_is_the_length_of_every_id() {
    assertThat(ExecutionIds.LENGTH).isEqualTo(22).isEqualTo(ExecutionIds.newId().length());
  }
}
