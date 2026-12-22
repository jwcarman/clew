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

package org.jwcarman.clew.engine.apps;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ViewUrisTest {

  @Nested
  class Require {

    @ParameterizedTest
    @ValueSource(
        strings = {
          "ui://weather",
          "ui://labyrinth/map",
          "ui://a.b-c_d/e1",
          "ui://.a",
          "ui://a..",
          "ui://..a",
          "ui://a/.b/c",
          "ui://a",
          "ui://a.",
          "ui://.a/b"
        })
    void accepts(String uri) {
      assertThatCode(() -> ViewUris.require("Tool 'x'", uri)).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "UI://weather",
          "ui://Weather",
          "ui://",
          "ui:///a",
          "ui://a//b",
          "ui://a/",
          "ui://../a",
          "ui://a/./b",
          "ui://a/%2e%2e/b",
          "ui://a b",
          "ui://a~b",
          "ui://a?v=1",
          "https://a"
        })
    void rejects(String uri) {
      assertThatThrownBy(() -> ViewUris.require("Tool 'x'", uri))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageStartingWith("Tool 'x': ")
          .hasMessageContaining("lowercase letters, digits, '.', '_' and '-'");
    }

    @Test
    void a_very_long_path_is_judged_without_overflowing_the_stack() {
      String segments = "a/".repeat(500_000);

      assertThat(ViewUris.isValid("ui://" + segments + "b")).isTrue();
      assertThat(ViewUris.isValid("ui://" + segments + "B")).isFalse();
    }

    @Test
    void control_characters_in_the_message_are_replaced() {
      assertThatThrownBy(() -> ViewUris.require("Tool 'x'", "ui://a\nb"))
          .hasMessageContaining("ui://a?b")
          .hasMessageNotContaining("\n");
    }
  }

  @Nested
  class Is_view {

    @Test
    void any_ui_scheme_casing_is_a_view() {
      assertThat(ViewUris.isView("Ui://x")).isTrue();
      assertThat(ViewUris.isView("ui://x")).isTrue();
    }

    @Test
    void other_schemes_and_plain_text_are_not_views() {
      assertThat(ViewUris.isView("https://x")).isFalse();
      assertThat(ViewUris.isView("weather")).isFalse();
      assertThat(ViewUris.isView("uix://a")).isFalse();
    }
  }

  @Nested
  class Path {

    @Test
    void path_is_the_part_after_the_scheme() {
      assertThat(ViewUris.path("ui://labyrinth/map")).isEqualTo("labyrinth/map");
    }
  }
}
