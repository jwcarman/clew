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
import static org.jwcarman.clew.engine.task.TaskFixtures.T0;

import java.time.Duration;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.jwcarman.clew.api.tool.TakeoverPolicy;
import tools.jackson.databind.node.JsonNodeFactory;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class TaskRequestTest {

  private static TaskRequest withTtl(Duration ttl) {
    return new TaskRequest(
        "slow",
        null,
        null,
        null,
        JsonNodeFactory.instance.objectNode(),
        TakeoverPolicy.RESUME,
        T0,
        ttl);
  }

  @Test
  void attributes_are_required() {
    Duration ttl = Duration.ofHours(1);

    assertThatThrownBy(
            () -> new TaskRequest("slow", null, null, null, null, TakeoverPolicy.RESUME, T0, ttl))
        .isInstanceOf(NullPointerException.class)
        .hasMessage("attributes");
  }

  @Test
  void ttl_must_be_positive() {
    Duration zero = Duration.ZERO;

    assertThatThrownBy(() -> withTtl(zero)).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void ttl_is_at_most_365_days() {
    Duration tooLong = Duration.ofDays(365).plusMillis(1);

    assertThat(withTtl(Duration.ofDays(365)).ttl()).isEqualTo(Duration.ofDays(365));
    assertThatThrownBy(() -> withTtl(tooLong)).isInstanceOf(IllegalArgumentException.class);
  }
}
