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

import java.util.Arrays;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.tool.TakeoverPolicy;

/**
 * Task stores persist these enums by name, so a renamed or removed constant would leave stored
 * tasks unreadable. A failure here means the change breaks every store that holds tasks.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class PersistedNamesTest {

  @Test
  void persisted_enum_names_are_pinned() {
    assertThat(Arrays.stream(TaskState.values()).map(Enum::name))
        .containsExactly("WORKING", "INPUT_REQUIRED", "COMPLETED", "FAILED", "CANCELLED");
    assertThat(Arrays.stream(TakeoverPolicy.values()).map(Enum::name))
        .containsExactly("RESUME", "FAIL");
  }
}
