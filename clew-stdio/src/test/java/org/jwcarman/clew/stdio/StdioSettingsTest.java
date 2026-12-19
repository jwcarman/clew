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
package org.jwcarman.clew.stdio;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class StdioSettingsTest {

  private static final Duration GRACE = Duration.ofSeconds(1);

  @Test
  void defaults_are_four_mebibytes_and_ten_seconds() {
    assertThat(StdioSettings.DEFAULTS.maxMessageBytes()).isEqualTo(4 * 1024 * 1024);
    assertThat(StdioSettings.DEFAULTS.shutdownGrace()).isEqualTo(Duration.ofSeconds(10));
  }

  @Test
  void a_null_grace_takes_the_default() {
    assertThat(new StdioSettings(1, null).shutdownGrace())
        .isEqualTo(StdioSettings.DEFAULT_SHUTDOWN_GRACE);
  }

  @Test
  void the_limit_must_be_positive() {
    assertThatThrownBy(() -> new StdioSettings(0, GRACE))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("maxMessageBytes");
  }

  @Test
  void the_limit_must_leave_room_for_one_more_byte() {
    assertThatThrownBy(() -> new StdioSettings(Integer.MAX_VALUE, GRACE))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("at most");
  }

  @Test
  void the_grace_must_be_positive() {
    Duration zero = Duration.ZERO;
    Duration negative = Duration.ofSeconds(-1);

    assertThatThrownBy(() -> new StdioSettings(1, zero))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("shutdownGrace");
    assertThatThrownBy(() -> new StdioSettings(1, negative))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("shutdownGrace");
  }
}
