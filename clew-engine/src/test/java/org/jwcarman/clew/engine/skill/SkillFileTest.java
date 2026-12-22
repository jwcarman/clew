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

package org.jwcarman.clew.engine.skill;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class SkillFileTest {

  @Nested
  class Equality {

    @Test
    void files_with_equal_paths_and_bytes_are_equal() {
      SkillFile file = new SkillFile("a.txt", new byte[] {1, 2});
      assertThat(file)
          .isEqualTo(new SkillFile("a.txt", new byte[] {1, 2}))
          .hasSameHashCodeAs(new SkillFile("a.txt", new byte[] {1, 2}))
          .isNotEqualTo(new SkillFile("a.txt", new byte[] {1, 3}))
          .isNotEqualTo(new SkillFile("b.txt", new byte[] {1, 2}))
          .isNotEqualTo("a.txt");
    }

    @Test
    void files_that_differ_in_path_or_bytes_hash_differently() {
      SkillFile file = new SkillFile("refs/notes.txt", new byte[] {1, 2, 3});

      assertThat(file.hashCode())
          .isNotEqualTo(new SkillFile("refs/other-notes.txt", new byte[] {1, 2, 3}).hashCode())
          .isNotEqualTo(new SkillFile("refs/notes.txt", new byte[] {1, 2, 4}).hashCode())
          .isNotZero();
    }
  }

  @Nested
  class To_string {

    @Test
    void shows_the_bytes() {
      assertThat(new SkillFile("a.txt", new byte[] {1, 2}))
          .hasToString("SkillFile[path=a.txt, content=[1, 2]]");
    }
  }
}
