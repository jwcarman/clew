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
package org.jwcarman.clew.api.tool;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ClewTaskTest {

  @Nested
  class Defaults {

    @Test
    void defaults_are_optional_and_resume() throws NoSuchMethodException {
      var annotation = Fixture.class.getDeclaredMethod("defaults").getAnnotation(ClewTask.class);

      assertThat(annotation.required()).isFalse();
      assertThat(annotation.onTakeover()).isEqualTo(TakeoverPolicy.RESUME);
    }
  }

  @Nested
  class Explicit {

    @Test
    void required_and_fail_policy_are_read_from_the_annotation() throws NoSuchMethodException {
      var annotation = Fixture.class.getDeclaredMethod("explicit").getAnnotation(ClewTask.class);

      assertThat(annotation.required()).isTrue();
      assertThat(annotation.onTakeover()).isEqualTo(TakeoverPolicy.FAIL);
    }
  }

  static class Fixture {

    @ClewTool(description = "Defaults")
    @ClewTask
    void defaults() {
      // Empty on purpose: a fixture whose annotations the tests read by reflection.
    }

    @ClewTool(description = "Explicit")
    @ClewTask(required = true, onTakeover = TakeoverPolicy.FAIL)
    void explicit() {
      // Empty on purpose: a fixture whose annotations the tests read by reflection.
    }
  }
}
