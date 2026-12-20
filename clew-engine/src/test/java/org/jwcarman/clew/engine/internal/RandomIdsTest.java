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
package org.jwcarman.clew.engine.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.engine.task.TaskIds;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class RandomIdsTest {

  @Nested
  class New_ids {

    @Test
    void ids_are_length_url_safe_characters_and_differ() {
      String first = RandomIds.newId();
      String second = RandomIds.newId();

      assertThat(first).matches("[A-Za-z0-9_-]{22}");
      assertThat(second).matches("[A-Za-z0-9_-]{22}");
      assertThat(first).isNotEqualTo(second);
    }

    /**
     * {@link RandomIds#LENGTH} is what the request-state token's size budget reserves for an
     * execution ID, and what a task ID must match, so it must be the length every ID has.
     */
    @Test
    void the_declared_length_is_the_length_of_every_id_task_ids_included() {
      assertThat(RandomIds.LENGTH)
          .isEqualTo(22)
          .isEqualTo(RandomIds.newId().length())
          .isEqualTo(TaskIds.newId().length());
      assertThat(TaskIds.wellFormed(TaskIds.newId())).isTrue();
    }
  }
}
