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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ReplaySettingsTest {

  @Test
  void defaults_are_ten_minutes_and_64_kib() {
    assertThat(ReplaySettings.DEFAULTS)
        .isEqualTo(new ReplaySettings(Duration.ofMinutes(10), 65_536));
  }

  @Test
  void settings_reject_non_positive_values() {
    Duration zero = Duration.ZERO;
    Duration negative = Duration.ofSeconds(-1);
    Duration ttl = Duration.ofMinutes(1);

    assertThatThrownBy(() -> new ReplaySettings(zero, 1))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageStartingWith("clew.replay.token-ttl: ");
    assertThatThrownBy(() -> new ReplaySettings(negative, 1))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageStartingWith("clew.replay.token-ttl: ");
    assertThatThrownBy(() -> new ReplaySettings(ttl, 0))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageStartingWith("clew.replay.max-journal-size: ");
    assertThatThrownBy(() -> new ReplaySettings(ttl, -1))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageStartingWith("clew.replay.max-journal-size: ");
  }

  @Test
  void a_null_ttl_is_rejected() {
    assertThatThrownBy(() -> new ReplaySettings(null, 1))
        .isInstanceOf(NullPointerException.class)
        .hasMessage("tokenTtl");
  }
}
