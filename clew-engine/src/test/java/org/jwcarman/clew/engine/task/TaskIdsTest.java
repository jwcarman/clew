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

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class TaskIdsTest {

  @Test
  void ids_are_22_url_safe_characters_and_distinct() {
    String first = TaskIds.newId();
    String second = TaskIds.newId();

    assertThat(first).hasSize(22).matches("[A-Za-z0-9_-]{22}");
    assertThat(second).hasSize(22).matches("[A-Za-z0-9_-]{22}");
    assertThat(first).isNotEqualTo(second);
  }

  @Nested
  class Well_formed {

    @Test
    void a_new_id_is_well_formed() {
      for (int i = 0; i < 1_000; i++) {
        assertThat(TaskIds.wellFormed(TaskIds.newId())).isTrue();
      }
    }

    @Test
    void anything_but_22_base64url_characters_is_not() {
      String prefix = "abcdefghij_KLMNOP-0123";

      assertThat(TaskIds.wellFormed(prefix)).isTrue();
      assertThat(TaskIds.wellFormed(prefix.substring(1))).isFalse();
      assertThat(TaskIds.wellFormed(prefix + "4")).isFalse();
      assertThat(TaskIds.wellFormed(prefix.substring(1) + "+")).isFalse();
      assertThat(TaskIds.wellFormed(prefix.substring(1) + "=")).isFalse();
      assertThat(TaskIds.wellFormed(prefix.substring(1) + "\n")).isFalse();
      assertThat(TaskIds.wellFormed("")).isFalse();
    }
  }

  @Nested
  class Short_id {

    @Test
    void is_the_first_8_characters() {
      assertThat(TaskIds.shortId("abcdefghij_KLMNOP-0123")).isEqualTo("abcdefgh");
    }

    @Test
    void is_the_whole_of_a_shorter_id() {
      assertThat(TaskIds.shortId("abcdefgh")).isEqualTo("abcdefgh");
      assertThat(TaskIds.shortId("task-1")).isEqualTo("task-1");
    }
  }
}
